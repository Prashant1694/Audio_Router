package com.audiorouter.ride

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * How hard an impact must be before [CrashDetector] watches what happens next.
 * Many phones' accelerometers clip at 8 g, so every level stays below that.
 */
enum class CrashSensitivity(
    /** Impact threshold in g while GPS shows riding. With no GPS: 1.5 g more, at most 7.8 g. */
    val impactG: Float,
) {
    LOW(7.5f),
    MEDIUM(6.0f),
    HIGH(4.5f),
}

/** What [CrashDetector.onAccel] reports: at most one event per sample, and rarely. */
sealed interface CrashEvent {
    /** A crash-like impact was seen; now watching what happens next (for logs/UI). */
    data class ImpactSuspected(val peakG: Float, val atNanos: Long) : CrashEvent

    /**
     * Impact + aftermath look like a crash: start the countdown. [peakG] is the strongest sample
     * of the impact (or of a stronger one during the watch), seen at [impactAtNanos].
     */
    data class CrashDetected(val peakG: Float, val impactAtNanos: Long, val reason: String) : CrashEvent

    /** The suspected impact turned out fine (movement resumed / riding continued). */
    data class Cleared(val reason: String) : CrashEvent
}

/**
 * Spots a motorcycle crash from the phone's accelerometer and GPS speed: a hard impact while
 * riding, then the phone (in the rider's pocket, or thrown onto the road) coming to rest.
 *
 * Pure logic, no Android: feed it samples, it returns events. Its only clock is the timestamps
 * passed in, which must all come from one clock (e.g. elapsed-realtime nanos, as both
 * `SensorEvent.timestamp` and `Location.elapsedRealtimeNanos` use). O(1) work and no allocation
 * per sample. Not thread-safe: call it from one thread.
 *
 * Rules, with g = |a| / 9.80665 (a phone at rest reads 1 g):
 * - **Riding context**: a GPS speed of at least 15 km/h, held across 2 s of fixes (a single
 *   glitchy fix doesn't count), at some point in the last 60 s.
 * - **GPS says not riding**: a fix came in the last 10 s but there's no riding context (walking,
 *   sitting, parked): impacts are ignored. A phone dropped at home is not a crash.
 * - **Impact**: one sample at or above [CrashSensitivity.impactG]. With no GPS at all (no riding
 *   context and no fix for 10 s), 1.5 g more, capped at 7.8 g so a sensor that clips at 8 g can
 *   still reach it. The strongest sample of the next 100 ms is reported as
 *   [CrashEvent.ImpactSuspected], and the watch starts.
 * - **During the watch**, impacts don't start a new watch: they only raise the peak and move
 *   "the last impact", which the timings below count from.
 *   - **Crash** once the phone has been still for 5 s: back-to-back 0.5 s windows whose |a| has
 *     a mean within 0.2 g of 1 g and a std dev below 0.12 g (a person lying still, a phone on
 *     the road). With fresh GPS (a fix in the last 10 s), the speed must also have dropped below
 *     5 km/h since the impact. Stillness must last 10 s instead when GPS isn't fresh, when there
 *     was no GPS at the impact, or when the bike had already been stopped for 3 s at the impact
 *     (a phone dropped at a stop is usually picked up within seconds).
 *   - **Cleared, riding continued**: GPS shows riding speed again, held for 2 s, 8 s or more
 *     after the last impact.
 *   - **Cleared, movement resumed**: the person walks: 6 steps in a row, 0.3–1.25 s apart and
 *     each interval within 40% of the one before, counted from 1.5 s after the last impact, with
 *     no sample above 3 g (tumbling) and, if GPS is fresh, below 10 km/h. A rider who gets up and
 *     walks is presumably OK.
 *   - **Cleared** as well when no stillness has begun 20 s after the last impact, and 60 s after
 *     it in any case.
 * - **Cooldown**: new impacts are ignored for 60 s after [CrashEvent.CrashDetected]. After
 *   [CrashEvent.Cleared] also, but only until GPS shows sustained riding again: a rider back on
 *   the road must stay protected (on bad roads, a cooldown after every pothole would leave the
 *   detector blind much of the time).
 *
 * Sample the accelerometer at 50 Hz or more: short impacts fall between slower samples.
 * Stillness needs at least 3 samples per 0.5 s window; a gap of 0.5 s or more without samples
 * breaks it.
 */
class CrashDetector(sensitivity: CrashSensitivity = CrashSensitivity.MEDIUM) {

    private enum class Phase { IDLE, CAPTURE, WATCH }

