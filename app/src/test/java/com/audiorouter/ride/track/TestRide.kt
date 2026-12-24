package com.audiorouter.ride.track

import java.util.Random
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * A made-up ride with known numbers: [legs] one after the other from a public square, one fix a
 * second. [noiseM]: how far the GPS is off (it wanders slowly, like the real thing).
 */
class TestRide(
    private val noiseM: Double = 0.0,
    startLat: Double = 48.8738,
    startLng: Double = 2.2950,
    val startedAt: Long = 1_782_021_600_000L, // 21 June 2026, 8 o'clock in Paris
) {
    private val random = Random(7)
    private var lat = startLat
    private var lng = startLng
    private var heading = 90.0
    private var speed = 0.0
    private var height = 60.0
    private var t = startedAt
    private var offNorth = 0.0
    private var offEast = 0.0

    /** Metres really ridden. */
    var distanceM = 0.0
        private set
    val fixes = ArrayList<TrackPoint>()

    init {
        fix()
    }

    /** Rides [seconds], changing to [toMps] at [accel] m/s², turning by [turnDeg] and climbing [climbM] over the leg. */
    fun leg(seconds: Int, toMps: Double, turnDeg: Double = 0.0, climbM: Double = 0.0, accel: Double = 1.5): TestRide {
        repeat(seconds) {
            val before = speed
            speed = if (toMps > speed) min(toMps, speed + accel) else maxOf(toMps, speed - accel)
            heading = (heading + turnDeg / seconds + 360) % 360
            height += climbM / seconds
            val d = (before + speed) / 2
            distanceM += d
            lat += d * cos(Math.toRadians(heading)) / 111_195
            lng += d * sin(Math.toRadians(heading)) / (111_195 * cos(Math.toRadians(lat)))
            t += 1000
            fix()
        }
        return this
    }

    private fun fix() {
        offNorth = offNorth * 0.9 + random.nextGaussian() * noiseM * 0.4
        offEast = offEast * 0.9 + random.nextGaussian() * noiseM * 0.4
        fixes += TrackPoint(
            t = t,
            lat = lat + offNorth / 111_195,
            lng = lng + offEast / (111_195 * cos(Math.toRadians(lat))),
            alt = height.toFloat(),
            speed = (speed + random.nextGaussian() * if (noiseM > 0) 0.15 else 0.0).coerceAtLeast(0.0).toFloat(),
            bearing = if (speed > 1) ((heading + 360) % 360).toFloat() else Float.NaN,
            acc = maxOf(3.0, noiseM).toFloat(),
        )
    }

    /** What the recorder keeps of it. */
    fun recorded(): List<TrackPoint> = TrackFilter().let { filter -> fixes.mapNotNull { filter.add(it) } }

    companion object {
        /** About 12 km: town with two red lights, a fast road with a curve and a hill, a break, and back into town. */
        fun town(noiseM: Double = 4.0) = TestRide(noiseM)
            .leg(60, 12.0).leg(8, 0.0, accel = 2.0).leg(35, 0.0)
            .leg(90, 14.0, turnDeg = 90.0).leg(9, 0.0, accel = 2.0).leg(45, 0.0)
            .leg(240, 25.0, climbM = 55.0).leg(20, 25.0, turnDeg = -80.0).leg(60, 25.0, climbM = -30.0)
            .leg(17, 0.0, accel = 1.8).leg(180, 0.0)
            .leg(120, 16.0, turnDeg = 45.0).leg(10, 0.0, accel = 2.0)
    }
}
