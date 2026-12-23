package com.audiorouter.ride

import com.audiorouter.ride.CrashEvent.Cleared
import com.audiorouter.ride.CrashEvent.CrashDetected
import com.audiorouter.ride.CrashEvent.ImpactSuspected
import com.audiorouter.ride.CrashSensitivity.HIGH
import com.audiorouter.ride.CrashSensitivity.LOW
import com.audiorouter.ride.CrashSensitivity.MEDIUM
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private const val G = 9.80665
private const val SECOND = 1_000_000_000L

class CrashDetectorTest {

    @Test
    fun tenMinutesOfNormalRidingRaiseNothing() {
        for (sensitivity in CrashSensitivity.entries) for (seed in 1L..3L) {
            val sim = Sim(sensitivity, seed)
            sim.speed(55.0)
            var ridden = 0.0
            var stopped = false
            while (ridden < 600) {
                val seconds = sim.between(10.0, 40.0)
                sim.speedTo(sim.between(40.0, 70.0), seconds)
                sim.ride(seconds, vibration = sim.between(0.2, 0.4))
                sim.bump(peakG = sim.between(2.5, 3.5))
                ridden += seconds
                if (!stopped && ridden > 300) { // and once, a red light with the engine idling
                    stopped = true
                    sim.speedTo(0.0, 6.0)
                    sim.ride(6.0)
                    sim.ride(40.0, vibration = 0.04)
                    sim.speedTo(50.0, 6.0)
                    sim.ride(6.0)
                }
            }
            assertEquals("$sensitivity, seed $seed", emptyList<String>(), sim.names)
        }
    }

    @Test
    fun crashAtSixtyIsDetected() {
        for ((sensitivity, peak) in listOf(MEDIUM to 7.0, HIGH to 7.0, LOW to 7.8)) for (hz in listOf(50.0, 100.0)) {
            val label = "$sensitivity, $peak g, $hz Hz"
            val sim = Sim(sensitivity, hz = hz)
            sim.speed(60.0)
            sim.ride(30.0)
            val impactAt = sim.now
            sim.crash(peak) // speed falls to 0 within 4 s, 2 s of tumbling
            sim.still(20.0)

            assertEquals(label, listOf("ImpactSuspected", "CrashDetected"), sim.names)
            assertEquals(label, peak, (sim.events[0] as ImpactSuspected).peakG.toDouble(), 1e-3)
            val crash = sim.crashes.single()
            assertEquals(label, peak, crash.peakG.toDouble(), 1e-3)
            val delay = sim.secondsSince(impactAt, crash)
            assertTrue("$label: detected $delay s after the impact", delay in 6.0..9.0)
        }
    }

    @Test
    fun lowSensitivityWaitsForAHarderImpact() {
        val sim = Sim(LOW)
        sim.speed(60.0)
        sim.ride(30.0)
        sim.crash(7.0)
        sim.still(20.0)
        assertEquals(emptyList<String>(), sim.names)
    }

    @Test
    fun hardBrakingOverAPotholeAtSpeedIsNoCrash() {
        for (sensitivity in listOf(MEDIUM, HIGH)) {
            val sim = Sim(sensitivity)
            sim.speed(70.0)
            sim.ride(30.0)
            sim.speedTo(35.0, 3.0)
            sim.ride(1.5, brakeG = 0.8)
            sim.bump(peakG = 4.0)
            sim.ride(1.5, brakeG = 0.8)
            sim.speedTo(50.0, 10.0)
            sim.ride(60.0)
            assertTrue("$sensitivity: ${sim.names}", sim.crashes.isEmpty())
            if (sensitivity == MEDIUM) assertEquals(emptyList<String>(), sim.names)
        }
    }

    @Test
    fun aPhoneDroppedAtHomeIsIgnored() {
        for (sensitivity in CrashSensitivity.entries) {
            val sim = Sim(sensitivity)
            sim.speed(0.0)
            sim.ride(180.0, vibration = 0.15) // carried around the house
            sim.impact(8.0, ms = 40.0)
            sim.tumble(0.3, maxG = 3.0) // bounces
            sim.still(60.0)
            assertEquals(sensitivity.name, emptyList<String>(), sim.names)
        }
    }

