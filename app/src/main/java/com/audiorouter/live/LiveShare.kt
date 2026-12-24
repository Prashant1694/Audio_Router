package com.audiorouter.live

import com.audiorouter.data.LiveFollower
import com.audiorouter.data.LiveView
import com.audiorouter.data.str
import com.audiorouter.ride.track.TrackPoint
import java.util.TreeMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

/** Your ride as others can follow it. */
data class Sharing(
    val liveId: String,
    /** The people you chose. */
    val followers: List<LiveFollower> = emptyList(),
    /** Your phone is connected to the server. */
    val online: Boolean = false,
) {
    val watching: List<LiveFollower> get() = followers.filter { it.watching }
}

/**
 * Your ride on its way to the people who may follow it. Every finished piece of its line goes to
 * the server once and is confirmed; while someone is watching, so does where you are, about once
 * a second. All of it is sealed with [key], which only those people have. Main thread only.
 */
internal class LiveShare(
    private val id: String,
    private val key: String,
    private val scope: CoroutineScope,
    private val ride: Source,
    connect: (WebSocketListener) -> WebSocket?,
    /** Someone began to watch. */
    private val onWatching: (LiveFollower) -> Unit,
    /** The server has ended it (or this phone was signed out). */
    private val onGone: (LiveSocket.Gone) -> Unit,
    log: (String) -> Unit,
) : LiveSocket.Listener {
    /** The ride as its recorder has it. */
    interface Source {
        /** The finished pieces from number [from] on, in order. */
        suspend fun pieces(from: Int): List<Pair<Int, List<TrackPoint>>>

        /** The points since the last finished piece. */
        val current: List<TrackPoint>

        /** The phone's battery in percent, if known. */
        val battery: Int?
    }

    private val _state = MutableStateFlow(Sharing(id))
    val state: StateFlow<Sharing> = _state.asStateFlow()

    private val socket = LiveSocket(scope, connect, this, log).apply { checkEveryMs = QUIET_CHECK_MS }

    /** Finished pieces the server hasn't confirmed. */
    private val waiting = TreeMap<Int, List<TrackPoint>>()
    private val unconfirmed = MutableStateFlow(0)
    /** The server has been told what it was missing; new pieces go out as they come. */
    private var ready = false
    /** Counts the connections, so that work for an old one is dropped. */
    private var round = 0

    fun open() = socket.open()

    fun reconnect() = socket.reconnect()

    fun close() {
        ready = false
        socket.close()
    }

    /** The server's latest list of people. */
    fun update(view: LiveView) {
        val before = _state.value.watching.map { it.uid }
        _state.value = _state.value.copy(followers = view.followers)
        val now = _state.value.watching
        socket.checkEveryMs = if (now.isEmpty()) QUIET_CHECK_MS else LiveSocket.CHECK_MS
        val new = now.filter { it.uid !in before }
        if (new.isNotEmpty()) sendNow()
        new.forEach(onWatching)
    }

    /** There's a new point on the line. */
    fun moved() {
        if (_state.value.watching.isNotEmpty()) sendNow()
    }

    /** Piece [n] of the line is finished. */
    fun finished(n: Int, points: List<TrackPoint>) {
        waiting[n] = points
        unconfirmed.value = waiting.size
        if (ready) send(n, points)
    }

    /** Waits until the server has the whole line. */
    suspend fun delivered() {
        unconfirmed.first { it == 0 }
    }

    override fun onMessage(json: JSONObject) {
        when (json.str("t")) {
            "hi" -> {
                _state.value = _state.value.copy(online = true)
                json.optJSONObject("live")?.let(::view)
                catchUp(json.optInt("next"))
            }
            "live" -> json.optJSONObject("live")?.let(::view)
            "ok" -> {
                waiting.remove(json.optInt("n", -1))
                unconfirmed.value = waiting.size
            }
            "next" -> catchUp(json.optInt("n"))
        }
    }

    private fun view(json: JSONObject) {
        runCatching { LiveView.parse(json) }.getOrNull()?.let(::update)
    }

    override fun onDown() {
        ready = false
        round++
        _state.value = _state.value.copy(online = false)
    }

    override fun onGone(why: LiveSocket.Gone) {
        onDown()
        onGone.invoke(why)
    }

    /** Sends the pieces from number [next] on: the server doesn't have them yet. */
    private fun catchUp(next: Int) {
        ready = false
        val mine = ++round
        scope.launch {
            val kept = ride.pieces(next)
            if (mine != round) return@launch
            waiting.headMap(next).clear()
            for ((n, points) in kept) if (n >= next) waiting.putIfAbsent(n, points)
            // The server takes them only in order. One that couldn't be read any more goes as an empty one.
            val last = waiting.keys.lastOrNull()
            if (last != null) for (n in next..last) waiting.putIfAbsent(n, emptyList())
            unconfirmed.value = waiting.size
            ready = true
            for ((n, points) in waiting) send(n, points)
            moved()
        }
    }

    private fun send(n: Int, points: List<TrackPoint>) {
        socket.send(JSONObject().put("t", "track").put("n", n).put("d", LiveCrypt.sealPiece(key, id, n, points)))
    }

    private fun sendNow() {
        if (!ready) return
        val points = ride.current
        if (points.isEmpty()) return
        socket.send(JSONObject().put("t", "pos").put("d", LiveCrypt.sealNow(key, id, points, ride.battery)))
    }

    private companion object {
        /** Nobody is watching: the connection only has to be there when someone does. */
        const val QUIET_CHECK_MS = 45_000L
    }
}
