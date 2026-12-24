package com.audiorouter.ride.track

import java.io.ByteArrayOutputStream
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/** One point of a recorded ride. What the phone didn't know is NaN. */
data class TrackPoint(
    /** System.currentTimeMillis() of the GPS fix. */
    val t: Long,
    val lat: Double,
    val lng: Double,
    /** Metres. */
    val alt: Float = Float.NaN,
    /** Metres per second. */
    val speed: Float = Float.NaN,
    /** Where it was heading, compass degrees. */
    val bearing: Float = Float.NaN,
    /** How exact the position is, in metres (68 %). */
    val acc: Float = Float.NaN,
)

/** Distances and directions on the ground, precise enough between two points of a ride. */
object Ground {
    private const val R = 6_371_008.8

    fun distanceM(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val a = sin((p2 - p1) / 2)
        val b = sin(Math.toRadians(lng2 - lng1) / 2)
        return 2 * R * asin(sqrt(min(1.0, a * a + cos(p1) * cos(p2) * b * b)))
    }

    fun distanceM(a: TrackPoint, b: TrackPoint): Double = distanceM(a.lat, a.lng, b.lat, b.lng)

    /** Compass degrees from the first point to the second, 0..360. */
    fun bearingDeg(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lng2 - lng1)
        return (Math.toDegrees(atan2(sin(dl) * cos(p2), cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl))) + 360) % 360
    }

    /** From direction [from] to [to], the shorter way round: -180..180. */
    fun turnDeg(from: Double, to: Double): Double {
        val d = (to - from) % 360
        return if (d > 180) d - 360 else if (d < -180) d + 360 else d
    }
}

/**
 * A stretch of a ride in few bytes (about 11 a point): for the phone's own storage, and for
 * sharing a ride live. Times to 0.1 s, positions to 0.1 m, heights to 0.1 m, speeds to 0.01 m/s.
 */
object TrackCodec {
    private const val VERSION = 1
    private const val DEG = 1e6

    class BadTrack(message: String) : Exception(message)

    /** [p] as it will be once it has been stored: so a ride has the same numbers from its first moment on. */
    fun rounded(p: TrackPoint): TrackPoint = p.copy(
        t = p.t / 100 * 100,
        lat = (p.lat * DEG).roundToLong() / DEG,
        lng = (p.lng * DEG).roundToLong() / DEG,
        alt = if (p.alt.isNaN()) p.alt else (p.alt * 10).roundToLong() / 10f,
        speed = if (p.speed.isNaN()) p.speed else (p.speed * 100).roundToLong() / 100f,
        bearing = if (p.bearing.isNaN()) p.bearing else p.bearing.roundToLong().toFloat(),
        acc = if (p.acc.isNaN()) p.acc else p.acc.roundToInt().coerceIn(0, 255).toFloat(),
    )

    fun encode(points: List<TrackPoint>): ByteArray {
        val out = ByteArrayOutputStream(16 + points.size * 12)
        out.write(VERSION)
        varint(out, points.size.toLong())
        var t = 0L
        var lat = 0L
        var lng = 0L
        var alt = 0L
        var speed = 0L
        var bearing = 0L
        for (p in points) {
            val nt = p.t / 100
            val nLat = (p.lat * DEG).roundToLong()
            val nLng = (p.lng * DEG).roundToLong()
            signed(out, nt - t)
            signed(out, nLat - lat)
            signed(out, nLng - lng)
            t = nt
            lat = nLat
            lng = nLng
            val known = (if (p.alt.isNaN()) 0 else 1) or (if (p.speed.isNaN()) 0 else 2) or
                (if (p.bearing.isNaN()) 0 else 4) or (if (p.acc.isNaN()) 0 else 8)
            out.write(known)
            if (!p.alt.isNaN()) (p.alt * 10).roundToLong().let { signed(out, it - alt); alt = it }
            if (!p.speed.isNaN()) (p.speed * 100).roundToLong().let { signed(out, it - speed); speed = it }
            if (!p.bearing.isNaN()) p.bearing.roundToLong().let { signed(out, it - bearing); bearing = it }
            if (!p.acc.isNaN()) out.write(p.acc.roundToInt().coerceIn(0, 255))
        }
        return out.toByteArray()
    }

    /** Throws [BadTrack] if [bytes] aren't a track. */
    fun decode(bytes: ByteArray): List<TrackPoint> {
        val read = Reader(bytes)
        if (read.byte() != VERSION) throw BadTrack("unknown version")
        val count = read.varint()
        if (count !in 0..bytes.size.toLong()) throw BadTrack("bad count")
        val points = ArrayList<TrackPoint>(count.toInt())
        var t = 0L
        var lat = 0L
        var lng = 0L
        var alt = 0L
        var speed = 0L
        var bearing = 0L
        repeat(count.toInt()) {
            t += read.signed()
            lat += read.signed()
            lng += read.signed()
            val known = read.byte()
            if (known and 1 != 0) alt += read.signed()
            if (known and 2 != 0) speed += read.signed()
            if (known and 4 != 0) bearing += read.signed()
            val acc = if (known and 8 != 0) read.byte().toFloat() else Float.NaN
            val point = TrackPoint(
                t = t * 100,
                lat = lat / DEG,
                lng = lng / DEG,
                alt = if (known and 1 != 0) alt / 10f else Float.NaN,
                speed = if (known and 2 != 0) speed / 100f else Float.NaN,
                bearing = if (known and 4 != 0) bearing.toFloat() else Float.NaN,
                acc = acc,
            )
            if (point.lat !in -90.0..90.0 || point.lng !in -180.0..180.0) throw BadTrack("bad position")
            points += point
        }
        return points
    }

    private class Reader(private val bytes: ByteArray) {
        private var at = 0

        fun byte(): Int = if (at < bytes.size) bytes[at++].toInt() and 0xFF else throw BadTrack("cut off")

        fun varint(): Long {
            var value = 0L
            var shift = 0
            while (true) {
                val b = byte()
                value = value or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return value
                shift += 7
                if (shift > 63) throw BadTrack("bad number")
            }
        }

        fun signed(): Long = varint().let { (it ushr 1) xor -(it and 1) }
    }

    private fun varint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while (v and 0x7F.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    private fun signed(out: ByteArrayOutputStream, value: Long) = varint(out, (value shl 1) xor (value shr 63))
}
