package com.audiorouter.rooms

import java.util.Locale
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Distances and directions between riders, for the group ride's radar. Plain math, no maps. */
object Geo {
    private const val EARTH_RADIUS_M = 6_371_000.0

    /** Ring sizes the radar can use, in metres. */
    private val RANGES = doubleArrayOf(200.0, 500.0, 1_000.0, 2_000.0, 5_000.0, 10_000.0, 20_000.0, 50_000.0, 100_000.0, 250_000.0)

    /** Great-circle distance in metres. */
    fun distanceM(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = p2 - p1
        val dl = Math.toRadians(lng2 - lng1)
        val h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * EARTH_RADIUS_M * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    /** Compass direction from the first point to the second, 0–360° (0 = north, 90 = east). */
    fun bearingDeg(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lng2 - lng1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }

    /** The radar's outer ring: the smallest of [RANGES] that fits [farthestM] with a little room. */
    fun rangeFor(farthestM: Double): Double = RANGES.firstOrNull { it >= farthestM * 1.15 } ?: RANGES.last()

    /** [bearing] as seen by someone heading [heading] (both compass degrees): -180..180, 0 = straight ahead. */
    fun relativeDeg(bearing: Double, heading: Double): Double {
        var d = (bearing - heading) % 360
        if (d > 180) d -= 360
        if (d < -180) d += 360
        return d
    }

    /** "ahead", "behind", "to your left"… for a direction relative to where you're heading. */
    fun sideText(relative: Double): String = when {
        relative >= -35 && relative <= 35 -> "ahead"
        relative > 35 && relative < 145 -> "to your right"
        relative < -35 && relative > -145 -> "to your left"
        else -> "behind"
    }

    /** "N", "NE"… for a compass direction. */
    fun compassText(bearing: Double): String {
        val names = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        return names[(((bearing % 360) + 360) % 360 / 45.0).roundToInt() % 8]
    }

    /** "80 m", "450 m", "1.2 km", "37 km". */
    fun distanceText(m: Double): String = when {
        m < 100 -> "${(m / 10).roundToInt() * 10} m"
        m < 1_000 -> "${(m / 50).roundToInt() * 50} m"
        m < 10_000 -> String.format(Locale.US, "%.1f km", m / 1000)
        else -> "${(m / 1000).roundToInt()} km"
    }
}
