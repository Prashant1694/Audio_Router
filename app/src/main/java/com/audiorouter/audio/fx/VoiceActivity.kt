package com.audiorouter.audio.fx

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Tells speech from steady background noise, one block at a time, by loudness: a block is speech
 * when its level in the voice band (200–3500 Hz, so wind rumble counts less) stands [marginDb]
 * above the tracked noise floor and above -60 dBFS. The floor drops quickly to quieter levels but
 * creeps up only ~0.7 dB/s, so steady wind or engine noise becomes the floor while speech, which
 * keeps pausing, does not. When even the quietest block of the last 2–4 s is well above the floor
 * (the noise got louder, e.g. riding faster), the floor catches up at 6 dB/s, but never above that
 * quietest block, so even unbroken speech keeps its louder syllables above it. Speech stays
 * flagged for [hangoverMs] after the last loud block, so word endings are not cut.
 */
class VoiceActivityDetector(
    sampleRate: Int,
    hangoverMs: Int = 300,
    private val marginDb: Double = 9.0,
) {
    private val rate = max(sampleRate, 1_000)
    private val highPass = Biquad().apply { setHighPass(rate, 200.0, BUTTERWORTH_Q) }
    private val lowPass = LowPass(rate, 3500.0)
    private val hangoverSamples = hangoverMs.coerceAtLeast(0).toLong() * rate / 1000
    private var started = false
    private var hangoverLeft = 0L
    private var speech = false

    // Quietest block level of the current and the previous 2 s segment.
    private val segmentSamples = SEGMENT_S * rate
    private var segmentFill = 0
    private var segmentMin = Double.POSITIVE_INFINITY
    private var previousMin = Double.POSITIVE_INFINITY

    /** Voice-band RMS level of the last block, in dBFS (full scale 32768). */
    @Volatile
    var levelDb = SILENT_DB
        private set

    /** The tracked background level, in dBFS. */
    @Volatile
    var noiseFloorDb = SILENT_DB
        private set

    /** Looks at [count] samples of [frame] (not changed). True = speech, including the hangover. */
    fun process(frame: FloatArray, count: Int): Boolean {
        val n = min(count, frame.size)
        if (n <= 0) return speech
        var sum = 0.0
        for (i in 0 until n) {
            val x = frame[i]
            val y = lowPass.process(highPass.process(if (x.isFinite()) x.toDouble() else 0.0))
            sum += y * y
        }
        val level = 10 * log10(sum / n / (FULL_SCALE * FULL_SCALE) + 1e-12)
        val seconds = n.toDouble() / rate
        if (!started) {
            noiseFloorDb = level
            started = true
        }
        segmentMin = min(segmentMin, level)
        val recentMin = min(segmentMin, previousMin)
        segmentFill += n
        if (segmentFill >= segmentSamples) {
            previousMin = segmentMin
            segmentMin = Double.POSITIVE_INFINITY
            segmentFill = 0
        }
        val floor = noiseFloorDb
        val loud = level > floor + marginDb && level > MIN_SPEECH_DB

        noiseFloorDb = when {
            level < floor -> floor + (level - floor) * (1 - exp(-seconds / FALL_TIME_S))
            recentMin > floor + CATCH_UP_DB -> min(recentMin, floor + FAST_RISE_DB_PER_S * seconds)
            else -> min(level, floor + SLOW_RISE_DB_PER_S * seconds)
        }
        hangoverLeft = if (loud) hangoverSamples else max(0L, hangoverLeft - n)
        levelDb = level
        speech = loud || hangoverLeft > 0
        return speech
    }

    fun reset() {
        highPass.reset()
        lowPass.reset()
        started = false
        hangoverLeft = 0
        speech = false
        segmentFill = 0
        segmentMin = Double.POSITIVE_INFINITY
        previousMin = Double.POSITIVE_INFINITY
        levelDb = SILENT_DB
        noiseFloorDb = SILENT_DB
    }

    private companion object {
        const val SILENT_DB = -120.0
        const val MIN_SPEECH_DB = -60.0
        const val FALL_TIME_S = 0.05
        const val SLOW_RISE_DB_PER_S = 0.7
        const val FAST_RISE_DB_PER_S = 6.0
        const val CATCH_UP_DB = 3.0
        const val SEGMENT_S = 2
        const val BUTTERWORTH_Q = 0.7071
    }
}

/**
 * Turns the mic down between sentences: full volume while [detector] hears speech (opening in
 * ~5 ms), then a ~150 ms fade down to [closedGainDb] once its hangover has run out.
 */
class NoiseGate(sampleRate: Int, closedGainDb: Double = -30.0) {
    private val rate = max(sampleRate, 1_000)

    /** The detector the gate follows; its levels can be shown in the UI. */
    val detector = VoiceActivityDetector(rate)

    /** How far down the gate goes when closed, in dB (-80..0). */
    @Volatile
    var closedGainDb: Double = clampClosed(closedGainDb)
        set(value) {
            field = clampClosed(value)
        }

    private var gain = 1.0

    /** True while speech (or its hangover) holds the gate open. */
    @Volatile
    var open = true
        private set

    /** Gates [count] samples of [block] in place. [enabled] = false: unity gain (after a ~5 ms fade back up). */
    fun process(block: FloatArray, count: Int, enabled: Boolean) {
        val n = min(count, block.size)
        if (n <= 0) return
        val speech = detector.process(block, n)
        open = speech
        val closedDb = closedGainDb
        if (!enabled && gain == 1.0) return
        val closed = dbToGain(closedDb)
        val range = max(-closedDb, 1.0) // dB between closed and open
        val up = 10.0.pow(range / 20 / (ATTACK_S * rate)) // per-sample steps, straight lines in dB
        val down = 10.0.pow(-range / 20 / (RELEASE_S * rate))
        val opening = !enabled || speech
        for (i in 0 until n) {
            gain = if (opening) min(1.0, gain * up) else max(closed, gain * down)
            block[i] = (block[i] * gain).toFloat()
        }
        if (abs(gain - 1.0) < 1e-9) gain = 1.0
    }

    private companion object {
        const val ATTACK_S = 0.005
        const val RELEASE_S = 0.15

        fun clampClosed(db: Double) = if (db.isNaN()) -30.0 else db.coerceIn(-80.0, 0.0)
    }
}

/** Second-order low-pass (Audio EQ Cookbook) for the top edge of the voice band. */
private class LowPass(sampleRate: Int, freq: Double, q: Double = 0.7071) {
    private val b0: Double
    private val b1: Double
    private val b2: Double
    private val a1: Double
    private val a2: Double
    private var z1 = 0.0
    private var z2 = 0.0

    init {
        val w0 = 2 * PI * freq.coerceIn(10.0, sampleRate * 0.45) / sampleRate
        val alpha = sin(w0) / (2 * q)
        val cosW = cos(w0)
        val a0 = 1 + alpha
        b0 = (1 - cosW) / 2 / a0
        b1 = (1 - cosW) / a0
        b2 = b0
        a1 = -2 * cosW / a0
        a2 = (1 - alpha) / a0
    }

    fun process(x: Double): Double {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        if (abs(z1) < 1e-15) z1 = 0.0
        if (abs(z2) < 1e-15) z2 = 0.0
        return y
    }

    fun reset() {
        z1 = 0.0
        z2 = 0.0
    }
}