    @Test
    fun aRiderWhoGetsUpAndWalksIsCleared() {
        for (sensitivity in listOf(MEDIUM, HIGH)) {
            val sim = Sim(sensitivity)
            sim.speed(60.0)
            sim.ride(30.0)
            val impactAt = sim.now
            sim.speedTo(0.0, 4.0)
            sim.impact(7.0)
            sim.tumble(1.5)
            sim.still(1.5)
            sim.speed(4.5)
            sim.walk(30.0) // gets up 3 s after the impact

            assertEquals(sensitivity.name, listOf("ImpactSuspected", "Cleared"), sim.names)
            val cleared = sim.cleared.single()
            assertTrue(cleared.reason, "walking" in cleared.reason)
            val delay = sim.secondsSince(impactAt, cleared)
            assertTrue("cleared $delay s after the impact: by the steps, not the deadline", delay < 10)
        }
    }

    @Test
    fun withoutGpsItTakesAHarderImpactAndLongerStillness() {
        for (callsOnSpeed in listOf(false, true)) { // no GPS at all / GPS on but never a fix
            val sim = Sim(MEDIUM)
            sim.gps = callsOnSpeed
            sim.speed(null)
            sim.ride(60.0)
            val impactAt = sim.now
            sim.impact(8.0)
            sim.still(12.0)
            assertEquals("onSpeed: $callsOnSpeed", listOf("ImpactSuspected", "CrashDetected"), sim.names)
            val delay = sim.secondsSince(impactAt, sim.crashes.single())
            assertTrue("detected $delay s after the impact", delay >= 10)
        }

        val softer = Sim(MEDIUM)
        softer.gps = false
        softer.ride(60.0)
        softer.impact(6.5) // a crash with GPS, but below MEDIUM's 7.5 g without it
        softer.still(30.0)
        assertEquals(emptyList<String>(), softer.names)
    }

    @Test
    fun aSecondCrashWithinTheCooldownIsIgnoredUntilReset() {
        val sim = Sim(MEDIUM)
        sim.speed(60.0)
        sim.ride(30.0)
        sim.crash()
        sim.still(13.0)
        assertEquals(listOf("ImpactSuspected", "CrashDetected"), sim.names)

        sim.speedTo(50.0, 3.0)
        sim.ride(15.0) // back on the bike: the second crash comes 30 s after the first
        sim.crash()
        sim.still(15.0)
        assertEquals(listOf("ImpactSuspected", "CrashDetected"), sim.names)

        sim.detector.reset() // still inside the first crash's 60 s cooldown
        sim.speed(50.0)
        sim.ride(5.0)
        sim.crash()
        sim.still(15.0)
        assertEquals(listOf("ImpactSuspected", "CrashDetected", "ImpactSuspected", "CrashDetected"), sim.names)
    }

    @Test
    fun anImpactClippedAtEightGCountsAtLow() {
        val sim = Sim(LOW)
        sim.speed(60.0)
        sim.ride(30.0)
        sim.speedTo(0.0, 4.0)
        sim.clip(8.0, samples = 5)
        sim.tumble(1.5, maxG = 4.0)
        sim.still(15.0)
        assertEquals(listOf("ImpactSuspected", "CrashDetected"), sim.names)
        assertEquals(8.0, sim.crashes.single().peakG.toDouble(), 1e-3)

        // Without GPS, LOW's 7.5 + 1.5 g would be out of reach of such a sensor: capped below 8 g.
        val noGps = Sim(LOW)
        noGps.gps = false
        noGps.ride(60.0)
        noGps.clip(8.0, samples = 5)
        noGps.tumble(1.5, maxG = 4.0)
        noGps.still(15.0)
        assertEquals(listOf("ImpactSuspected", "CrashDetected"), noGps.names)
    }

    @Test
    fun aClearedPotholeLeavesTheDetectorArmed() {
        val sim = Sim(HIGH)
        sim.speed(50.0)
        sim.ride(30.0)
        sim.bump(peakG = 5.0) // crash-sized at HIGH, but riding goes on
        sim.ride(20.0)
        assertEquals(listOf("ImpactSuspected", "Cleared"), sim.names)
        assertTrue(sim.cleared.single().reason, "riding" in sim.cleared.single().reason)

        sim.crash() // 20 s later: no cooldown, because riding resumed
        sim.still(15.0)
        assertEquals(listOf("ImpactSuspected", "Cleared", "ImpactSuspected", "CrashDetected"), sim.names)
    }

