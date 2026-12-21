package com.audiorouter.data

import android.os.SystemClock
import java.io.IOException
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.IceCandidate

/** A call as the server sees it. */
data class CallView(
    val callId: String,
    val callerId: String,
    val calleeId: String,
    val callerName: String,
    val calleeName: String,
    val state: String,
    /** The callee's phone got the ring (it connected to the call). */
    val delivered: Boolean,
    val offerSdp: String?,
    val offerRev: Int,
    val answerSdp: String?,
    val answerRev: Int,
    /** Who ended it: a uid, or "server" (timeouts). */
    val endedBy: String?,
) {
    companion object {
        fun parse(json: JSONObject): CallView? {
            val offer = json.optJSONObject("offer")
            val answer = json.optJSONObject("answer")
            return CallView(
                callId = json.str("callId") ?: return null,
                callerId = json.str("callerId") ?: return null,
                calleeId = json.str("calleeId") ?: return null,
                callerName = json.str("callerName").orEmpty(),
                calleeName = json.str("calleeName").orEmpty(),
                state = json.str("state") ?: return null,
                delivered = json.optBoolean("delivered", false),
                offerSdp = offer?.str("sdp"),
                offerRev = offer?.optInt("rev", 0) ?: 0,
                answerSdp = answer?.str("sdp"),
                answerRev = answer?.optInt("rev", 0) ?: 0,
                endedBy = json.str("endedBy"),
            )
        }
    }
}

object CallStates {
    const val RINGING = "ringing"
    const val ACCEPTED = "accepted"
    const val DECLINED = "declined"
    const val BUSY = "busy"
    const val MISSED = "missed"
    const val CANCELLED = "cancelled"
    const val ENDED = "ended"
}

/**
 * One call's link to the server ("signaling"): the caller's offer, the callee's answer and both
 * phones' network candidates go through it. Audio never does; it flows phone to phone (or through
 * the relay).
 *
 * Updates arrive over a WebSocket that reconnects by itself (after a network switch, say) and
 * picks up where it left off. What this phone sends goes over plain HTTPS, in order, retried
 * until it gets through. Main thread only; callbacks run on the main thread too.
 */
