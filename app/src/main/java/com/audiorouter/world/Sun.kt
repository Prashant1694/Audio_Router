package com.audiorouter.world

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** Where the sun stands, for the light on the map and the part of a ride after dark. */
object Sun {
    /** [azimuth]: compass direction in degrees; [elevation]: degrees above the horizon (negative: below). */
    data class Position(val azimuth: Double, val elevation: Double)

    /** The sun over [lat], [lng] at [t] (ms since 1970). Good to a fraction of a degree. */
    fun at(t: Long, lat: Double, lng: Double): Position {
        val days = t / 86_400_000.0 - 10_957.5 // since noon on 1 January 2000
        val anomaly = rad(357.5291 + 0.98560028 * days)
        val center = rad(1.9148) * sin(anomaly) + rad(0.02) * sin(2 * anomaly) + rad(0.0003) * sin(3 * anomaly)
        val ecliptic = anomaly + center + rad(102.9372) + PI
        val tilt = rad(23.4397)
        val declination = asin(sin(tilt) * sin(ecliptic))
        val rightAscension = atan2(sin(ecliptic) * cos(tilt), cos(ecliptic))
        val sidereal = rad(280.16 + 360.9856235 * days + lng)
        val hour = sidereal - rightAscension
        val phi = rad(lat)
        val elevation = asin(sin(phi) * sin(declination) + cos(phi) * cos(declination) * cos(hour))
        val azimuth = atan2(sin(hour), cos(hour) * sin(phi) - tan(declination) * cos(phi)) + PI
        return Position((Math.toDegrees(azimuth) + 360) % 360, Math.toDegrees(elevation))
    }

    private fun rad(degrees: Double) = Math.toRadians(degrees)
}
