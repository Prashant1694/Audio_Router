package com.audiorouter.ride.track

import com.audiorouter.world.Sun
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.max

/** A break on the way: a minute or more in one place. */
data class Stop(val from: Long, val to: Long, val lat: Double, val lng: Double, val atM: Double) {
    val ms: Long get() = to - from
}

/** One part of the ride, up to [toM] metres from the start. */
data class Split(val fromM: Double, val toM: Double, val ms: Long, val climbM: Double) {
    val mps: Double get() = if (ms <= 0) 0.0 else (toM - fromM) / (ms / 1000.0)
}

/** Time spent between [fromKmh] and [toKmh] (null: and faster). */
data class SpeedZone(val fromKmh: Int, val toKmh: Int?, val ms: Long)

/** The ride's course in [size] even steps of its length, for the charts. [topAt]: the step with the top speed, or -1. */
class RideProfile(val size: Int, val stepM: Double, val mps: FloatArray, val alt: FloatArray, val topAt: Int)

/**
 * Everything the ride report says, worked out from the recorded points. Pure code without
 * Android, so it's tested on the computer.
 */
class RideStats(
    val points: List<TrackPoint>,
    /** How far from the start each point is, in metres along the way. */
    val along: DoubleArray,
    /** The speed at each point, see [speedAt]. */
    private val speeds: FloatArray,
    val movingMs: Long,
    val topMps: Double,
    /** Index of the point with the top speed, or -1. */
    val topAt: Int,
    /** Null: this phone doesn't know heights. */
    val climbM: Double?,
    val descentM: Double?,
    val lowestM: Double?,
    val highestM: Double?,
    val stops: List<Stop>,
    val splits: List<Split>,
    val zones: List<SpeedZone>,
    val hardBrakes: Int,
    val quickStarts: Int,
    /** The deepest lean to each side in degrees, estimated from speed and turning. */
    val leanLeft: Double,
    val leanRight: Double,
    val darkMs: Long,
) {
    val startedAt: Long get() = points.firstOrNull()?.t ?: 0L
    val endedAt: Long get() = points.lastOrNull()?.t ?: 0L
    val totalMs: Long get() = endedAt - startedAt
    val distanceM: Double get() = along.lastOrNull() ?: 0.0
    val avgMps: Double get() = if (totalMs <= 0) 0.0 else distanceM / (totalMs / 1000.0)
    val avgMovingMps: Double get() = if (movingMs <= 0) 0.0 else distanceM / (movingMs / 1000.0)

    /**
     * Speed and height in [size] even steps along the way: the mean speed of each, and where the
     * ride was fastest the top speed itself, so a chart says the same as the number next to it.
     */
    fun profile(size: Int): RideProfile {
        val step = distanceM / size
        val means = FloatArray(size)
        val heights = FloatArray(size) { Float.NaN }
        if (points.size < 2 || step <= 0) return RideProfile(size, step, means, heights, -1)
        val time = DoubleArray(size)
        val metres = DoubleArray(size)
        val altSum = DoubleArray(size)
        val altN = IntArray(size)
        for (i in 1 until points.size) {
            val d = along[i] - along[i - 1]
            val seconds = (points[i].t - points[i - 1].t) / 1000.0
            if (d <= 0) continue // standing: shows as a stop, not as a hole in the line
            // Measured speeds, as for the top speed; over a gap only the way and the time are known.
            val mps = if (seconds > MEASURED_S) d / seconds else (speeds[i - 1] + speeds[i]) / 2.0
            val from = along[i - 1] / step
            val to = along[i] / step
            var k = from.toInt().coerceIn(0, size - 1)
            while (k < size && k < to) {
                val share = (minOf(to, k + 1.0) - max(from, k.toDouble())).coerceAtLeast(0.0) / (to - from)
                metres[k] += mps * seconds * share
                time[k] += seconds * share
                k++
            }
            val alt = points[i].alt
            if (!alt.isNaN()) (to.toInt().coerceIn(0, size - 1)).let { altSum[it] += alt.toDouble(); altN[it]++ }
        }
        for (k in 0 until size) {
            means[k] = if (time[k] > 0) minOf(metres[k] / time[k], topMps).toFloat() else if (k > 0) means[k - 1] else 0f
            if (altN[k] > 0) heights[k] = (altSum[k] / altN[k]).toFloat()
        }
        fillGaps(heights)
        val fastest = if (topAt < 0) -1 else (along[topAt] / step).toInt().coerceIn(0, size - 1)
        if (fastest >= 0) means[fastest] = topMps.toFloat()
        return RideProfile(size, step, means, heights, fastest)
    }

    /** The point [m] metres from the start (the last one before it). */
    fun indexAt(m: Double): Int {
        var low = 0
        var high = along.size - 1
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (along[mid] <= m) low = mid else high = mid - 1
        }
        return low
    }

    companion object {
        /** 3 km/h: slower is standing (or pushing the bike). */
        const val MOVING_MPS = 0.85
        private const val MIN_STOP_MS = 60_000L
        private const val GAP_MS = 12_000L
        /** Points closer together than this have their speed measured all the way between them. */
        private const val MEASURED_S = 3.0
        private const val HARD_BRAKE = -3.5
        private const val QUICK_START = 3.2
        private val ZONE_KMH = intArrayOf(0, 20, 40, 60, 80, 100, 120)
        private val SPLIT_KM = doubleArrayOf(1.0, 2.0, 5.0, 10.0, 20.0, 25.0, 50.0, 100.0, 200.0)

        /** [barometer]: the heights come from the air pressure sensor, so small hills count too. */
        fun of(points: List<TrackPoint>, barometer: Boolean = false): RideStats {
            val n = points.size
            val speeds = FloatArray(n) { speedAt(points, it) }
            val along = DoubleArray(n)
            var movingMs = 0L
            for (i in 1 until n) {
                val a = points[i - 1]
                val b = points[i]
                val ms = b.t - a.t
                val d = stepM(a, b)
                along[i] = along[i - 1] + d
                if (ms > 0 && d / (ms / 1000.0) >= MOVING_MPS) movingMs += ms
            }
            var topAt = -1
            for (i in 0 until n) if (topAt < 0 || speeds[i] > speeds[topAt]) topAt = i
            val climbs = climbs(points, if (barometer) 3.0 else 10.0)
            return RideStats(
                points = points,
                along = along,
                speeds = speeds,
                movingMs = movingMs,
                topMps = if (topAt >= 0) speeds[topAt].toDouble() else 0.0,
                topAt = topAt,
                climbM = climbs?.up?.last(),
                descentM = climbs?.down,
                lowestM = climbs?.low,
                highestM = climbs?.high,
                stops = stops(points, along),
                splits = splits(points, along, climbs?.up),
                zones = zones(points, along, speeds),
                hardBrakes = bursts(points, speeds) { it <= HARD_BRAKE },
                quickStarts = bursts(points, speeds) { it >= QUICK_START },
                leanLeft = lean(points, left = true),
                leanRight = lean(points, left = false),
                darkMs = dark(points),
            )
        }

        /** Metres ridden from [a] to [b], the next point. */
        fun stepM(a: TrackPoint, b: TrackPoint): Double {
            val straight = Ground.distanceM(a, b)
            // Faster than 360 km/h: a wrong position being put right, not a way you rode.
            if (straight > 100.0 * (b.t - a.t) / 1000) return 0.0
            if (b.t - a.t > MEASURED_S * 1000 || a.speed.isNaN() || b.speed.isNaN()) return straight
            // The GPS measures speed much better than position: use it where it's there.
            return ((a.speed + b.speed) / 2.0 * (b.t - a.t) / 1000).coerceIn(straight * 0.7, straight * 1.3 + 0.5)
        }

        /** The speed at point [i] in m/s. A single wrong one is evened out with the help of its neighbours. */
        fun speedAt(points: List<TrackPoint>, i: Int): Float {
            val here = measured(points, i)
            return when {
                points.size == 1 -> here
                i == 0 -> minOf(here, measured(points, 1) + 3f)
                i == points.size - 1 -> minOf(here, measured(points, i - 1) + 3f)
                else -> median(measured(points, i - 1), here, measured(points, i + 1))
            }
        }

        /** What the GPS says, or without that the way since the point before. */
        private fun measured(points: List<TrackPoint>, i: Int): Float {
            val p = points[i]
            if (!p.speed.isNaN()) return p.speed
            if (i == 0) return 0f
            val s = (p.t - points[i - 1].t) / 1000.0
            return if (s <= 0) 0f else (Ground.distanceM(points[i - 1], p) / s).toFloat()
        }

        private fun median(a: Float, b: Float, c: Float) = max(minOf(a, b), minOf(max(a, b), c))

        private class Climbs(val up: DoubleArray, val down: Double, val low: Double, val high: Double)

        /** Metres up and down. Only changes of more than [step] count: the rest is noise. */
        private fun climbs(points: List<TrackPoint>, step: Double): Climbs? {
            val known = points.count { !it.alt.isNaN() }
            if (known < 10 || known < points.size / 2) return null
            val heights = FloatArray(points.size) { points[it].alt }
            fillGaps(heights)
            val up = DoubleArray(points.size)
            var down = 0.0
            var from = heights[0].toDouble()
            var low = from
            var high = from
            for (i in heights.indices) {
                // The mean of a few neighbours, so one odd height doesn't make a hill.
                var sum = 0.0
                var count = 0
                for (k in max(0, i - 3)..minOf(heights.lastIndex, i + 3)) {
                    sum += heights[k]
                    count++
                }
                val h = sum / count
                low = minOf(low, h)
                high = max(high, h)
                if (i > 0) up[i] = up[i - 1]
                if (h - from >= step) {
                    up[i] += h - from
                    from = h
                } else if (from - h >= step) {
                    down += from - h
                    from = h
                }
            }
            return Climbs(up, down, low, high)
        }

        private fun fillGaps(values: FloatArray) {
            var last = values.firstOrNull { !it.isNaN() } ?: return
            for (i in values.indices) if (values[i].isNaN()) values[i] = last else last = values[i]
        }

        private fun stops(points: List<TrackPoint>, along: DoubleArray): List<Stop> {
            class Run(val from: Int, var to: Int)
            val runs = ArrayList<Run>()
            for (i in 1 until points.size) {
                val s = (points[i].t - points[i - 1].t) / 1000.0
                if (s <= 0 || (along[i] - along[i - 1]) / s >= MOVING_MPS) continue
                val last = runs.lastOrNull()
                // Rolling a few metres forward in a queue doesn't end a stop.
                if (last != null && along[i - 1] - along[last.to] < 40) last.to = i else runs += Run(i - 1, i)
            }
            val length = along.lastOrNull() ?: 0.0
            return runs.filter { points[it.to].t - points[it.from].t >= MIN_STOP_MS && along[it.from] > 50 && length - along[it.to] > 50 }
                .map { r -> points[(r.from + r.to) / 2].let { Stop(points[r.from].t, points[r.to].t, it.lat, it.lng, along[r.from]) } }
        }

        private fun splits(points: List<TrackPoint>, along: DoubleArray, up: DoubleArray?): List<Split> {
            val length = along.lastOrNull() ?: return emptyList()
            if (length < 1_500) return emptyList()
            val step = (SPLIT_KM.firstOrNull { ceil(length / 1000 / it) <= 12 } ?: 500.0) * 1000
            val splits = ArrayList<Split>()
            var from = 0.0
            var ms = 0L
            var climbFrom = 0.0
            for (i in 1 until points.size) {
                val s = (points[i].t - points[i - 1].t) / 1000.0
                if (s > 0 && (along[i] - along[i - 1]) / s >= MOVING_MPS) ms += points[i].t - points[i - 1].t
                if (along[i] >= from + step || i == points.lastIndex) {
                    val climb = up?.get(i) ?: 0.0
                    if (along[i] - from >= step * 0.05) splits += Split(from, along[i], ms, climb - climbFrom)
                    from = along[i]
                    climbFrom = climb
                    ms = 0
                }
            }
            return splits
        }

        private fun zones(points: List<TrackPoint>, along: DoubleArray, speeds: FloatArray): List<SpeedZone> {
            val time = LongArray(ZONE_KMH.size)
            for (i in 1 until points.size) {
                val ms = points[i].t - points[i - 1].t
                val mps = if (ms > GAP_MS) (along[i] - along[i - 1]) / (ms / 1000.0) else (speeds[i] + speeds[i - 1]) / 2.0
                if (mps < MOVING_MPS) continue
                val kmh = mps * 3.6
                time[ZONE_KMH.indexOfLast { it <= kmh }.coerceAtLeast(0)] += ms
            }
            val used = time.indexOfLast { it > 0 }
            return (0..used).map { SpeedZone(ZONE_KMH[it], ZONE_KMH.getOrNull(it + 1), time[it]) }
        }

        /** How often the speed changed by an amount that [counts] (m/s²), measured over about two seconds. */
        private fun bursts(points: List<TrackPoint>, speeds: FloatArray, counts: (Double) -> Boolean): Int {
            var n = 0
            var last = 0L
            for (i in points.indices) {
                val j = (i + 1..minOf(i + 4, points.lastIndex)).firstOrNull { points[it].t - points[i].t in 1_500..3_200 } ?: continue
                val change = (speeds[j] - speeds[i]) / ((points[j].t - points[i].t) / 1000.0)
                if (!counts(change)) continue
                if (points[i].t - last > 6_000) n++
                last = points[i].t
            }
            return n
        }

        /** Leaning into a curve balances speed × turning against gravity, so those two give the angle. */
        private fun lean(points: List<TrackPoint>, left: Boolean): Double {
            val leans = FloatArray(points.size)
            for (i in 1 until points.lastIndex) {
                val a = points[i - 1]
                val b = points[i + 1]
                val s = (b.t - a.t) / 1000.0
                val v = points[i].speed
                if (v.isNaN() || v < 6 || a.bearing.isNaN() || b.bearing.isNaN() || s !in 0.8..3.5) continue
                val turn = Math.toRadians(Ground.turnDeg(a.bearing.toDouble(), b.bearing.toDouble())) / s
                val angle = Math.toDegrees(atan(v * turn / 9.81))
                if (abs(angle) < 55) leans[i] = (if (left) -angle else angle).toFloat()
            }
            // Two in a row must agree: a single odd heading isn't a curve.
            var best = 0f
            for (i in 1 until leans.size) best = max(best, minOf(leans[i - 1], leans[i]))
            return best.toDouble()
        }

        private fun dark(points: List<TrackPoint>): Long {
            var ms = 0L
            var checkedAt = Long.MIN_VALUE
            var isDark = false
            for (i in 1 until points.size) {
                val p = points[i]
                if (checkedAt == Long.MIN_VALUE || p.t - checkedAt > 60_000) {
                    checkedAt = p.t
                    isDark = Sun.at(p.t, p.lat, p.lng).elevation < DARK_DEG
                }
                if (isDark) ms += p.t - points[i - 1].t
            }
            return ms
        }

        /** Civil dusk: street lights are on. */
        private const val DARK_DEG = -5.0
    }
}
