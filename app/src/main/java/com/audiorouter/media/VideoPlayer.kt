package com.audiorouter.media

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.util.Log
import android.view.Surface
import android.view.TextureView
import androidx.core.content.ContextCompat
import com.audiorouter.audio.AudioPorts
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Plays one video from a chat on a [TextureView] (it is the view's listener), with the sound on
 * the output chosen in the Audio tab, like voice notes. Starts by itself. [muted]: during a call.
 * Main thread only.
 */
class VideoPlayer(private val context: Context, file: File, private val muted: Boolean) : TextureView.SurfaceTextureListener {

    data class State(
        val ready: Boolean = false,
        val playing: Boolean = false,
        val ended: Boolean = false,
        /** This phone can't play it. */
        val failed: Boolean = false,
        val positionMs: Long = 0,
        val durationMs: Long = 0,
        val width: Int = 0,
        val height: Int = 0,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val audio = context.getSystemService(AudioManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val player = MediaPlayer()
    private var surface: Surface? = null
    private var ticker: Job? = null
    private var released = false
    private var seeking = false
    private var nextSeek: Long? = null

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
        .build()

    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { change ->
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause()
        }
        .build()

    /** The earphones were unplugged or the helmet left: don't go on out loud. */
    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = pause()
    }

    init {
        ContextCompat.registerReceiver(
            context,
            unplugged,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        player.setOnPreparedListener {
            _state.update { it.copy(ready = true, durationMs = player.duration.toLong().coerceAtLeast(0)) }
            play()
        }
        player.setOnVideoSizeChangedListener { _, w, h -> if (w > 0 && h > 0) _state.update { it.copy(width = w, height = h) } }
        player.setOnSeekCompleteListener {
            seeking = false
            nextSeek?.let { next ->
                nextSeek = null
                seekTo(next)
            }
        }
        player.setOnCompletionListener {
            stopTicking()
            audio.abandonAudioFocusRequest(focus)
            _state.update { it.copy(playing = false, ended = true, positionMs = it.durationMs) }
        }
        player.setOnErrorListener { _, what, extra ->
            Log.w(TAG, "Can't play a video ($what, $extra)")
            fail()
            true
        }
        try {
            player.setAudioAttributes(attributes)
            player.setDataSource(file.path)
            if (muted) {
                player.setVolume(0f, 0f)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                AudioPorts.mediaOutput(context)?.let(player::setPreferredDevice)
            }
            player.prepareAsync()
        } catch (e: Exception) {
            Log.w(TAG, "Can't open a video", e)
            fail()
        }
    }

    fun toggle() = if (_state.value.playing) pause() else play()

    fun play() {
        if (released || !_state.value.ready || _state.value.failed) return
        if (!muted && audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_FAILED) return
        player.start() // (from the beginning after the end)
        _state.update { it.copy(playing = true, positionMs = if (it.ended) 0 else it.positionMs, ended = false) }
        ticker?.cancel()
        ticker = scope.launch {
            while (true) {
                delay(100)
                if (!seeking) _state.update { it.copy(positionMs = player.currentPosition.toLong().coerceIn(0, it.durationMs)) }
            }
        }
    }

    fun pause() {
        if (released || !_state.value.playing) return
        player.pause()
        stopTicking()
        audio.abandonAudioFocusRequest(focus)
        _state.update { it.copy(playing = false) }
    }

    /** Jumps to [ms]. While one jump is under way only the latest next one counts, so sliding along stays smooth. */
    fun seekTo(ms: Long) {
        if (released || !_state.value.ready || _state.value.failed) return
        val to = ms.coerceIn(0, _state.value.durationMs)
        _state.update { it.copy(positionMs = to, ended = false) }
        if (seeking) {
            nextSeek = to
            return
        }
        seeking = true
        player.seekTo(to, MediaPlayer.SEEK_CLOSEST)
    }

    fun release() {
        if (released) return
        released = true
        scope.cancel()
        context.unregisterReceiver(unplugged)
        audio.abandonAudioFocusRequest(focus)
        player.release()
        surface?.release()
        surface = null
    }

    private fun fail() {
        stopTicking()
        audio.abandonAudioFocusRequest(focus)
        _state.update { it.copy(failed = true, playing = false) }
    }

    private fun stopTicking() {
        ticker?.cancel()
        ticker = null
    }

    // ---------------------------------------------------------------- the view it's shown on

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        if (released) return
        surface = Surface(texture).also(player::setSurface)
        // Back from the background, paused: show the picture it stopped at.
        if (_state.value.ready && !_state.value.playing) seekTo(_state.value.positionMs)
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        if (!released) player.setSurface(null)
        surface?.release()
        surface = null
        return true
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    private companion object {
        const val TAG = "AudioRouter"
    }
}
