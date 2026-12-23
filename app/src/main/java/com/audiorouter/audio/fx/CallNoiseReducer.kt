package com.audiorouter.audio.fx

import android.content.Context
import android.media.AudioFormat
import androidx.core.content.edit
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min
import kotlin.math.roundToInt

/** Noise pictures learned for each mic (the helmet's noise isn't the phone's), kept between calls. */
class NoiseProfiles(context: Context) {
    private val prefs = context.getSharedPreferences("noise", Context.MODE_PRIVATE)

    fun get(micKey: String): NoiseProfile? = prefs.getString(micKey, null)?.let(NoiseProfile::decode)

    fun has(micKey: String): Boolean = prefs.contains(micKey)

    fun save(micKey: String, profile: NoiseProfile) = prefs.edit { putString(micKey, profile.encode()) }

    fun clear(micKey: String) = prefs.edit { remove(micKey) }
}

/**
 * [NoiseReducer] on the call's raw mic samples (16-bit PCM from WebRTC's recorder, 10 ms blocks),
 * after the wind filter and before WebRTC's own echo and noise processing. Uses the noise learned
 * for the current mic, and follows slowly changing noise by itself. Stands aside on the phone's
 * loudspeaker, where it would get in the way of echo cancelling.
 *
 * [process] runs on WebRTC's recording thread; everything else may be called from any thread.
 */
class CallNoiseReducer(private val settings: SoundSettings, private val profiles: NoiseProfiles) {
    private val reducer = NoiseReducer().apply { adaptive = true }
    private var rate = 0
    private var active = false
    private var floats = FloatArray(960)

    @Volatile private var micKey: String = DEFAULT_MIC

    /** The call plays on the phone's loudspeaker (set by the router). */
    @Volatile var speakerphone = false

    /** Called (on the audio thread) once [learn] has its picture of the noise; it's saved and in use. */
    @Volatile var onLearned: (() -> Unit)? = null

    init {
        reducer.onLearned = { profile ->
            profiles.save(micKey, profile)
            onLearned?.invoke()
        }
    }

    val learning: Boolean get() = reducer.isLearning

    /** The mic in use ([AudioEndpoint.key] style, or [DEFAULT_MIC]): picks its learned noise. */
    fun setMic(key: String?) {
        val k = key ?: DEFAULT_MIC
        micKey = k
        reducer.setProfile(profiles.get(k))
    }

    fun hasProfile(): Boolean = profiles.has(micKey)

    /** Listens to [ms] of noise (you not talking) and keeps it as this mic's noise. */
    fun learn(ms: Int = LEARN_MS) = reducer.startLearning(ms)

    fun forget() {
        profiles.clear(micKey)
        reducer.setProfile(null)
    }

    fun process(buffer: ByteBuffer, audioFormat: Int, channelCount: Int, sampleRate: Int, bytes: Int) {
        val on = settings.current.noiseReduction && !speakerphone
        if ((!on && !reducer.isLearning) || audioFormat != AudioFormat.ENCODING_PCM_16BIT || channelCount != 1 || sampleRate <= 0) {
            active = false
            return
        }
        if (!active || sampleRate != rate) {
            // Fresh start: no stale samples from before it was switched off.
            reducer.configure(sampleRate)
            rate = sampleRate
            active = true
        }
        reducer.strength = if (on) STRENGTH else 0f
        val data = buffer.duplicate().order(ByteOrder.nativeOrder())
        val n = min(bytes, data.capacity()) / 2
        if (n <= 0) return
        if (floats.size < n) floats = FloatArray(n)
        for (i in 0 until n) floats[i] = data.getShort(i * 2).toFloat()
        reducer.process(floats, n)
        for (i in 0 until n) data.putShort(i * 2, floats[i].roundToInt().coerceIn(-32768, 32767).toShort())
    }

    companion object {
        const val DEFAULT_MIC = "in|default"
        const val LEARN_MS = 3_000
        private const val STRENGTH = 0.85f
    }
}
