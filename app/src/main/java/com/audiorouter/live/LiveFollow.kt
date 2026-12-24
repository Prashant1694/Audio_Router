package com.audiorouter.live

import android.os.SystemClock
import android.util.Log
import com.audiorouter.data.E2e
import com.audiorouter.data.str
import com.audiorouter.ride.track.RideLine
import com.audiorouter.ride.track.TrackCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

/** A ride a friend lets you follow. */
data class LiveOffer(
    val liveId: String,
    val key: String,
    /** The rider. */
    val uid: String,
    val name: String,
    /** When the ride began. */
    val startedAt: Long,
)

data class Following(
    val phase: Phase = Phase.CONNECTING,
    /** This phone is connected to the server. */
    val connected: Boolean = false,
    /** The rider's phone is. */
    val riderOnline: Boolean = false,
    /** Of the rider's phone, in percent. */
    val battery: Int? = null,
    /** Everything ridden so far is here. */
    val caughtUp: Boolean = false,
) {
    enum class Phase {
        CONNECTING,
        LIVE,
        /** The ride is over (or was too long ago). */
        ENDED,
        /** The rider doesn't share it with you any more. */
        NOT_INVITED,
    }

    val over: Boolean get() = phase == Phase.ENDED || phase == Phase.NOT_INVITED
}

/**
 * A friend's ride as it comes in. It's [open] while someone looks at it; what was ridden meanwhile
 * comes when it's opened again. Main thread only.
 */
internal class LiveFollow(
    val offer: LiveOffer,
    scope: CoroutineScope,
    /** Opens the connection; gets the number of the first piece that isn't here yet. */
    connect: (from: Int, WebSocketListener) -> WebSocket?,
    /** It can't be followed any more. */
    private val onOver: (Following.Phase) -> Unit,
    log: (String) -> Unit,
) : LiveSocket.Listener {
    val line = RideLine()

    private val _state = MutableStateFlow(Following())
    val state: StateFlow<Following> = _state.asStateFlow()

    private var next = 0
    private val socket = LiveSocket(scope, { connect(next, it) }, this, log)

    /** When it was last looked at (elapsed realtime). */
    var usedAt = SystemClock.elapsedRealtime()
        private set

    fun open() {
        usedAt = SystemClock.elapsedRealtime()
        if (!_state.value.over) socket.open()
    }

    fun pause() {
        usedAt = SystemClock.elapsedRealtime()
        socket.close()
        if (!_state.value.over) _state.value = _state.value.copy(connected = false)
    }

    fun reconnect() = socket.reconnect()

    /** The rider's phone says that the ride is over. */
    fun ended() {
        // While it's being looked at, the server says so as well, after the last piece of the line.
        if (!_state.value.connected) over(Following.Phase.ENDED)
    }

    override fun onMessage(json: JSONObject) {
        val s = _state.value
        when (json.str("t")) {
            "hi" -> _state.value = s.copy(phase = Following.Phase.LIVE, connected = true, riderOnline = json.optBoolean("online"))
            "track" -> {
                val n = json.optInt("n", -1)
                if (n < next) return
                open { line.append(LiveCrypt.openPiece(offer.key, offer.liveId, n, json.str("d").orEmpty())) }
                next = n + 1
            }
            "pos" -> open {
                val now = LiveCrypt.openNow(offer.key, offer.liveId, json.str("d").orEmpty())
                line.append(now.points)
                _state.value = _state.value.copy(battery = now.battery)
            }
            "ready" -> _state.value = s.copy(caughtUp = true)
            "rider" -> _state.value = s.copy(riderOnline = json.optBoolean("online"))
        }
    }

    private inline fun open(read: () -> Unit) {
        try {
            read()
        } catch (e: E2e.OpenError) {
            Log.w(TAG, "Couldn't read a piece of a live ride: ${e.message}")
        } catch (e: TrackCodec.BadTrack) {
            Log.w(TAG, "Couldn't read a piece of a live ride: ${e.message}")
        }
    }

    override fun onDown() {
        _state.value = _state.value.copy(connected = false)
    }

    override fun onGone(why: LiveSocket.Gone) {
        when (why) {
            LiveSocket.Gone.ENDED -> over(Following.Phase.ENDED)
            LiveSocket.Gone.NOT_INVITED -> over(Following.Phase.NOT_INVITED)
            // Looked at somewhere else, or signed out here: it's not over for that.
            LiveSocket.Gone.REPLACED, LiveSocket.Gone.SIGNED_OUT -> onDown()
        }
    }

    private fun over(phase: Following.Phase) {
        if (_state.value.over) return
        socket.close()
        _state.value = _state.value.copy(phase = phase, connected = false, riderOnline = false)
        onOver(phase)
    }

    private companion object {
        const val TAG = "AudioRouter"
    }
}
