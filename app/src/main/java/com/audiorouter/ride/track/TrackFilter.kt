package com.audiorouter.ride.track

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Turns raw GPS fixes into a clean line: leaves out rough and impossible ones, evens out the
 * jitter (each fix is weighed against where the speed and heading say you should be), and
 * holds still while you stand, instead of drawing a star around the traffic light.
 *
 * Pure code without Android, so it's tested on the computer. Not thread-safe.
 */
class TrackFilter {
    private var last: TrackPoint? = null
    /** How unsure [last] is, in square metres. */
    private var variance = 0.0
    private var standingSince: Long? = null
    private var keptAt = 0L
    /** Fixes in a row that were too far off to believe. */
    private var jumps = 0

    /** The point to keep for [raw], or null to leave it out. */
    fun add(raw: TrackPoint): TrackPoint? {
        val acc = if (raw.acc.isNaN()) UNKNOWN_ACC_M else raw.acc
        if (acc > MAX_ACC_M || raw.lat !in -90.0..90.0 || raw.lng !in -180.0..180.0) return null
        val before = last ?: return keep(raw, acc.toDouble().let { it * it })
        val dt = (raw.t - before.t) / 1000.0
        if (dt < MIN_STEP_S) return null
        val moved = Ground.distanceM(before, raw)
        val slack = acc + (if (before.acc.isNaN()) UNKNOWN_ACC_M else before.acc)
        if (max(0.0, moved - slack) / dt > MAX_MPS && ++jumps <= MAX_JUMPS) return null
        // After a tunnel (or a pause) the old position says nothing about the new one. And if it
        // stays that far off, it was the old one that was wrong.
        val lost = dt > GAP_S || jumps > MAX_JUMPS
        jumps = 0
        if (lost) return keep(raw, acc.toDouble().let { it * it })

        val speed = if (raw.speed.isNaN()) (moved / dt).toFloat() else raw.speed
        // The GPS measures speed well: if it says you stand, the position may wander a good deal.
        val wander = if (raw.speed.isNaN()) max(STANDING_M, acc.toDouble()) else max(2.5 * STANDING_M, 3.0 * acc)
        if (speed < STANDING_MPS && moved < wander) return stand(before, raw)
        standingSince = null

        // Where it should be by now, going on at this speed and heading…
        var lat = before.lat
        var lng = before.lng
        var unsure = variance
        val shrink = cos(Math.toRadians(before.lat)).coerceAtLeast(0.01)
        if (!raw.speed.isNaN() && !raw.bearing.isNaN() && raw.speed >= HEADING_MPS) {
            val heading = Math.toRadians(raw.bearing.toDouble())
            val v = (raw.speed + (if (before.speed.isNaN()) raw.speed else before.speed)) / 2.0
            lat += v * dt * cos(heading) / METRES_PER_DEG
            lng += v * dt * sin(heading) / (METRES_PER_DEG * shrink)
            unsure += DRIFT_M2 * dt
        } else {
            unsure += (speed * dt + 1).let { it * it }
        }
        // Further off than both should be: then it was the speed or heading that was wrong (some
        // phones say "north" when they don't know), and going on with it would leave the road.
        val exact = acc.toDouble() * acc
        val off = Ground.distanceM(before.copy(lat = lat, lng = lng), raw)
        unsure = max(unsure, off * off - exact)
        // …and as much of the way to the fix as it is the more certain of the two.
        val weight = unsure / (unsure + exact)
        return keep(
            raw.copy(lat = lat + (raw.lat - lat) * weight, lng = lng + (raw.lng - lng) * weight),
            (1 - weight) * unsure,
        )
    }

    /** Carries on after a point that's already on the line. */
    fun resumeAt(point: TrackPoint) {
        keep(point, UNKNOWN_ACC_M.toDouble().let { it * it })
    }

    /** Standing still: one point every few seconds, all in the same place. */
    private fun stand(before: TrackPoint, raw: TrackPoint): TrackPoint? {
        val first = standingSince == null
        if (first) standingSince = raw.t
        if (!first && raw.t - keptAt < STAND_EVERY_MS) return null
        return keep(raw.copy(lat = before.lat, lng = before.lng, speed = 0f, bearing = before.bearing), variance)
    }

    private fun keep(point: TrackPoint, variance: Double): TrackPoint {
        this.variance = variance
        last = point
        keptAt = point.t
        return point
    }

    private companion object {
        const val METRES_PER_DEG = 111_195.0
        const val UNKNOWN_ACC_M = 20f
        const val MAX_ACC_M = 50f
        const val MIN_STEP_S = 0.4
        const val GAP_S = 12.0
        /** 360 km/h: faster than that is a mistake, unless it stays there. */
        const val MAX_MPS = 100.0
        const val MAX_JUMPS = 4
        const val STANDING_MPS = 0.6f
        const val STANDING_M = 8.0
        const val STAND_EVERY_MS = 5_000L
        const val HEADING_MPS = 1.5f
        /** How fast going on by speed and heading alone gets unsure, in m² a second. */
        const val DRIFT_M2 = 2.5
    }
}

/**
 * Heights for a ride. GPS heights are right on average but wander by many metres; the air
 * pressure sensor (if the phone has one) shows every hill but not how high it all is. So: the
 * pressure's ups and downs, held in place by the GPS. Without the sensor: the GPS, evened out.
 */
class HeightFilter {
    private var offset = Double.NaN
    private var pressureM = Double.NaN
    private var pressureAt = 0L
    private var smooth = Double.NaN
    private var lastT = 0L

    /** Air pressure in hPa at [t] (the clock of the fixes). */
    fun onPressure(hPa: Float, t: Long) {
        if (hPa !in 300f..1100f) return
        val metres = 44_330.77 * (1 - Math.pow(hPa / 1013.25, 0.190263))
        // Wind gusts press on the sensor: even them out over a few seconds.
        val dt = (t - pressureAt).coerceIn(0, 60_000) / 1000.0
        pressureM = if (pressureM.isNaN() || dt >= 60) metres else pressureM + (metres - pressureM) * (dt / (dt + PRESSURE_S))
        pressureAt = t
    }

    /** The height to store with a fix whose GPS height is [gps] (NaN if it has none). */
    fun at(gps: Float, t: Long): Float {
        val dt = (t - lastT).coerceIn(0, 60_000) / 1000.0
        val first = lastT == 0L
        lastT = t
        if (!pressureM.isNaN() && t - pressureAt < 10_000) {
            if (!gps.isNaN()) {
                val now = gps - pressureM
                offset = if (offset.isNaN()) now else offset + (now - offset) * (dt / (dt + OFFSET_S))
            }
            if (!offset.isNaN()) return (pressureM + offset).toFloat().also { smooth = it.toDouble() }
        }
        if (gps.isNaN()) return if (smooth.isNaN() || first) Float.NaN else smooth.toFloat()
        smooth = if (smooth.isNaN() || abs(gps - smooth) > 200) gps.toDouble() else smooth + (gps - smooth) * (dt / (dt + GPS_S))
        return smooth.toFloat()
    }

    private companion object {
        const val PRESSURE_S = 4.0
        const val OFFSET_S = 180.0
        const val GPS_S = 8.0
    }
}