class CallSignaling(
    val callId: String,
    private val api: ServerApi,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit,
) {
    var onView: ((CallView) -> Unit)? = null
    var onCandidate: ((IceCandidate) -> Unit)? = null
    /** The call no longer exists on the server, or isn't ours to see. */
    var onGone: (() -> Unit)? = null

    /** The latest state the server sent. */
    var latest: CallView? = null
        private set

    private var started = false
    private var closed = false
    private var socket: WebSocket? = null
    private var lastSeq = 0L
    private var failures = 0
    private var lastHeardAt = 0L
    private var pinger: Job? = null
    private var reconnect: Job? = null

    private val outbox = ArrayDeque<Outgoing>()
    private var sender: Job? = null
    private var senderWait: Job? = null

    // ------------------------------------------------------------------ updates from the server

    /** Starts listening for updates. */
    fun connect() {
        if (closed || started) return
        started = true
        open()
    }

    /** The network changed: don't wait for the old connections to time out. */
    fun reconnectNow() {
        if (closed || !started) return
        reconnect?.cancel()
        reconnect = null
        pinger?.cancel()
        socket?.cancel()
        socket = null
        failures = 0
        open()
        senderWait?.cancel() // a send waiting out a retry delay goes now
    }

    /** Stops everything for this call. Messages still queued are dropped. */
    fun close() {
        if (closed) return
        closed = true
        reconnect?.cancel()
        pinger?.cancel()
        sender?.cancel()
        senderWait?.cancel()
        outbox.clear()
        socket?.close(1000, null)
        socket = null
    }

    private fun open() {
        val ws = api.openCallSocket(callId, lastSeq, Listener())
        if (ws == null) {
            log("Not signed in: can't follow the call")
            onGone?.invoke()
            return
        }
        socket = ws
    }

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            scope.launch {
                if (webSocket !== socket) return@launch
                if (failures > 0) log("Call updates reconnected")
                failures = 0
                lastHeardAt = SystemClock.elapsedRealtime()
                startPinger(webSocket)
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            scope.launch { if (webSocket === socket) handle(text) }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            scope.launch { if (webSocket === socket) lost("closed by the server") }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val status = response?.code
            scope.launch {
                if (webSocket !== socket) return@launch
                if (status == 401 || status == 403 || status == 404) {
                    socket = null
                    pinger?.cancel()
                    log("The server has no such call for us (HTTP $status)")
                    onGone?.invoke()
                } else {
                    lost(t.message ?: t.javaClass.simpleName)
                }
            }
        }
    }

    private fun lost(why: String) {
        socket = null
        pinger?.cancel()
        if (closed) return
        failures++
        val wait = RECONNECT_DELAYS_MS[(failures - 1).coerceAtMost(RECONNECT_DELAYS_MS.lastIndex)]
        if (failures == 1) log("Call updates interrupted ($why); reconnecting")
        reconnect = scope.launch {
            delay(wait)
            reconnect = null
            if (!closed && socket == null) open()
        }
    }

    /**
     * The server answers "ping" with "pong" without waking up; silence means the connection is
     * dead. The first ping goes right after opening: a socket that has never sent anything can
     * get stuck closing when the server closes it.
     */
    private fun startPinger(ws: WebSocket) {
        pinger?.cancel()
        pinger = scope.launch {
            while (true) {
                if (ws !== socket) return@launch
                val sentAt = SystemClock.elapsedRealtime()
                ws.send("ping")
                delay(PONG_TIMEOUT_MS)
                if (ws !== socket) return@launch
                if (lastHeardAt < sentAt) {
                    ws.cancel()
                    lost("no reply from the server")
                    return@launch
                }
                delay(PING_INTERVAL_MS - PONG_TIMEOUT_MS)
            }
        }
    }

    private fun handle(text: String) {
        lastHeardAt = SystemClock.elapsedRealtime()
        if (text == "pong") return
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return
        when (json.str("t")) {
            "state" -> {
                val view = json.optJSONObject("call")?.let(CallView::parse) ?: return
                latest = view
                onView?.invoke(view)
            }
            "candidate" -> {
                // After a reconnect the server repeats what came after lastSeq; skip anything seen.
                val seq = json.optLong("seq", -1L)
                if (seq <= lastSeq) return
                lastSeq = seq
                val sdp = json.str("candidate") ?: return
                onCandidate?.invoke(IceCandidate(json.str("sdpMid").orEmpty(), json.optInt("sdpMLineIndex", 0), sdp))
            }
        }
    }

    // ------------------------------------------------------------------ what this phone sends

    private sealed interface Outgoing {
        data class Offer(val sdp: String, val rev: Int) : Outgoing
        data class Answer(val sdp: String, val rev: Int) : Outgoing
        data class Candidate(val candidate: IceCandidate) : Outgoing
    }

    /** Caller: a new offer to find a new network path (ICE restart). */
    fun sendOffer(sdp: String, rev: Int) {
        outbox.removeAll { it is Outgoing.Offer } // not sent yet and already out of date
        enqueue(Outgoing.Offer(sdp, rev))
    }

    /** Callee: the answer to a new offer. */
    fun sendAnswer(sdp: String, rev: Int) {
        outbox.removeAll { it is Outgoing.Answer }
        enqueue(Outgoing.Answer(sdp, rev))
    }

    fun sendCandidate(candidate: IceCandidate) = enqueue(Outgoing.Candidate(candidate))

    private fun enqueue(item: Outgoing) {
        if (closed) return
        outbox.addLast(item)
        if (sender?.isActive != true) sender = scope.launch { drain() }
    }

    private suspend fun drain() {
        while (!closed && outbox.isNotEmpty()) {
            val body = nextBody()
            var attempt = 0
            while (!closed) {
                val outcome = trySend(body)
                if (outcome != Outcome.RETRY) break
                attempt++
                val wait = RETRY_DELAYS_MS[(attempt - 1).coerceAtMost(RETRY_DELAYS_MS.lastIndex)]
                senderWait = scope.launch { delay(wait) }
                senderWait?.join()
            }
        }
    }

    /** Takes the next message off the queue; candidates waiting in a row go together. */
    private fun nextBody(): JSONObject = when (val first = outbox.removeFirst()) {
        is Outgoing.Offer -> JSONObject().put("type", "offer").put("sdp", first.sdp).put("rev", first.rev)
        is Outgoing.Answer -> JSONObject().put("type", "answer").put("sdp", first.sdp).put("rev", first.rev)
        is Outgoing.Candidate -> {
            val list = JSONArray().put(candidateJson(first.candidate))
            while (list.length() < MAX_CANDIDATE_BATCH) {
                val next = outbox.firstOrNull() as? Outgoing.Candidate ?: break
                outbox.removeFirst()
                list.put(candidateJson(next.candidate))
            }
            JSONObject().put("type", "candidates").put("list", list)
        }
    }

    private enum class Outcome { DONE, RETRY }

    private suspend fun trySend(body: JSONObject): Outcome = try {
        api.callAction(callId, body)
        Outcome.DONE
    } catch (e: CancellationException) {
        throw e
    } catch (e: ServerError) {
        if (e.retryable) {
            Outcome.RETRY
        } else {
            // E.g. an answer to an offer that has since been replaced: nothing to retry.
            log("Server didn't take the ${body.str("type")}: ${e.code}")
            Outcome.DONE
        }
    } catch (e: IOException) {
        Outcome.RETRY
    } catch (e: Exception) {
        log("Couldn't send the ${body.str("type")}: ${e.message}")
        Outcome.DONE
    }

    // ------------------------------------------------------------------ answering and ending

    sealed interface AcceptResult {
        data object Accepted : AcceptResult
        /** The caller hung up (or the call timed out) just before. */
        data object TooLate : AcceptResult
    }

    /** Callee: answers the call. Retries through network trouble; throws if it can't get through. */
    suspend fun accept(answerSdp: String, rev: Int): AcceptResult {
        val body = JSONObject()
            .put("type", "accept")
            .put("answer", JSONObject().put("sdp", answerSdp).put("rev", rev))
        var attempt = 0
        while (true) {
            try {
                api.callAction(callId, body)
                return AcceptResult.Accepted
            } catch (e: ServerError) {
                when {
                    // A retry after a lost reply finds it already accepted: by us.
                    e.code == "not_ringing" -> return if (e.state == CallStates.ACCEPTED) AcceptResult.Accepted else AcceptResult.TooLate
                    e.status == 404 -> return AcceptResult.TooLate
                    !e.retryable || attempt >= ACCEPT_RETRIES -> throw e
                }
            } catch (e: IOException) {
                if (attempt >= ACCEPT_RETRIES) throw e
            }
            attempt++
            delay(RETRY_DELAYS_MS[(attempt - 1).coerceAtMost(RETRY_DELAYS_MS.lastIndex)])
        }
    }

    companion object {
        private const val PING_INTERVAL_MS = 15_000L
        private const val PONG_TIMEOUT_MS = 10_000L
        private val RECONNECT_DELAYS_MS = longArrayOf(250, 500, 1_000, 2_000, 4_000, 5_000)
        private val RETRY_DELAYS_MS = longArrayOf(500, 1_000, 2_000, 4_000, 5_000)
        private const val ACCEPT_RETRIES = 4
        private const val MAX_CANDIDATE_BATCH = 20
        private val random = SecureRandom()

        /** A fresh, unguessable call id (the server checks it looks like this). */
        fun newCallId(): String {
            val bytes = ByteArray(18).also { random.nextBytes(it) }
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }

        /**
         * Tells the server how a call ended for us: decline, busy, cancel, missed or end. Retries
         * briefly; a call that's already over or gone is fine. Works after [close].
         */
        suspend fun finish(api: ServerApi, callId: String, type: String, log: (String) -> Unit) {
            val body = JSONObject().put("type", type)
            repeat(FINISH_ATTEMPTS) { attempt ->
                try {
                    api.callAction(callId, body)
                    return
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ServerError) {
                    if (!e.retryable) return // already over, or gone: nothing left to tell
                } catch (e: IOException) {
                    // network trouble: try again
                } catch (e: Exception) {
                    log("Couldn't tell the server about the $type: ${e.message}")
                    return
                }
                if (attempt < FINISH_ATTEMPTS - 1) delay(1_000L * (attempt + 1))
            }
            log("Couldn't tell the server about the $type (no connection)")
        }

        private const val FINISH_ATTEMPTS = 3

        private fun candidateJson(candidate: IceCandidate) = JSONObject()
            .put("candidate", candidate.sdp)
            .put("sdpMid", candidate.sdpMid.orEmpty())
            .put("sdpMLineIndex", candidate.sdpMLineIndex)
    }
}