    private val impactG = sensitivity.impactG.toDouble()
    private val noGpsImpactG = min(impactG + NO_GPS_EXTRA_G, NO_GPS_MAX_G)

    private var lastAccelAt = NONE

    // GPS.
    private var lastFixAt = NONE
    private var lastFixKmh = 0f
    private var lastMovingFixAt = NONE // last fix at or above STOPPED_KMH
    private var ridingRunStart = NONE // first fix of the current run of riding-speed fixes
    private var lastRidingFixAt = NONE
    private var sustainedRidingAt = NONE // last fix of a riding run that had lasted RIDING_SUSTAIN

    private var phase = Phase.IDLE
    private var cooldownUntil = NONE
    private var cooldownEndsOnRiding = false

    // The impact being captured or watched.
    private var thresholdG = 0.0
    private var noGpsAtImpact = false
    private var stoppedAtImpact = false
    private var impactKmh = -1f // GPS speed at the impact, -1 if unknown
    private var impactStartAt = 0L
    private var captureEndsAt = 0L
    private var peakG = 0.0
    private var peakAt = 0L
    private var lastImpactAt = 0L
    private var stoppedSinceImpact = false

    // Stillness, from back-to-back windows.
    private var windowStart = 0L
    private var windowCount = 0
    private var windowSum = 0.0
    private var windowSumSq = 0.0
    private var stillSince = NONE

    // Steps of someone walking.
    private var smoothedG = 1.0
    private var stepHigh = false
    private var lastStepAt = NONE
    private var lastStepInterval = 0L
    private var steps = 0

    /**
     * An accelerometer sample INCLUDING gravity, in m/s² (Android TYPE_ACCELEROMETER), with its
     * timestamp in ns. ~50–100 Hz; irregular spacing is fine, a sample older than the previous
     * one is ignored. Returns an event when something happened.
     */
    fun onAccel(timestampNanos: Long, x: Float, y: Float, z: Float): CrashEvent? {
        val t = timestampNanos
        val previous = lastAccelAt
        if (previous != NONE && t < previous) return null
        val g = sqrt(x.toDouble() * x + y.toDouble() * y + z.toDouble() * z) / STANDARD_GRAVITY
        if (!g.isFinite()) return null
        lastAccelAt = t
        return when (phase) {
            Phase.IDLE -> idleSample(t, g)
            Phase.CAPTURE -> captureSample(t, g)
            Phase.WATCH -> watchSample(t, g, if (previous == NONE) 0L else t - previous)
        }
    }

    /** GPS speed in m/s (null = no fix / unknown), ~1 Hz, on the same clock as [onAccel]. */
    fun onSpeed(timestampNanos: Long, metersPerSecond: Float?) {
        if (metersPerSecond == null || !metersPerSecond.isFinite() || metersPerSecond < 0f) return
        val t = timestampNanos
        val kmh = metersPerSecond * MPS_TO_KMH
        lastFixAt = t
        lastFixKmh = kmh
        if (kmh >= STOPPED_KMH) lastMovingFixAt = t
        if (kmh >= RIDING_KMH) {
            if (ridingRunStart == NONE || t - lastRidingFixAt > RIDING_FIX_GAP) ridingRunStart = t
            lastRidingFixAt = t
            if (t - ridingRunStart >= RIDING_SUSTAIN) {
                sustainedRidingAt = t
                if (cooldownEndsOnRiding) {
                    cooldownUntil = NONE
                    cooldownEndsOnRiding = false
                }
            }
        } else {
            ridingRunStart = NONE
            if (kmh < STOPPED_KMH && phase != Phase.IDLE && t >= impactStartAt) stoppedSinceImpact = true
        }
    }

    /** Forgets everything (a watch in progress, the cooldown, the speed history): as if new. */
    fun reset() {
        lastAccelAt = NONE
        lastFixAt = NONE
        lastFixKmh = 0f
        lastMovingFixAt = NONE
        ridingRunStart = NONE
        lastRidingFixAt = NONE
        sustainedRidingAt = NONE
        phase = Phase.IDLE
        cooldownUntil = NONE
        cooldownEndsOnRiding = false
    }

