package com.audiorouter.audio.fx

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/** Full scale of WebRTC's float audio, which uses the 16-bit range (±32768). */
const val FULL_SCALE = 32768.0

fun dbToGain(db: Double): Double = 10.0.pow(db / 20)

/**
 * "Even out volume": a gentle compressor working on 10 ms blocks. Quiet voices are lifted,
 * loud ones pulled down, and silence is left alone so background hiss isn't pumped up.
 */
class Leveler {
    private var gainDb = 0.0
    private var lastGain = 1.0

    fun reset() {
        gainDb = 0.0
        lastGain = 1.0
    }

    /** Processes [count] samples of [block] in place. */
    fun process(block: DoubleArray, count: Int) {
        if (count == 0) return
        var sum = 0.0
        for (i in 0 until count) sum += block[i] * block[i]
        val levelDb = 20 * log10(sqrt(sum / count) / FULL_SCALE + 1e-9)

        val targetDb = when {
            levelDb < SILENCE_DB -> gainDb // pauses and breathing: hold the gain
            levelDb > THRESHOLD_DB -> (THRESHOLD_DB - levelDb) * (1 - 1 / RATIO) + MAKEUP_DB
            else -> MAKEUP_DB
        }
        // Pull down fast (loud bursts), lift slowly (avoids pumping).
        val coeff = if (targetDb < gainDb) ATTACK else RELEASE
        gainDb += (targetDb - gainDb) * coeff

        // Ramp across the block so gain changes don't click.
        val newGain = dbToGain(gainDb)
        val step = (newGain - lastGain) / count
        var g = lastGain
        for (i in 0 until count) {
            g += step
            block[i] *= g
        }
        lastGain = newGain
    }

    private companion object {
        const val THRESHOLD_DB = -30.0
        const val RATIO = 3.0
        const val MAKEUP_DB = 8.0
        const val SILENCE_DB = -55.0
        const val ATTACK = 0.5 // per 10 ms block
        const val RELEASE = 0.04
    }
}

/**
 * Keeps peaks below the ceiling so boosts never clip into harsh distortion. Instant attack,
 * smooth release.
 */
class Limiter(private val ceiling: Double = FULL_SCALE * 0.89) {
    private var gain = 1.0
    private var releaseCoeff = 0.0

    fun configure(sampleRate: Int) {
        releaseCoeff = 1 - exp(-1.0 / (0.08 * sampleRate)) // ~80 ms
        gain = 1.0
    }

    fun process(x: Double): Double {
        val level = abs(x)
        val target = if (level * gain > ceiling) ceiling / level else 1.0
        gain = if (target < gain) target else gain + (target - gain) * releaseCoeff
        return (x * gain).coerceIn(-FULL_SCALE, FULL_SCALE - 1)
    }
}
