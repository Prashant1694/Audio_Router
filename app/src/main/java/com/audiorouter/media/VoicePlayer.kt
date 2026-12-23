package com.audiorouter.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import com.audiorouter.audio.AudioPorts
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Plays voice notes and spoken messages, one at a time, to the output chosen in the Audio tab
 * (by default the earphones). Other audio (music, navigation) is ducked while it plays.
 * Main thread only.
 */
class VoicePlayer(private val context: Context) {

    /** What is playing. [id]: the chat message (or other caller-chosen id). */
    data class Playing(val id: String, val positionMs: Long, val durationMs: Long, val paused: Boolean)

    enum class Kind {
        /** A voice note you chose to play. */
        VOICE_NOTE,
        /** The app speaking by itself (a message read aloud, an alert): ducks navigation too. */
        ANNOUNCEMENT,
    }

    private val audio = context.getSystemService(AudioManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _playing = MutableStateFlow<Playing?>(null)
    val playing: StateFlow<Playing?> = _playing.asStateFlow()

    private var player: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null
    private var ticker: Job? = null
    private var onDone: ((finished: Boolean) -> Unit)? = null

    /**
     * Plays [file]. [onDone] gets true if it played to the end, false if it was stopped or failed.
     * Returns false if it couldn't start.
     */
    fun play(
        id: String,
        file: File,
        kind: Kind = Kind.VOICE_NOTE,
        output: AudioDeviceInfo? = AudioPorts.mediaOutput(context),
        startMs: Long = 0,
        onDone: ((finished: Boolean) -> Unit)? = null,
    ): Boolean {
        stop()
        if (!file.exists()) {
            onDone?.invoke(false)
            return false
        }
        val attributes = AudioAttributes.Builder()
            .setUsage(if (kind == Kind.ANNOUNCEMENT) AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE else AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(attributes)
            mp.setDataSource(file.path)
            mp.prepare()
        } catch (e: Exception) {
            mp.release()
            onDone?.invoke(false)
            return false
        }
        if (output != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) mp.setPreferredDevice(output)
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause()
            }
            .build()
        audio.requestAudioFocus(request)
        focus = request
        player = mp
        this.onDone = onDone
        mp.setOnCompletionListener { end(finished = true) }
        mp.setOnErrorListener { _, _, _ ->
            end(finished = false)
            true
        }
        if (startMs > 0 && startMs < mp.duration) mp.seekTo(startMs.toInt())
        mp.start()
        _playing.value = Playing(id, mp.currentPosition.toLong(), mp.duration.toLong(), paused = false)
        ticker = scope.launch {
            while (isActive) {
                delay(100)
                val p = player ?: break
                _playing.value = _playing.value?.copy(positionMs = runCatching { p.currentPosition.toLong() }.getOrDefault(0))
            }
        }
        return true
    }

    /** Plays [id] if something else (or nothing) is playing, else pauses/resumes it. */
    fun toggle(id: String, file: File, onDone: ((Boolean) -> Unit)? = null) {
        val now = _playing.value
        when {
            now == null || now.id != id -> play(id, file, onDone = onDone)
            now.paused -> resume()
            else -> pause()
        }
    }

    fun pause() {
        val p = player ?: return
        if (p.isPlaying) p.pause()
        _playing.value = _playing.value?.copy(paused = true, positionMs = p.currentPosition.toLong())
    }

    fun resume() {
        val p = player ?: return
        focus?.let { audio.requestAudioFocus(it) }
        p.start()
        _playing.value = _playing.value?.copy(paused = false)
    }

    fun seekTo(fraction: Float) {
        val p = player ?: return
        val ms = (p.duration * fraction.coerceIn(0f, 1f)).toInt()
        p.seekTo(ms)
        _playing.value = _playing.value?.copy(positionMs = ms.toLong())
    }

    fun stop() {
        if (player != null) end(finished = false)
    }

    private fun end(finished: Boolean) {
        ticker?.cancel()
        ticker = null
        player?.let { p ->
            runCatching { p.stop() }
            p.release()
        }
        player = null
        focus?.let { audio.abandonAudioFocusRequest(it) }
        focus = null
        _playing.value = null
        val done = onDone
        onDone = null
        done?.invoke(finished)
    }
}