    private fun idleSample(t: Long, g: Double): CrashEvent? {
        if (g < impactG) return null // the fast path: nearly every sample ends here
        if (cooldownUntil != NONE && t < cooldownUntil) return null
        val riding = sustainedRidingAt != NONE && t - sustainedRidingAt <= RIDING_CONTEXT
        val gpsFresh = gpsFresh(t)
        if (!riding && gpsFresh) return null // GPS says we aren't riding
        val threshold = if (riding) impactG else noGpsImpactG
        if (g < threshold) return null

        phase = Phase.CAPTURE
        thresholdG = threshold
        noGpsAtImpact = !riding
        stoppedAtImpact = stoppedNow(t)
        impactKmh = if (gpsFresh) lastFixKmh else -1f
        impactStartAt = t
        captureEndsAt = t + CAPTURE
        peakG = g
        peakAt = t
        lastImpactAt = t
        stoppedSinceImpact = false
        return null
    }

    private fun captureSample(t: Long, g: Double): CrashEvent? {
        if (t < captureEndsAt) {
            trackImpact(t, g)
            return null
        }
        val suspected = CrashEvent.ImpactSuspected(peakG.toFloat(), peakAt)
        phase = Phase.WATCH
        windowStart = t
        windowCount = 0
        windowSum = 0.0
        windowSumSq = 0.0
        stillSince = NONE
        smoothedG = 1.0
        stepHigh = false
        lastStepAt = NONE
        lastStepInterval = 0L
        steps = 0
        // Every rule needs seconds, so this first sample of the watch is only recorded.
        trackImpact(t, g)
        addToWindow(g)
        return suspected
    }

    private fun watchSample(t: Long, g: Double, dtNanos: Long): CrashEvent? {
        trackImpact(t, g)
        if (sustainedRidingAt != NONE && sustainedRidingAt == lastFixAt &&
            sustainedRidingAt - lastImpactAt >= RIDE_ON_GRACE
        ) {
            return clear(t, "riding continued (${lastFixKmh.roundToInt()} km/h)")
        }
        trackSteps(t, g, dtNanos)
        if (steps >= WALK_STEPS && (!gpsFresh(t) || lastFixKmh < WALK_MAX_KMH)) {
            return clear(t, "movement resumed (walking)")
        }
        if (t - windowStart >= STILL_WINDOW) {
            val event = closeWindow(t)
            if (event != null) return event
        }
        addToWindow(g)
        return null
    }

    private fun trackImpact(t: Long, g: Double) {
        if (g > peakG) {
            peakG = g
            peakAt = t
        }
        if (g >= thresholdG) {
            lastImpactAt = t
            if (stoppedNow(t)) stoppedAtImpact = true
        }
    }

    private fun addToWindow(g: Double) {
        windowCount++
        windowSum += g
        windowSumSq += g * g
    }

    /** Ends the stillness window that sample [t] falls after, and decides what it means. */
    private fun closeWindow(t: Long): CrashEvent? {
        val end = windowStart + STILL_WINDOW
        val still = windowCount >= MIN_WINDOW_SAMPLES && run {
            val mean = windowSum / windowCount
            val variance = windowSumSq / windowCount - mean * mean
            abs(mean - 1.0) <= STILL_MEAN_TOLERANCE_G && variance <= STILL_STD_G * STILL_STD_G
        }
        if (!still) {
            stillSince = NONE
        } else if (stillSince == NONE) {
            stillSince = windowStart
        }
        if (t - end >= STILL_WINDOW) {
            // A whole window without samples: we don't know what happened in it.
            stillSince = NONE
            windowStart = t
        } else {
            windowStart = end
        }
        windowCount = 0
        windowSum = 0.0
        windowSumSq = 0.0

        val gpsFresh = gpsFresh(t)
        if (stillSince != NONE) {
            val needed = if (noGpsAtImpact || stoppedAtImpact || !gpsFresh) STILL_LONG else STILL_SHORT
            if (end - stillSince >= needed && (!gpsFresh || stoppedSinceImpact)) {
                return crash(t, end - stillSince, gpsFresh)
            }
        } else if (end - lastImpactAt >= STILL_DEADLINE) {
            return clear(
                t,
                if (gpsFresh && !stoppedSinceImpact) "speed never dropped below 5 km/h" else "no stillness within 20 s",
            )
        }
        if (end - lastImpactAt >= MAX_WATCH) return clear(t, "watch timed out after 60 s")
        return null
    }

