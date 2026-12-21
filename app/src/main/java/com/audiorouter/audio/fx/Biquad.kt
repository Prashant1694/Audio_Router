package com.audiorouter.audio.fx

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One second-order IIR filter section, designed with the formulas from Robert Bristow-Johnson's
 * "Audio EQ Cookbook". Not thread-safe: each audio thread owns its own filters.
 */
class Biquad {
    private var b0 = 1.0
    private var b1 = 0.0
    private var b2 = 0.0
    private var a1 = 0.0
    private var a2 = 0.0
    private var z1 = 0.0
    private var z2 = 0.0

    fun process(x: Double): Double {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        // Flush tiny values so long silences can't leave the filter crawling through denormals.
        if (abs(z1) < 1e-15) z1 = 0.0
        if (abs(z2) < 1e-15) z2 = 0.0
        return y
    }

    fun reset() {
        z1 = 0.0
        z2 = 0.0
    }

    fun setPassThrough() = set(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)

    /** Bell-shaped boost or cut around [freq]. */
    fun setPeaking(sampleRate: Int, freq: Double, gainDb: Double, q: Double) {
        val a = 10.0.pow(gainDb / 40)
        val w0 = omega(sampleRate, freq)
        val alpha = sin(w0) / (2 * q)
        val cosW = cos(w0)
        set(1 + alpha * a, -2 * cosW, 1 - alpha * a, 1 + alpha / a, -2 * cosW, 1 - alpha / a)
    }

    /** Boost or cut everything below [freq] (shelf slope 1). */
    fun setLowShelf(sampleRate: Int, freq: Double, gainDb: Double) {
        val a = 10.0.pow(gainDb / 40)
        val w0 = omega(sampleRate, freq)
        val cosW = cos(w0)
        val alpha = sin(w0) / 2 * sqrt(2.0)
        val k = 2 * sqrt(a) * alpha
        set(
            a * ((a + 1) - (a - 1) * cosW + k),
            2 * a * ((a - 1) - (a + 1) * cosW),
            a * ((a + 1) - (a - 1) * cosW - k),
            (a + 1) + (a - 1) * cosW + k,
            -2 * ((a - 1) + (a + 1) * cosW),
            (a + 1) + (a - 1) * cosW - k,
        )
    }

    /** Boost or cut everything above [freq] (shelf slope 1). */
    fun setHighShelf(sampleRate: Int, freq: Double, gainDb: Double) {
        val a = 10.0.pow(gainDb / 40)
        val w0 = omega(sampleRate, freq)
        val cosW = cos(w0)
        val alpha = sin(w0) / 2 * sqrt(2.0)
        val k = 2 * sqrt(a) * alpha
        set(
            a * ((a + 1) + (a - 1) * cosW + k),
            -2 * a * ((a - 1) + (a + 1) * cosW),
            a * ((a + 1) + (a - 1) * cosW - k),
            (a + 1) - (a - 1) * cosW + k,
            2 * ((a - 1) - (a + 1) * cosW),
            (a + 1) - (a - 1) * cosW - k,
        )
    }

    /** Removes everything below [freq]. Two of these with Q 0.54 and 1.31 make a 4th-order Butterworth. */
    fun setHighPass(sampleRate: Int, freq: Double, q: Double) {
        val w0 = omega(sampleRate, freq)
        val cosW = cos(w0)
        val alpha = sin(w0) / (2 * q)
        set((1 + cosW) / 2, -(1 + cosW), (1 + cosW) / 2, 1 + alpha, -2 * cosW, 1 - alpha)
    }

    private fun omega(sampleRate: Int, freq: Double): Double =
        2 * PI * freq.coerceIn(10.0, sampleRate * 0.45) / sampleRate

    private fun set(nb0: Double, nb1: Double, nb2: Double, a0: Double, na1: Double, na2: Double) {
        b0 = nb0 / a0
        b1 = nb1 / a0
        b2 = nb2 / a0
        a1 = na1 / a0
        a2 = na2 / a0
    }

    companion object {
        /** Q values of the two sections of a 4th-order Butterworth filter. */
        val BUTTERWORTH_4_Q = doubleArrayOf(0.5411961, 1.3065630)
    }
}
