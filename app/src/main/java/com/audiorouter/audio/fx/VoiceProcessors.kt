package com.audiorouter.audio.fx

import android.media.AudioFormat
import org.webrtc.ExternalAudioProcessingFactory
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * The three places where calls get their sound tweaks. All of them run on WebRTC's own audio
 * threads, in 10 ms blocks, so they add no extra delay.
 */

/**
 * The other person's voice, just before it is played: EQ → even-out → boost → limiter.
 * WebRTC hands over float samples in the 16-bit range (one 10 ms block, full band).
 */
class IncomingVoiceProcessor(private val settings: SoundSettings) : ExternalAudioProcessingFactory.AudioProcessing {
    private var sampleRate = 48_000
    private var configuredFor: SoundParams? = null
    private var configuredRate = 0
    private val bass = Biquad()
    private val clarity = Biquad()
    private val treble = Biquad()
    private val leveler = Leveler()
    private val limiter = Limiter()
    private var gain = 1.0
    private var work = DoubleArray(480)
    private var bypassed = true
    private var tapBuffer = FloatArray(480)

    /** Gets each block of the other person's voice as it arrived, before any tweaks (e.g. to record). Mustn't block. */
    @Volatile var tap: ((block: FloatArray, count: Int, sampleRate: Int) -> Unit)? = null

    override fun initialize(sampleRateHz: Int, numChannels: Int) {
        sampleRate = sampleRateHz
        configuredFor = null
    }

    override fun reset(newRate: Int) {
        sampleRate = newRate
        configuredFor = null
    }

    override fun process(numBands: Int, numFrames: Int, buffer: ByteBuffer) {
        tap?.let { t ->
            val floats = buffer.order(ByteOrder.nativeOrder()).asFloatBuffer()
            val n = min(numFrames, floats.capacity())
            if (tapBuffer.size < n) tapBuffer = FloatArray(n)
            floats.get(tapBuffer, 0, n)
            t(tapBuffer, n, sampleRate)
        }
        val p = settings.current
        if (p.incomingFlat) {
            bypassed = true
            return
        }
        if (bypassed || p != configuredFor || sampleRate != configuredRate) configure(p, fresh = bypassed)
        bypassed = false

        val floats = buffer.order(ByteOrder.nativeOrder()).asFloatBuffer()
        val n = min(numFrames, floats.capacity())
        if (work.size < n) work = DoubleArray(n)
        for (i in 0 until n) work[i] = floats.get(i).toDouble()

        if (p.bassDb != 0f || p.clarityDb != 0f || p.trebleDb != 0f) {
            for (i in 0 until n) work[i] = treble.process(clarity.process(bass.process(work[i])))
        }
        if (p.evenOut) leveler.process(work, n)

        val target = dbToGain(p.boostDb.toDouble())
        val step = (target - gain) / n
        for (i in 0 until n) {
            gain += step
            floats.put(i, limiter.process(work[i] * gain).toFloat())
        }
        gain = target
    }

    private fun configure(p: SoundParams, fresh: Boolean) {
        bass.setLowShelf(sampleRate, 200.0, p.bassDb.toDouble())
        clarity.setPeaking(sampleRate, 2500.0, p.clarityDb.toDouble(), 0.9)
        treble.setHighShelf(sampleRate, 6000.0, p.trebleDb.toDouble())
        if (fresh || sampleRate != configuredRate) {
            bass.reset()
            clarity.reset()
            treble.reset()
            leveler.reset()
            limiter.configure(sampleRate)
            gain = 1.0
        }
        configuredFor = p
        configuredRate = sampleRate
    }
}

/** Your voice after WebRTC's echo/noise cleanup, just before it is encoded: mic boost → limiter. */
class OutgoingVoiceProcessor(private val settings: SoundSettings) : ExternalAudioProcessingFactory.AudioProcessing {
    private var sampleRate = 48_000
    private var configuredRate = 0
    private val limiter = Limiter()
    private var gain = 1.0
    private var tapBuffer = FloatArray(480)

    /** Gets each block of your voice as it's sent (e.g. to record). Mustn't block. */
    @Volatile var tap: ((block: FloatArray, count: Int, sampleRate: Int) -> Unit)? = null

    override fun initialize(sampleRateHz: Int, numChannels: Int) {
        sampleRate = sampleRateHz
    }

    override fun reset(newRate: Int) {
        sampleRate = newRate
    }

    override fun process(numBands: Int, numFrames: Int, buffer: ByteBuffer) {
        boost(numFrames, buffer)
        tap?.let { t ->
            val floats = buffer.order(ByteOrder.nativeOrder()).asFloatBuffer()
            val n = min(numFrames, floats.capacity())
            if (tapBuffer.size < n) tapBuffer = FloatArray(n)
            floats.get(tapBuffer, 0, n)
            t(tapBuffer, n, sampleRate)
        }
    }

    private fun boost(numFrames: Int, buffer: ByteBuffer) {
        val boostDb = settings.current.micBoostDb
        if (boostDb == 0f && gain == 1.0) return
        if (sampleRate != configuredRate) {
            limiter.configure(sampleRate)
            configuredRate = sampleRate
        }
        val floats = buffer.order(ByteOrder.nativeOrder()).asFloatBuffer()
        val n = min(numFrames, floats.capacity())
        if (n == 0) return
        val target = dbToGain(boostDb.toDouble())
        val step = (target - gain) / n
        for (i in 0 until n) {
            gain += step
            floats.put(i, limiter.process(floats.get(i) * gain).toFloat())
        }
        gain = target
    }
}

/**
 * Wind filter: a steep high-pass (4th-order Butterworth at 150 Hz) on the raw mic samples,
 * before WebRTC's noise suppression and gain control see them. Wind buffeting and engine
 * rumble sit mostly below that; speech intelligibility starts around 300 Hz.
 */
class WindFilter(private val settings: SoundSettings) {
    private var rate = 0
    private var channels = 0
    private var filters: Array<Array<Biquad>> = emptyArray()
    private var active = false

    fun process(buffer: ByteBuffer, audioFormat: Int, channelCount: Int, sampleRate: Int, bytes: Int) {
        if (!settings.current.windFilter) {
            active = false
            return
        }
        if (audioFormat != AudioFormat.ENCODING_PCM_16BIT || channelCount <= 0 || sampleRate <= 0) return
        if (!active || rate != sampleRate || channels != channelCount) configure(sampleRate, channelCount)
        active = true

        val data = buffer.duplicate().order(ByteOrder.nativeOrder())
        val samples = min(bytes, data.capacity()) / 2
        for (i in 0 until samples) {
            val chain = filters[i % channelCount]
            var x = data.getShort(i * 2).toDouble()
            for (f in chain) x = f.process(x)
            data.putShort(i * 2, x.roundToInt().coerceIn(-32768, 32767).toShort())
        }
    }

    private fun configure(sampleRate: Int, channelCount: Int) {
        rate = sampleRate
        channels = channelCount
        filters = Array(channelCount) {
            Array(Biquad.BUTTERWORTH_4_Q.size) { s ->
                Biquad().apply { setHighPass(sampleRate, CUTOFF_HZ, Biquad.BUTTERWORTH_4_Q[s]) }
            }
        }
    }

    private companion object {
        const val CUTOFF_HZ = 150.0
    }
}