    /**
     * Counts the steps of someone walking: rises of the smoothed |a| through 1.1 g (after
     * dipping below 0.95 g), at a steady pace.
     */
    private fun trackSteps(t: Long, g: Double, dtNanos: Long) {
        val dt = min(dtNanos, MAX_STEP_DT) / 1e9
        smoothedG += (g - smoothedG) * (dt / (STEP_SMOOTHING_S + dt))
        if (g > WALK_MAX_G) { // tumbling or another blow, not walking
            steps = 0
            lastStepAt = NONE
            return
        }
        if (stepHigh) {
            if (smoothedG < 1.0 - STEP_LOW_G) stepHigh = false
            return
        }
        if (smoothedG <= 1.0 + STEP_HIGH_G) return
        stepHigh = true
        if (t - lastImpactAt < WALK_SETTLE) {
            steps = 0
            lastStepAt = NONE
            return
        }
        val interval = if (lastStepAt == NONE) 0L else t - lastStepAt
        lastStepAt = t
        steps = when {
            interval < STEP_MIN || interval > STEP_MAX -> 1
            steps >= 2 && abs(interval - lastStepInterval) > STEP_REGULARITY * max(interval, lastStepInterval) -> 2
            else -> steps + 1
        }
        lastStepInterval = interval
    }

    private fun crash(t: Long, stillFor: Long, gpsFresh: Boolean): CrashEvent {
        val reason = buildString {
            append("impact ").append((peakG * 10).roundToInt() / 10.0).append(" g")
            when {
                impactKmh >= 0f -> append(" at ").append(impactKmh.roundToInt()).append(" km/h")
                noGpsAtImpact -> append(" (no GPS)")
            }
            append(", then still for ").append(stillFor / SECOND).append(" s")
            if (gpsFresh) {
                append(", GPS ").append(lastFixKmh.roundToInt()).append(" km/h")
            } else if (!noGpsAtImpact) {
                append(", GPS lost")
            }
        }
        phase = Phase.IDLE
        cooldownUntil = t + COOLDOWN
        cooldownEndsOnRiding = false
        return CrashEvent.CrashDetected(peakG.toFloat(), peakAt, reason)
    }

    private fun clear(t: Long, reason: String): CrashEvent {
        phase = Phase.IDLE
        cooldownUntil = t + COOLDOWN
        cooldownEndsOnRiding = true
        return CrashEvent.Cleared(reason)
    }

    private fun gpsFresh(t: Long) = lastFixAt != NONE && t - lastFixAt <= GPS_FRESH

    /** Fresh GPS shows the bike standing (below 5 km/h) for a while already. */
    private fun stoppedNow(t: Long) = gpsFresh(t) && lastFixKmh < STOPPED_KMH &&
        (lastMovingFixAt == NONE || t - lastMovingFixAt >= STOPPED_FOR)

    private companion object {
        const val NONE = Long.MIN_VALUE
        const val MS = 1_000_000L
        const val SECOND = 1_000_000_000L
        const val STANDARD_GRAVITY = 9.80665
        const val MPS_TO_KMH = 3.6f

        // Impact.
        const val NO_GPS_EXTRA_G = 1.5
        const val NO_GPS_MAX_G = 7.8 // below the 8 g where many accelerometers clip
        const val CAPTURE = 100 * MS

        // GPS.
        const val RIDING_KMH = 15f
        const val STOPPED_KMH = 5f
        const val RIDING_SUSTAIN = 2 * SECOND
        const val RIDING_FIX_GAP = 3 * SECOND // a longer gap between riding fixes starts a new run
        const val RIDING_CONTEXT = 60 * SECOND
        const val GPS_FRESH = 10 * SECOND
        const val STOPPED_FOR = 3 * SECOND
        const val RIDE_ON_GRACE = 8 * SECOND // GPS lags, and a slide takes a few seconds

        // Stillness.
        const val STILL_WINDOW = 500 * MS
        const val MIN_WINDOW_SAMPLES = 3
        const val STILL_STD_G = 0.12
        const val STILL_MEAN_TOLERANCE_G = 0.2
        const val STILL_SHORT = 5 * SECOND
        const val STILL_LONG = 10 * SECOND
        const val STILL_DEADLINE = 20 * SECOND
        const val MAX_WATCH = 60 * SECOND

        // Walking.
        const val STEP_SMOOTHING_S = 0.06 // low-pass time constant, ~2.7 Hz
        const val MAX_STEP_DT = 100 * MS
        const val STEP_HIGH_G = 0.10
        const val STEP_LOW_G = 0.05
        const val STEP_MIN = 300 * MS
        const val STEP_MAX = 1250 * MS
        const val STEP_REGULARITY = 0.4
        const val WALK_STEPS = 6
        const val WALK_SETTLE = 1500 * MS
        const val WALK_MAX_G = 3.0
        const val WALK_MAX_KMH = 10f

        const val COOLDOWN = 60 * SECOND
    }
}
