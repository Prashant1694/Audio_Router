package com.audiorouter.live

import android.os.SystemClock
import com.audiorouter.data.str
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

/**
 * A live ride's connection to the server, the rider's or a follower's: kept alive, and back by
 * itself after a dropout. Main thread only; the callbacks run there, too.
 */
internal class LiveSocket(
    private val scope: CoroutineScope,
    /** Opens the connection; null when not signed in. */
    private val connect: (WebSocketListener) -> WebSocket?,
    private val listener: Listener,
    private val log: (String) -> Unit,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    interface Listener {
        fun onMessage(json: JSONObject)

        /** No connection for now; it keeps trying. */
        fun onDown()

        /** It won't come back. */
        fun onGone(why: Gone)
    }

    enum class Gone {
        /** The ride is over, or the server doesn't know it (any more). */
        ENDED,
        /** Not (or no longer) one of the people who may follow. */
        NOT_INVITED,
        /** Another phone with this account took over. */
        REPLACED,
        SIGNED_OUT,
    }

    /** How often it makes sure that the connection still works. */
    var checkEveryMs = CHECK_MS

    private var wanted = false
    private var socket: WebSocket? = null
    private var up = false
    private var failures = 0
    private var heardAt = 0L
    private var openedAt = 0L
    private var replaced = 0
    private var checker: Job? = null
    private var retry: Job? = null

    /** Connects and stays connected until [close]. */
    fun open() {
        if (wanted) return
        wanted = true
        failures = 0
        dial()
    }

    /** Lets go of the connection. It can be opened again. */
    fun close() {
        wanted = false
        retry?.cancel()
        checker?.cancel()
        socket?.close(1000, null)
        socket = null
        up = false
    }

    /** The phone's network changed: don't wait for the old connection to time out. */
    fun reconnect() {
        if (!wanted) return
        retry?.cancel()
        checker?.cancel()
        socket?.cancel()
        socket = null
        failures = 0
        if (up) {
            up = false
            listener.onDown()
        }
        dial()
    }

    fun send(json: JSONObject): Boolean = up && socket?.send(json.toString()) == true

    private fun dial() {
        val ws = connect(Socket())
        if (ws == null) gone(Gone.SIGNED_OUT) else socket = ws
    }

    private inner class Socket : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            scope.launch {
                if (webSocket !== socket) return@launch
                if (failures > 0) log("Live ride: connection back")
                failures = 0
                up = true
                heardAt = clock()
                openedAt = heardAt
                check(webSocket)
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            scope.launch {
                if (webSocket !== socket) return@launch
                heardAt = clock()
                if (text == "pong") return@launch
                val json = runCatching { JSONObject(text) }.getOrNull() ?: return@launch
                if (json.str("t") == "ended") gone(Gone.ENDED) else listener.onMessage(json)
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            scope.launch {
                if (webSocket !== socket) return@launch
                if (code == REPLACED_CODE) {
                    // Usually an older attempt of this same phone that arrived late. Only if it goes
                    // on is it another phone.
                    if (clock() - openedAt > REPLACED_RESET_MS) replaced = 0
                    if (++replaced >= MAX_REPLACED) {
                        gone(Gone.REPLACED)
                        return@launch
                    }
                }
                lost("closed by the server ($code)")
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val status = response?.code
            scope.launch {
                if (webSocket !== socket) return@launch
                when (status) {
                    401 -> gone(Gone.SIGNED_OUT)
                    403 -> gone(Gone.NOT_INVITED)
                    404 -> gone(Gone.ENDED)
                    else -> lost(t.message ?: t.javaClass.simpleName)
                }
            }
        }
    }

    private fun gone(why: Gone) {
        wanted = false
        retry?.cancel()
        checker?.cancel()
        socket?.close(1000, null)
        socket = null
        up = false
        listener.onGone(why)
    }

    private fun lost(why: String) {
        socket = null
        checker?.cancel()
        if (!wanted) return
        failures++
        if (failures == 1) log("Live ride: connection interrupted ($why)")
        if (up) {
            up = false
            listener.onDown()
        }
        val wait = RETRY_MS[(failures - 1).coerceAtMost(RETRY_MS.lastIndex)]
        retry = scope.launch {
            delay(wait)
            if (wanted && socket == null) dial()
        }
    }

    /** The server answers "ping" with "pong" without waking up; silence means the connection is dead. */
    private fun check(ws: WebSocket) {
        checker?.cancel()
        checker = scope.launch {
            while (true) {
                if (ws !== socket) return@launch
                val asked = clock()
                ws.send("ping")
                delay(ANSWER_MS)
                if (ws !== socket) return@launch
                if (heardAt < asked) {
                    ws.cancel()
                    lost("no reply from the server")
                    return@launch
                }
                delay((checkEveryMs - ANSWER_MS).coerceAtLeast(1_000))
            }
        }
    }

    companion object {
        const val CHECK_MS = 15_000L
        private val RETRY_MS = longArrayOf(500, 1_000, 2_000, 4_000, 8_000, 15_000)
        private const val ANSWER_MS = 7_000L
        private const val REPLACED_CODE = 4000
        private const val MAX_REPLACED = 3
        private const val REPLACED_RESET_MS = 60_000L
    }
}
