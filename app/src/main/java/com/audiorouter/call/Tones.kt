package com.audiorouter.call

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** Rings and vibrates for an incoming call, following the phone's ringer switch. */
class IncomingRinger(context: Context) {
    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null

    // Android 8 has no looping ringtones: restart it when it finishes.
    private val replay = object : Runnable {
        override fun run() {
            ringtone?.let { if (!it.isPlaying) it.play() }
            handler.postDelayed(this, 1000)
        }
    }

    fun start() {
        stop()
        val ringerMode = appContext.getSystemService(AudioManager::class.java).ringerMode
        if (ringerMode != AudioManager.RINGER_MODE_SILENT) vibrate()
        if (ringerMode == AudioManager.RINGER_MODE_NORMAL) {
            ringtone = RingtoneManager.getRingtone(appContext, Settings.System.DEFAULT_RINGTONE_URI)?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isLooping = true
                play()
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) handler.postDelayed(replay, 1000)
        }
    }

    fun stop() {
        handler.removeCallbacks(replay)
        runCatching { ringtone?.stop() }
        ringtone = null
        vibrator?.cancel()
        vibrator = null
    }

    private fun vibrate() {
        val v = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            appContext.getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            appContext.getSystemService(Vibrator::class.java)
        }
        if (!v.hasVibrator()) return
        val pattern = VibrationEffect.createWaveform(longArrayOf(0, 700, 900), 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            v.vibrate(pattern, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_RINGTONE))
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(
                pattern,
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build(),
            )
        }
        vibrator = v
    }
}

/**
 * The "ring ring" you hear while the other phone rings. Played on the call output (e.g. your
 * earphones), which also keeps Android from dropping call mode before the call connects.
 */
class RingbackPlayer {
    private var track: AudioTrack? = null

    fun start(router: CallAudioRouter) {
        if (track != null) return
        val pcm = ringbackPattern()
        val created = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    // Same kind of stream as the call itself: the routing the Routing Lab proved on the phone.
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.size * 2)
                .build()
        }.getOrNull() ?: return
        if (created.state == AudioTrack.STATE_UNINITIALIZED) {
            created.release()
            return
        }
        created.write(pcm, 0, pcm.size)
        created.setLoopPoints(0, pcm.size, -1)
        router.pin(created)
        runCatching { created.play() }
        track = created
    }

    fun stop(router: CallAudioRouter) {
        val current = track ?: return
        track = null
        router.unpin(current)
        runCatching { current.stop() }
        current.release()
    }

    /** 400 + 450 Hz double ring: 0.4 s on, 0.2 s off, 0.4 s on, 2 s off. */
    private fun ringbackPattern(): ShortArray {
        val segments = listOf(0.4 to true, 0.2 to false, 0.4 to true, 2.0 to false)
        val total = segments.sumOf { (it.first * RATE).toInt() }
        val pcm = ShortArray(total)
        var offset = 0
        for ((seconds, on) in segments) {
            val length = (seconds * RATE).toInt()
            if (on) {
                val fade = RATE / 100 // 10 ms fades, no clicks
                for (i in 0 until length) {
                    val t = i.toDouble() / RATE
                    val envelope = min(1.0, min(i, length - 1 - i).toDouble() / fade)
                    val value = (sin(2 * PI * 400 * t) + sin(2 * PI * 450 * t)) * 0.5 * envelope * LEVEL
                    pcm[offset + i] = value.toInt().toShort()
                }
            }
            offset += length
        }
        return pcm
    }

    private companion object {
        const val RATE = 16_000
        const val LEVEL = 32767 * 0.18
    }
}
