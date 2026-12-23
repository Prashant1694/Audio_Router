package com.audiorouter.media

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.edit
import com.audiorouter.Graph
import com.audiorouter.audio.AudioPorts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The helmet's (or any headset's) play/pause button. Android sends it to the app that played
 * media last, so this app only takes it while it has a use for it, by holding a media session
 * with a silent media stream:
 *  - a call ringing: press to answer, press twice (or hold) to decline;
 *  - a moment after a message was read out on a ride: press to reply by voice;
 *  - a voice reply being recorded: press to send it now, press twice to drop it.
 * The rest of the time your music app keeps its button.
 *
 * During a call Android itself handles the button (Bluetooth's headset profile), so it can't
 * hang up an Audio Router call. Main thread only.
 */
class HelmetButton(private val context: Context) {
    enum class Press { SINGLE, DOUBLE, LONG }

    /** Why the button is wanted right now; it's let go once none is left. */
    enum class Hold { RINGING, REPLY, RECORDING, TEST }

    /** The last press that reached the app (for the button test). */
    data class Seen(val key: String, val press: Press, val atMs: Long)

    private val main = Handler(Looper.getMainLooper())
    private val prefs = context.getSharedPreferences("helmet_button", Context.MODE_PRIVATE)
    private val holds = mutableSetOf<Hold>()
    private var session: MediaSession? = null
    private var silence: AudioTrack? = null

    private var pendingSingle: Runnable? = null
    private var pendingKey = ""
    private var longSent = false

    private var replyPeer: String? = null
    private var replyName = ""
    private val endReply = Runnable {
        replyPeer = null
        release(Hold.REPLY)
    }
    private val endTest = Runnable { release(Hold.TEST) }

    private val _last = MutableStateFlow<Seen?>(null)
    val last: StateFlow<Seen?> = _last.asStateFlow()

    private val _testing = MutableStateFlow(false)
    /** The button test is listening. */
    val testing: StateFlow<Boolean> = _testing.asStateFlow()

    /** A press has reached the app at least once, so the helmet's button works with it. */
    var works: Boolean = prefs.getBoolean(KEY_WORKS, false)
        private set

    fun hold(why: Hold) {
        if (!holds.add(why)) return
        if (why == Hold.TEST) _testing.value = true
        if (holds.size == 1) claim()
    }

    fun release(why: Hold) {
        if (!holds.remove(why)) return
        if (why == Hold.TEST) _testing.value = false
        if (holds.isEmpty()) letGo()
    }

    /** A call is ringing (or stopped ringing). */
    fun ringing(on: Boolean) = if (on) hold(Hold.RINGING) else release(Hold.RINGING)

    /** For the next while, a press replies to [peer] by voice. */
    fun offerReply(peer: String, name: String) {
        replyPeer = peer
        replyName = name
        main.removeCallbacks(endReply)
        main.postDelayed(endReply, REPLY_WINDOW_MS)
        hold(Hold.REPLY)
    }

    /** Listens for a press for a while, to show whether the helmet's button reaches the app. */
    fun test() {
        _last.value = null
        main.removeCallbacks(endTest)
        main.postDelayed(endTest, TEST_MS)
        hold(Hold.TEST)
    }

    fun stopTest() {
        main.removeCallbacks(endTest)
        release(Hold.TEST)
    }

    // ---------------------------------------------------------------- the media session

    private val callback = object : MediaSession.Callback() {
        override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
            @Suppress("DEPRECATION")
            val event = mediaButtonIntent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
            return onKey(event)
        }

        // Some Bluetooth stacks send the button as a command instead of a key.
        override fun onPlay() = tap("Play")

        override fun onPause() = tap("Pause")

        override fun onStop() = gesture("Stop", Press.LONG)

        override fun onSkipToNext() = gesture("Next", Press.DOUBLE)

        override fun onSkipToPrevious() = gesture("Previous", Press.DOUBLE)
    }

    private fun claim() {
        val s = session ?: MediaSession(context, "AudioRouter.button").also { session = it }
        s.setCallback(callback, main)
        s.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS,
                )
                .setState(PlaybackState.STATE_PLAYING, 0, 1f)
                .build(),
        )
        s.isActive = true
        startSilence()
    }

    private fun letGo() {
        pendingSingle?.let(main::removeCallbacks)
        pendingSingle = null
        stopSilence()
        session?.let {
            it.setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_STOPPED, 0, 0f).build())
            it.isActive = false
        }
    }

    /**
     * Android gives the button to the app that most recently started playing media, so play
     * silence while the button is wanted: on the same output as media (the earphones), never
     * moving anyone else's sound.
     */
    private fun startSilence() {
        if (silence != null) return
        silence = runCatching {
            val frames = SILENCE_RATE / 2
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SILENCE_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(frames * 2)
                .build()
            track.write(ShortArray(frames), 0, frames)
            track.setLoopPoints(0, frames, -1)
            AudioPorts.mediaOutput(context)?.let { track.setPreferredDevice(it) }
            track.play()
            track
        }.onFailure { Log.w(TAG, "Couldn't start the silent stream", it) }.getOrNull()
    }

    private fun stopSilence() {
        val track = silence ?: return
        silence = null
        runCatching { track.stop() }
        runCatching { track.release() }
    }

    // ---------------------------------------------------------------- presses

    private fun onKey(event: KeyEvent): Boolean {
        val name = when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> "Play/pause"
            KeyEvent.KEYCODE_MEDIA_PLAY -> "Play"
            KeyEvent.KEYCODE_MEDIA_PAUSE -> "Pause"
            KeyEvent.KEYCODE_HEADSETHOOK -> "Headset button"
            KeyEvent.KEYCODE_MEDIA_NEXT -> "Next"
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "Previous"
            KeyEvent.KEYCODE_MEDIA_STOP -> "Stop"
            else -> return false
        }
        when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) gesture(name, Press.DOUBLE)
            }
            KeyEvent.KEYCODE_MEDIA_STOP -> {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) gesture(name, Press.LONG)
            }
            else -> when {
                event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 -> {
                    longSent = false
                }
                event.action == KeyEvent.ACTION_DOWN && !longSent &&
                    (event.repeatCount > 0 || (event.flags and KeyEvent.FLAG_LONG_PRESS) != 0) -> {
                    longSent = true
                    pendingSingle?.let(main::removeCallbacks)
                    pendingSingle = null
                    gesture(name, Press.LONG)
                }
                event.action == KeyEvent.ACTION_UP && !longSent && (event.flags and KeyEvent.FLAG_CANCELED) == 0 -> tap(name)
            }
        }
        return true
    }

    /** One short press: waits a moment for a second one. */
    private fun tap(name: String) {
        val waiting = pendingSingle
        if (waiting != null) {
            main.removeCallbacks(waiting)
            pendingSingle = null
            gesture(pendingKey, Press.DOUBLE)
            return
        }
        pendingKey = name
        val single = Runnable {
            pendingSingle = null
            gesture(name, Press.SINGLE)
        }
        pendingSingle = single
        main.postDelayed(single, DOUBLE_PRESS_MS)
    }

    private fun gesture(key: String, press: Press) {
        _last.value = Seen(key, press, System.currentTimeMillis())
        if (!works) {
            works = true
            prefs.edit { putBoolean(KEY_WORKS, true) }
        }
        val calls = Graph.calls
        val call = calls.state.value
        val replies = Graph.ride.replies
        when {
            Hold.RINGING in holds && call != null -> {
                calls.log("Helmet button: $key (${press.name.lowercase()})")
                if (press == Press.SINGLE) calls.answerFromButton() else calls.decline()
            }
            Hold.TEST in holds -> Graph.ride.log("Button test: $key (${press.name.lowercase()})")
            replies.busy -> if (press == Press.SINGLE) replies.finish() else replies.cancel()
            replyPeer != null && press == Press.SINGLE -> {
                val peer = replyPeer ?: return
                main.removeCallbacks(endReply)
                replyPeer = null
                release(Hold.REPLY)
                replies.replyNow(peer, replyName)
            }
        }
    }

    private companion object {
        const val TAG = "AudioRouter"
        const val KEY_WORKS = "works"
        const val SILENCE_RATE = 16_000
        const val DOUBLE_PRESS_MS = 450L
        const val REPLY_WINDOW_MS = 45_000L
        const val TEST_MS = 30_000L
    }
}
