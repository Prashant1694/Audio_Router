package com.audiorouter.audio.fx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class SoundProcessingTest {
    private val rate = 48_000

    /** Steady-state gain in dB for a sine at [freq] (the first half second is settling time). */
    private fun gainDb(freq: Double, amplitude: Double = 10_000.0, process: (Double) -> Double): Double {
        var inPower = 0.0
        var outPower = 0.0
        for (i in 0 until rate) {
            val x = amplitude * sin(2 * PI * freq * i / rate)
            val y = process(x)
            if (i >= rate / 2) {
                inPower += x * x
                outPower += y * y
            }
        }
        return 10 * log10(outPower / inPower)
    }

    private fun windFilter(): (Double) -> Double {
        val sections = Biquad.BUTTERWORTH_4_Q.map { q -> Biquad().apply { setHighPass(rate, 150.0, q) } }
        return { x -> sections.fold(x) { acc, section -> section.process(acc) } }
    }

    @Test
    fun windFilterCutsRumbleAndKeepsVoice() {
        assertTrue("40 Hz rumble should drop > 40 dB", gainDb(40.0, process = windFilter()) < -40)
        assertEquals("-3 dB at the 150 Hz cutoff (Butterworth)", -3.0, gainDb(150.0, process = windFilter()), 0.3)
        assertEquals("speech band untouched", 0.0, gainDb(1000.0, process = windFilter()), 0.1)
    }

    @Test
    fun clarityBoostsTwoAndAHalfKilohertz() {
        val peak = Biquad().apply { setPeaking(rate, 2500.0, 6.0, 0.9) }
        assertEquals(6.0, gainDb(2500.0, process = peak::process), 0.1)
        val far = Biquad().apply { setPeaking(rate, 2500.0, 6.0, 0.9) }
        assertEquals(0.0, gainDb(100.0, process = far::process), 0.3)
    }

    @Test
    fun shelvesBoostTheirEndOnly() {
        val bass = Biquad().apply { setLowShelf(rate, 200.0, 6.0) }
        assertEquals(6.0, gainDb(20.0, process = bass::process), 0.5)
        val bassHigh = Biquad().apply { setLowShelf(rate, 200.0, 6.0) }
        assertEquals(0.0, gainDb(5000.0, process = bassHigh::process), 0.3)

        val treble = Biquad().apply { setHighShelf(rate, 6000.0, -6.0) }
        assertEquals(-6.0, gainDb(18_000.0, process = treble::process), 0.7)
        val trebleLow = Biquad().apply { setHighShelf(rate, 6000.0, -6.0) }
        assertEquals(0.0, gainDb(300.0, process = trebleLow::process), 0.3)
    }

    @Test
    fun limiterNeverExceedsItsCeiling() {
        val ceiling = FULL_SCALE * 0.89
        val limiter = Limiter(ceiling).apply { configure(rate) }
        var peak = 0.0
        for (i in 0 until rate) {
            val loud = 4 * FULL_SCALE * sin(2 * PI * 1000.0 * i / rate) // +12 dB boost of a full-scale voice
            peak = maxOf(peak, abs(limiter.process(loud)))
        }
        assertTrue("peak $peak above ceiling $ceiling", peak <= ceiling + 1e-6)
    }

    @Test
    fun levelerLiftsQuietVoicesAndTamesLoudOnes() {
        assertEquals("quiet voice gets the 8 dB makeup", 8.0, levelerGainDb(inputDbfs = -40.0), 0.5)
        // Above the -30 dB threshold, 3:1 compression: (-30 - -10) * 2/3 + 8 = -5.3 dB.
        assertEquals("loud voice is pulled down", -5.33, levelerGainDb(inputDbfs = -10.0), 0.5)
        assertEquals("silence isn't pumped up", 0.0, levelerGainDb(inputDbfs = -70.0), 0.01)
    }

    /** Gain the leveler settles on for a steady 300 Hz tone at [inputDbfs]. */
    private fun levelerGainDb(inputDbfs: Double): Double {
        val leveler = Leveler()
        val amplitude = FULL_SCALE * dbToGain(inputDbfs) * sqrt(2.0) // RMS → peak
        val block = DoubleArray(480)
        var sample = 0
        var gainDb = 0.0
        repeat(300) { // 3 s of 10 ms blocks
            var inPower = 0.0
            for (i in block.indices) {
                block[i] = amplitude * sin(2 * PI * 300.0 * sample++ / rate)
                inPower += block[i] * block[i]
            }
            leveler.process(block, block.size)
            val outPower = block.sumOf { it * it }
            gainDb = 10 * log10(outPower / inPower)
        }
        return gainDb
    }
}