    @Test
    fun aPhoneDroppedAtAStopMustLieStillForTenSeconds() {
        fun dropAtStop(lyingSeconds: Double) = Sim(MEDIUM).apply {
            speed(50.0)
            ride(30.0)
            speedTo(0.0, 5.0)
            ride(5.0)
            ride(10.0, vibration = 0.04) // waiting, engine idling
            impact(8.0, ms = 40.0) // the phone slips onto the road
            still(lyingSeconds)
            tumble(1.0, minG = 0.5, maxG = 2.0) // picked up
            walk(20.0)
        }
        assertEquals(listOf("ImpactSuspected", "Cleared"), dropAtStop(7.0).names)
        assertEquals(listOf("ImpactSuspected", "CrashDetected"), dropAtStop(12.0).names)
    }

    @Test
    fun gpsLostAtTheCrashFallsBackToTenSecondsOfStillness() {
        val sim = Sim(MEDIUM)
        sim.speed(60.0)
        sim.ride(30.0)
        sim.speed(null) // no fix from the crash on: the phone is under the rider
        val impactAt = sim.now
        sim.impact(7.0)
        sim.tumble(2.0)
        sim.still(20.0)
        val crash = sim.crashes.single()
        val delay = sim.secondsSince(impactAt, crash)
        assertTrue("detected $delay s after the impact", delay in 11.0..14.0)
        assertTrue(crash.reason, "GPS lost" in crash.reason)
    }

    @Test
    fun resetDropsAWatchInProgress() {
        val sim = Sim(MEDIUM)
        sim.speed(60.0)
        sim.ride(30.0)
        sim.crash()
        sim.detector.reset()
        sim.still(30.0)
        assertEquals(listOf("ImpactSuspected"), sim.names)
    }

    /**
     * A phone in a rider's pocket: accelerometer samples at [hz] with jittered timestamps (±25 %),
     * and a GPS fix every second. Signals are in g, along the phone's axes.
     */
    private class Sim(sensitivity: CrashSensitivity, seed: Long = 7, private val hz: Double = 50.0) {
        val detector = CrashDetector(sensitivity)
        private val rnd = Random(seed)
        private val log = mutableListOf<Pair<Long, CrashEvent>>()

        var now = 5_000 * SECOND // any clock will do
            private set
        private var nextFixAt = now

        /** False: no GPS at all, onSpeed is never called. */
        var gps = true

        private var fromKmh: Double? = 0.0
        private var toKmh: Double? = 0.0
        private var rampStart = now
        private var rampEnd = now

        /** Gravity's direction in the phone's frame. */
        private var down = unit(0.26, -0.93, 0.26)

        val events: List<CrashEvent> get() = log.map { it.second }
        val names: List<String> get() = events.map { it.javaClass.simpleName }
        val crashes: List<CrashDetected> get() = events.filterIsInstance<CrashDetected>()
        val cleared: List<Cleared> get() = events.filterIsInstance<Cleared>()

        fun secondsSince(start: Long, event: CrashEvent) = (log.first { it.second === event }.first - start) / 1e9

        fun between(lo: Double, hi: Double) = lo + (hi - lo) * rnd.nextDouble()

        /** A steady GPS speed from now on; null = no fix. */
        fun speed(kmh: Double?) {
            fromKmh = kmh
            toKmh = kmh
            rampStart = now
            rampEnd = now
        }

        /** The GPS speed changing steadily to [kmh] over [seconds]. */
        fun speedTo(kmh: Double, seconds: Double) {
            fromKmh = kmhAt(now) ?: kmh
            toKmh = kmh
            rampStart = now
            rampEnd = now + nanos(seconds)
        }

        /** Riding (or any movement): gravity, [vibration] g of noise per axis, and braking. */
        fun ride(seconds: Double, vibration: Double = 0.3, brakeG: Double = 0.0) {
            val forward = if (brakeG == 0.0) doubleArrayOf(0.0, 0.0, 0.0) else perpendicular(down)
            during(seconds) {
                sample(
                    down[0] + forward[0] * brakeG + gauss(vibration),
                    down[1] + forward[1] * brakeG + gauss(vibration),
                    down[2] + forward[2] * brakeG + gauss(vibration),
                )
            }
        }

