package com.audiorouter.rooms

import android.os.SystemClock
import com.audiorouter.data.RoomView
import com.audiorouter.data.ServerApi
import com.audiorouter.data.str
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject

/**
 * A group call's or ride's link to the server: who is in the room, and the phones' WebRTC setup
 * messages to each other, relayed (audio never goes through it). Reconnects by itself after a
 * network switch; each reconnect starts with a fresh "welcome". Main thread only; callbacks run
 * on the main thread.
 */
class RoomSignaling(
    val roomId: String,
    private val api: ServerApi,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit,
) {
    interface Listener {
        /** Joined (again): [peers] are the others in the room right now. */
        fun onWelcome(you: String, room: RoomView, peers: List<String>)

        fun onJoined(uid: String, name: String)

        fun onLeft(uid: String)

        /** The member list changed (someone was invited). */
        fun onRoom(room: RoomView)

        fun onSignal(from: String, data: JSONObject)

        /** The connection to the server is down (it reconnects by itself) or back up. */
        fun onConnected(connected: Boolean)

        /** The room is over, full, or not ours: [why] says which. */
        fun onClosed(why: Closed)
    }

    enum class Closed { ENDED, FULL, GONE }

    var listener: Listener? = null

    private var started = false
    private var closed = false
    private var socket: WebSocket? = null
    private var open = false
    private var failures = 0
    private var lastHeardAt = 0L
    private var openedAt = 0L
    private var pinger: Job? = null
    private var reconnect: Job? = null
    /** Signals sent while the connection was down (sent once it's back, if still fresh). */
    private val waiting = ArrayDeque<Pair<Long, String>>()
    /** Times in a row the server replaced this phone's connection with another one. */
    private var replaced = 0

    fun connect() {
        if (closed || started) return
        started = true
        openSocket()
    }

    /** The network changed: don't wait for the old connection to time out. */
    fun reconnectNow() {
        if (closed || !started) return
        reconnect?.cancel()
        reconnect = null
        pinger?.cancel()
        socket?.cancel()
        socket = null
        failures = 0
        openSocket()
    }

    /**
     * Sends [data] to [to] through the server. While the connection is down it waits (a few
     * seconds at most) and goes out once it's back, so a short drop doesn't lose an offer or answer.
     */
    fun signal(to: String, data: JSONObject) {
        val text = JSONObject().put("t", "signal").put("to", to).put("data", data).toString()
        val ws = socket
        if (ws != null && open && ws.send(text)) return
        if (closed) return
        waiting.addLast(SystemClock.elapsedRealtime() to text)
        while (waiting.size > MAX_WAITING) waiting.removeFirst()
    }

    /** Says goodbye to the room and closes. */
    fun leave() {
        send(JSONObject().put("t", "leave"))
        close()
    }

    fun close() {
        if (closed) return
        closed = true
        waiting.clear()
        reconnect?.cancel()
        pinger?.cancel()
        socket?.close(1000, null)
        socket = null
        open = false
    }

    private fun send(json: JSONObject): Boolean {
        val ws = socket ?: return false
        if (!open) return false
        return ws.send(json.toString())
    }

    private fun openSocket() {
        val ws = api.openRoomSocket(roomId, SocketListener())
        if (ws == null) {
            log("Not signed in: can't join the room")
            closed = true
            listener?.onClosed(Closed.GONE)
            return
        }
        socket = ws
    }

    private inner class SocketListener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            scope.launch {
                if (webSocket !== socket) return@launch
                if (failures > 0) log("Room connection back")
                failures = 0
                open = true
                lastHeardAt = SystemClock.elapsedRealtime()
                openedAt = lastHeardAt
                startPinger(webSocket)
                listener?.onConnected(true)
                flushWaiting(webSocket)
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            scope.launch { if (webSocket === socket) handle(text) }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            scope.launch {
                if (webSocket !== socket) return@launch
                if (code == 4000) {
                    // Replaced by a newer connection of this account: usually an older attempt of
                    // this same phone that arrived late (two network switches in a row). Only if
                    // it keeps happening is another phone really in the room with this account.
                    if (SystemClock.elapsedRealtime() - openedAt > REPLACED_RESET_MS) replaced = 0
                    replaced++
                    if (replaced >= MAX_REPLACED) gone(Closed.GONE, "joined from somewhere else") else lost("replaced by a newer connection")
                } else {
                    lost("closed by the server ($code)")
                }
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val status = response?.code
            scope.launch {
                if (webSocket !== socket) return@launch
                when (status) {
                    401, 403, 404 -> gone(Closed.GONE, "the server has no such room for us (HTTP $status)")
                    409 -> gone(Closed.FULL, "the room is full")
                    else -> lost(t.message ?: t.javaClass.simpleName)
                }
            }
        }
    }

    private fun gone(why: Closed, text: String) {
        log("Room: $text")
        socket = null
        open = false
        pinger?.cancel()
        closed = true
        waiting.clear()
        listener?.onClosed(why)
    }

    private fun flushWaiting(ws: WebSocket) {
        val now = SystemClock.elapsedRealtime()
        while (waiting.isNotEmpty()) {
            val (at, text) = waiting.removeFirst()
            if (now - at <= MAX_WAIT_MS) ws.send(text)
        }
    }

    private fun lost(why: String) {
        socket = null
        val wasOpen = open
        open = false
        pinger?.cancel()
        if (closed) return
        failures++
        if (failures == 1) log("Room connection interrupted ($why); reconnecting")
        if (wasOpen) listener?.onConnected(false)
        val wait = RECONNECT_DELAYS_MS[(failures - 1).coerceAtMost(RECONNECT_DELAYS_MS.lastIndex)]
        reconnect = scope.launch {
            delay(wait)
            reconnect = null
            if (!closed && socket == null) openSocket()
        }
    }

    /** The server answers "ping" with "pong" without waking up; silence means the connection is dead. */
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
        val l = listener ?: return
        when (json.str("t")) {
            "welcome" -> {
                val room = json.optJSONObject("room")?.let { runCatching { RoomView.parse(it) }.getOrNull() } ?: return
                l.onWelcome(json.str("you").orEmpty(), room, strings(json.optJSONArray("peers")))
            }
            "joined" -> l.onJoined(json.str("uid") ?: return, json.str("name").orEmpty())
            "left" -> l.onLeft(json.str("uid") ?: return)
            "room" -> json.optJSONObject("room")?.let { runCatching { RoomView.parse(it) }.getOrNull() }?.let(l::onRoom)
            "signal" -> l.onSignal(json.str("from") ?: return, json.optJSONObject("data") ?: return)
            "ended" -> gone(Closed.ENDED, "the room was closed")
        }
    }

    private fun strings(array: JSONArray?): List<String> =
        (0 until (array?.length() ?: 0)).mapNotNull { array!!.optString(it).ifEmpty { null } }

    private companion object {
        val RECONNECT_DELAYS_MS = longArrayOf(500, 1_000, 2_000, 4_000, 8_000)
        const val PING_INTERVAL_MS = 15_000L
        const val PONG_TIMEOUT_MS = 6_000L
        const val MAX_WAITING = 200
        const val MAX_WAIT_MS = 10_000L
        const val MAX_REPLACED = 3
        const val REPLACED_RESET_MS = 60_000L
    }
}
