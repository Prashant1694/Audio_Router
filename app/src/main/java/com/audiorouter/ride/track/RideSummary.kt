package com.audiorouter.ride.track

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/** The few numbers of a ride its list entry shows, so the whole line doesn't have to be read for it. */
data class RideSummary(
    val distanceM: Double,
    val totalMs: Long,
    val movingMs: Long,
    val topMps: Double,
    val climbM: Double? = null,
    val stops: Int = 0,
    /** Names of where it started and ended, once known ("Home", a town); see [Ends]. */
    val from: String? = null,
    val to: String? = null,
    /** The line's outline for a small drawing: x and y in turns, 0..1000, y down. */
    val shape: List<Int> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("m", distanceM.roundToInt())
        .put("ms", totalMs)
        .put("moving", movingMs)
        .put("top", (topMps * 100).roundToInt() / 100.0)
        .put("climb", climbM?.roundToInt())
        .put("stops", stops)
        .put("from", from)
        .put("to", to)
        .put("shape", JSONArray(shape))

    companion object {
        fun of(stats: RideStats) = RideSummary(
            distanceM = stats.distanceM,
            totalMs = stats.totalMs,
            movingMs = stats.movingMs,
            topMps = stats.topMps,
            climbM = stats.climbM,
            stops = stats.stops.size,
            shape = Shape.of(stats.points),
        )

        fun fromJson(j: JSONObject): RideSummary {
            fun str(key: String) = if (j.isNull(key)) null else j.optString(key).ifEmpty { null }
            return RideSummary(
                distanceM = j.optDouble("m", 0.0),
                totalMs = j.optLong("ms"),
                movingMs = j.optLong("moving"),
                topMps = j.optDouble("top", 0.0),
                climbM = if (j.isNull("climb")) null else j.optDouble("climb"),
                stops = j.optInt("stops"),
                from = str("from"),
                to = str("to"),
                shape = j.optJSONArray("shape")?.let { a -> List(a.length()) { a.optInt(it) } } ?: emptyList(),
            )
        }

        /** "Morning ride": what a ride is called until it gets a better name. */
        fun nameFor(startedAt: Long, zone: ZoneId = ZoneId.systemDefault()): String =
            when (Instant.ofEpochMilli(startedAt).atZone(zone).hour) {
                in 4..11 -> "Morning ride"
                in 12..16 -> "Afternoon ride"
                in 17..20 -> "Evening ride"
                else -> "Night ride"
            }
    }
}

/** The outline of a line in a few dozen points. */
object Shape {
    private const val SIZE = 1000

    /** At most [max] points as x and y in turns, 0..1000, north up, sides in proportion. */
    fun of(points: List<TrackPoint>, max: Int = 90): List<Int> {
        if (points.size < 2) return emptyList()
        val shrink = cos(Math.toRadians(points[0].lat))
        val x = DoubleArray(points.size) { points[it].lng * shrink }
        val y = DoubleArray(points.size) { -points[it].lat }
        val side = max(x.max() - x.min(), y.max() - y.min())
        if (side <= 0) return emptyList()
        val midX = (x.max() + x.min()) / 2
        val midY = (y.max() + y.min()) / 2
        for (i in x.indices) {
            x[i] = (x[i] - midX) / side + 0.5
            y[i] = (y[i] - midY) / side + 0.5
        }
        return simplify(x, y, max).flatMap { listOf(round(x[it]), round(y[it])) }
    }

    private fun round(v: Double) = (v * SIZE).roundToInt().coerceIn(0, SIZE)

    /** Indices to keep: the fewest that stay close to the line (Douglas–Peucker), at most [max]. */
    private fun simplify(x: DoubleArray, y: DoubleArray, max: Int): List<Int> {
        var tolerance = 1.0 / 400
        while (true) {
            val keep = BooleanArray(x.size)
            keep[0] = true
            keep[x.lastIndex] = true
            val todo = ArrayDeque<IntArray>()
            todo += intArrayOf(0, x.lastIndex)
            while (todo.isNotEmpty()) {
                val (a, b) = todo.removeLast()
                var far = -1
                var farthest = tolerance
                for (i in a + 1 until b) {
                    val d = distance(x[i], y[i], x[a], y[a], x[b], y[b])
                    if (d > farthest) {
                        farthest = d
                        far = i
                    }
                }
                if (far >= 0) {
                    keep[far] = true
                    todo += intArrayOf(a, far)
                    todo += intArrayOf(far, b)
                }
            }
            val kept = keep.indices.filter { keep[it] }
            if (kept.size <= max) return kept
            tolerance *= 1.6
        }
    }

    private fun distance(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax
        val dy = by - ay
        val length = hypot(dx, dy)
        if (length < 1e-12) return hypot(px - ax, py - ay)
        val along = ((px - ax) * dx + (py - ay) * dy) / (length * length)
        return if (along <= 0) hypot(px - ax, py - ay) else if (along >= 1) hypot(px - bx, py - by) else abs((px - ax) * dy - (py - ay) * dx) / length
    }
}