        /** A pothole or speed bump: a short jolt along gravity peaking at about [peakG]. */
        fun bump(peakG: Double, ms: Double = 60.0) {
            val n = samplesIn(ms)
            for (k in 0 until n) {
                val g = 1 + (peakG - 1) * sin(PI * (k + 0.5) / n)
                sample(down[0] * g + gauss(0.05), down[1] * g + gauss(0.05), down[2] * g + gauss(0.05))
            }
        }

        /** A crash impact in a random direction; its strongest sample is exactly [peakG]. */
        fun impact(peakG: Double, ms: Double = 60.0) {
            val dir = randomDirection()
            val n = samplesIn(ms)
            for (k in 0 until n) {
                val g = if (k == n / 2) peakG else peakG * between(0.6, 0.9)
                sample(dir[0] * g, dir[1] * g, dir[2] * g)
            }
        }

        /** A crash at riding speed: the GPS speed falls to 0 within 4 s, 2 s of tumbling. */
        fun crash(peakG: Double = 7.0) {
            speedTo(0.0, 4.0)
            impact(peakG)
            tumble(2.0)
        }

        /** The sensor clipping at exactly [g] for [samples] samples. */
        fun clip(g: Double, samples: Int) = repeat(samples) { sample(g, 0.0, 0.0) }

        /** Tumbling and sliding: a random direction and strength at each sample. */
        fun tumble(seconds: Double, minG: Double = 1.0, maxG: Double = 5.0) = during(seconds) {
            val dir = randomDirection()
            val g = between(minG, maxG)
            sample(dir[0] * g, dir[1] * g, dir[2] * g)
        }

        /** Lying still (or a phone on the road), in a new pose: only sensor noise. */
        fun still(seconds: Double) {
            down = randomDirection()
            during(seconds) { sample(down[0] + gauss(0.01), down[1] + gauss(0.01), down[2] + gauss(0.01)) }
        }

        /** Walking, phone in a trouser pocket: |a| swings ±[amplitude] g at [stepHz]. */
        fun walk(seconds: Double, stepHz: Double = 1.8, amplitude: Double = 0.3) {
            down = unit(0.1, -0.98, 0.15)
            val start = now
            during(seconds) {
                val g = 1 + amplitude * sin(2 * PI * stepHz * (now - start) / 1e9)
                sample(down[0] * g + gauss(0.03), down[1] * g + gauss(0.03), down[2] * g + gauss(0.03))
            }
        }

        /** One accelerometer sample, after the GPS fixes that are due. */
        private fun sample(x: Double, y: Double, z: Double) {
            while (nextFixAt <= now) {
                if (gps) {
                    val kmh = kmhAt(nextFixAt)?.let { max(0.0, it + rnd.nextGaussian() * 0.7) }
                    detector.onSpeed(nextFixAt, kmh?.let { (it / 3.6).toFloat() })
                }
                nextFixAt += SECOND
            }
            detector.onAccel(now, (x * G).toFloat(), (y * G).toFloat(), (z * G).toFloat())?.let { log += now to it }
            now += (SECOND / hz * between(0.75, 1.25)).toLong()
        }

        private fun kmhAt(time: Long): Double? {
            val to = toKmh ?: return null
            val from = fromKmh ?: return to
            if (time >= rampEnd || rampEnd == rampStart) return to
            val f = ((time - rampStart).toDouble() / (rampEnd - rampStart)).coerceIn(0.0, 1.0)
            return from + (to - from) * f
        }

        private inline fun during(seconds: Double, body: () -> Unit) {
            val end = now + nanos(seconds)
            while (now < end) body()
        }

        private fun samplesIn(ms: Double) = max(1, (ms * hz / 1000).roundToInt())
        private fun gauss(std: Double) = rnd.nextGaussian() * std
        private fun randomDirection() = unit(rnd.nextGaussian(), rnd.nextGaussian(), rnd.nextGaussian())
    }
}

private fun nanos(seconds: Double) = (seconds * SECOND).toLong()

private fun unit(x: Double, y: Double, z: Double): DoubleArray {
    val n = sqrt(x * x + y * y + z * z)
    return doubleArrayOf(x / n, y / n, z / n)
}

/** A unit vector at right angles to [v]: the bike's forward axis, for braking. */
private fun perpendicular(v: DoubleArray) = unit(0.0, v[2], -v[1])
