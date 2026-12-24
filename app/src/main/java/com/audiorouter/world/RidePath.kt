package com.audiorouter.world

import com.audiorouter.ride.track.TrackPoint
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Finds the road at a place. */
internal interface RoadFinder {
    class Found {
        /** Metres east and north to the middle of the road. */
        var east = 0f
        var north = 0f
        /** The compass direction the road runs here, the way the rider goes. */
        var course = 0f
        /** Where the rider is across the road, in metres to the right of its middle, and where one can be. */
        var side = 0f
        var from = 0f
        var to = 0f
        /** 0..1: how clear it is that this is the road. */
        var sure = 0f
    }

    /** The road of a rider at [x], [y] (world map) heading for [heading]°, into [out]. False if there's none nearby. */
    fun onto(x: Double, y: Double, heading: Float, out: Found): Boolean
}

/**
 * The way of a ride as it's drawn: the recorded points, moved onto the road where it's clear
 * which one it is (the GPS is a few metres off), with soft curves between them. The line only
 * grows; its last piece may still change when the next point shows how the curve goes on.
 *
 * For one thread only.
 */
internal class RidePath(private val roads: RoadFinder?) {
    /** The recorded points on the world map, with the GPS's trembling taken out. */
    var count = 0
        private set
    private var time = LongArray(256)
    private var rawX = DoubleArray(256)
    private var rawY = DoubleArray(256)
    private var speed = FloatArray(256)
    /** The last direction known for sure, compass degrees. */
    private var course = FloatArray(256)
    private var offE = FloatArray(256)
    private var offN = FloatArray(256)
    /** Where across the road it is, in metres to the right of the middle; NaN: on no road. */
    private var lane = FloatArray(256)
    /** Which of the drawn points it is. */
    private var knot = IntArray(256)

    /** The drawn line: places on the world map, metres from the start, speed in m/s. */
    var size = 0
        private set
    var x = DoubleArray(512)
        private set
    var y = DoubleArray(512)
        private set
    var along = DoubleArray(512)
        private set
    var pace = FloatArray(512)
        private set

    /** The first drawn point that's new or different since [drawn]. */
    var changedFrom = 0
        private set

    /** Metres from the start to the end. */
    val length: Double get() = if (size == 0) 0.0 else along[size - 1]
    val firstTime: Long get() = if (count == 0) 0 else time[0]
    val lastTime: Long get() = if (count == 0) 0 else time[count - 1]
    val lastSpeed: Float get() = if (count == 0) 0f else speed[count - 1]

    /** The box around it: west, north, east, south on the world map. */
    val box = doubleArrayOf(1.0, 1.0, 0.0, 0.0)

    fun drawn() {
        changedFrom = size
    }

    fun append(points: List<TrackPoint>) {
        if (points.isEmpty()) return
        val from = count
        for (point in points) {
            if (count > 0 && point.t <= time[count - 1]) continue
            room(count + 1)
            place[0] = Mercator.x(point.lng)
            place[1] = Mercator.y(point.lat)
            val p = if (point.bearing.isNaN() || believable(point)) point else point.copy(bearing = Float.NaN)
            if (count > 0) steady(p)
            val px = place[0]
            val py = place[1]
            time[count] = p.t
            rawX[count] = px
            rawY[count] = py
            speed[count] = if (p.speed.isNaN()) -1f else p.speed
            course[count] = course(p)
            box[0] = min(box[0], px)
            box[1] = min(box[1], py)
            box[2] = max(box[2], px)
            box[3] = max(box[3], py)
            count++
        }
        if (count > from) build(from)
    }

    private val place = DoubleArray(2)

    /**
     * Whether the direction that came with [p] was really measured: some phones always say north,
     * or repeat an old one. It has to fit the step just made, roughly; in the middle of a sharp
     * turn it's ahead of that by half the turn.
     */
    private fun believable(p: TrackPoint): Boolean {
        val north = p.bearing == 0f
        if (count == 0 || p.t - time[count - 1] > 3_500) return !north
        val dx = place[0] - rawX[count - 1]
        val dy = place[1] - rawY[count - 1]
        if (hypot(dx, dy) * Mercator.metres(place[1]) < 2.2) return !north
        return abs(turn(heading(dx, dy), p.bearing)) < if (north) 45 else 80
    }

    /**
     * Takes the trembling out of a new GPS position (in [place]). Speed and direction are measured
     * much better than the place: where they say the rider must be by now counts as well. When
     * it's slow and they aren't known, sideways steps count little until they last.
     */
    private fun steady(p: TrackPoint) {
        val i = count - 1
        val s = (p.t - time[i]) / 1000.0
        val h = course[i]
        if (s > 3.5 || h.isNaN()) return
        val metres = Mercator.metres(place[1])
        val e = (place[0] - rawX[i]) * metres
        val n = (rawY[i] - place[1]) * metres
        if (hypot(e, n) > 60) return
        val ee: Double
        val nn: Double
        if (p.speed > 2.5f && !p.bearing.isNaN() && speed[i] > 2) {
            val turn = turn(h, p.bearing)
            if (abs(turn) > 60) return
            val d = (speed[i] + p.speed) / 2 * s
            ee = east(h + turn / 2) * d
            nn = north(h + turn / 2) * d
            if (hypot(ee - e, nn - n) > 12) return
        } else {
            val along = e * east(h) + n * north(h)
            ee = along * east(h)
            nn = along * north(h)
        }
        place[0] = rawX[i] + (ee + (e - ee) * TRUST) / metres
        place[1] = rawY[i] - (nn + (n - nn) * TRUST) / metres
    }

    /** The direction at a new point: the measured one when it's moving, else worked out over a few metres. */
    private fun course(p: TrackPoint): Float {
        if (p.speed > 1.5f && !p.bearing.isNaN()) return p.bearing
        if (count == 0) return Float.NaN
        val metres = Mercator.metres(place[1])
        var i = count - 1
        while (i > 0 && count - i < 12 && hypot(place[0] - rawX[i], place[1] - rawY[i]) * metres < 8) i--
        val far = hypot(place[0] - rawX[i], place[1] - rawY[i]) * metres
        return if (far < 8 && !(course[count - 1].isNaN() && far > 3)) course[count - 1] else heading(place[0] - rawX[i], place[1] - rawY[i])
    }

    /** A map with roads came in for this square of the world: the points in it are moved onto them. */
    fun roadsChanged(west: Double, north: Double, size: Double) {
        if (box[0] > west + size || box[2] < west || box[1] > north + size || box[3] < north) return
        val first = (0 until count).firstOrNull { rawX[it] in west..west + size && rawY[it] in north..north + size } ?: return
        build(first)
    }

    private fun room(n: Int) {
        if (n <= time.size) return
        val m = max(n, time.size * 2)
        time = time.copyOf(m)
        rawX = rawX.copyOf(m)
        rawY = rawY.copyOf(m)
        speed = speed.copyOf(m)
        course = course.copyOf(m)
        offE = offE.copyOf(m)
        offN = offN.copyOf(m)
        lane = lane.copyOf(m)
        knot = knot.copyOf(m)
    }

    private val road = RoadFinder.Found()

    /** Works out the line again from recorded point [from] on. */
    private fun build(from: Int) {
        val metres = Mercator.metres(rawY[from])
        for (i in from until count) {
            if (speed[i] < 0) speed[i] = if (i > 0) (gap(i - 1, i, metres) / ((time[i] - time[i - 1]) / 1000.0)).toFloat().coerceAtMost(60f) else 0f
            place(i, metres)
        }
        // The piece before the first new point bends towards it.
        val first = max(1, from - 1)
        size = if (from == 0) 0 else knot[max(0, first - 1)] + 1
        if (from == 0) add(px(0, metres), py(0, metres), speed[0]).also { knot[0] = 0 }
        for (i in first until count) piece(i, metres)
        changedFrom = min(changedFrom, if (from == 0) 0 else knot[max(0, first - 1)])
    }

    private fun gap(a: Int, b: Int, metres: Double) = hypot(rawX[b] - rawX[a], rawY[b] - rawY[a]) * metres
    private fun px(i: Int, metres: Double) = rawX[i] + offE[i] / metres
    private fun py(i: Int, metres: Double) = rawY[i] - offN[i] / metres

    /** How far point [i] is moved onto the road. The shift changes slowly along the way, so the line never jumps. */
    private fun place(i: Int, metres: Double) {
        val step = if (i == 0) 0f else gap(i - 1, i, metres).toFloat()
        val heading = course[i]
        lane[i] = if (i == 0) Float.NaN else lane[i - 1]
        var e = 0f
        var n = 0f
        var known = false
        if (roads != null && !heading.isNaN() && roads.onto(rawX[i], rawY[i], heading, road)) {
            // Which side of the road it is shows only over a longer stretch.
            val side = road.side.coerceIn(road.from, road.to)
            val at = if (lane[i].isNaN()) side else lane[i] + (side - lane[i]) * (1 - exp(-step / 45f))
            lane[i] = at.coerceIn(road.from, road.to)
            e = (road.east + north(road.course) * lane[i]) * road.sure
            n = (road.north - east(road.course) * lane[i]) * road.sure
            known = true
        }
        if (i == 0) {
            offE[0] = e
            offN[0] = n
            return
        }
        val k = if (known) 1 - exp(-max(step, 0.3f) / 9f) else 1 - exp(-step / 40f)
        offE[i] = offE[i - 1] + (e - offE[i - 1]) * k
        offN[i] = offN[i - 1] + (n - offN[i - 1]) * k
    }

    /** The line from recorded point [i] - 1 to [i], bent softly through both. */
    private fun piece(i: Int, metres: Double) {
        val x1 = px(i - 1, metres)
        val y1 = py(i - 1, metres)
        val x2 = px(i, metres)
        val y2 = py(i, metres)
        val dx = x2 - x1
        val dy = y2 - y1
        val d = hypot(dx, dy)
        val m = d * metres
        if (m > 0.02) {
            val start = tangent(i - 1, metres, dx, dy, d)
            val sx = tx
            val sy = ty
            val end = tangent(i, metres, dx, dy, d)
            val bend = max(start, end)
            val steps = if (bend < 0.02 || m > 400) 1 else min(16, max(2, (m / 3).toInt() + (bend * 6).toInt()))
            for (k in 1..steps) {
                val t = k.toDouble() / steps
                val t2 = t * t
                val t3 = t2 * t
                val h1 = 2 * t3 - 3 * t2 + 1
                val h2 = t3 - 2 * t2 + t
                val h3 = -2 * t3 + 3 * t2
                val h4 = t3 - t2
                add(h1 * x1 + h2 * sx * d + h3 * x2 + h4 * tx * d, h1 * y1 + h2 * sy * d + h3 * y2 + h4 * ty * d, speed[i - 1] + (speed[i] - speed[i - 1]) * t.toFloat())
            }
        }
        knot[i] = size - 1
    }

    private var tx = 0.0
    private var ty = 0.0

    /** The direction of the line at point [i] into [tx], [ty]; returns how much it differs from the piece's own ([dx], [dy]). */
    private fun tangent(i: Int, metres: Double, dx: Double, dy: Double, d: Double): Double {
        tx = dx / d
        ty = dy / d
        if (i == 0 || i == count - 1) return 0.0
        val ax = px(i, metres) - px(i - 1, metres)
        val ay = py(i, metres) - py(i - 1, metres)
        val bx = px(i + 1, metres) - px(i, metres)
        val by = py(i + 1, metres) - py(i, metres)
        val la = hypot(ax, ay)
        val lb = hypot(bx, by)
        if (la * metres < 0.3 || lb * metres < 0.3) return 0.0
        // Turning round on the spot is no curve.
        if ((ax * bx + ay * by) / (la * lb) < -0.2) return 0.0
        var x = ax / la * lb + bx / lb * la
        var y = ay / la * lb + by / lb * la
        val l = hypot(x, y)
        if (l < 1e-15) return 0.0
        x /= l
        y /= l
        val off = abs(x * ty - y * tx)
        tx = x
        ty = y
        return off
    }

    private fun add(px: Double, py: Double, v: Float) {
        if (size == x.size) {
            val m = size * 2
            x = x.copyOf(m)
            y = y.copyOf(m)
            along = along.copyOf(m)
            pace = pace.copyOf(m)
        }
        x[size] = px
        y[size] = py
        pace[size] = v
        along[size] = if (size == 0) 0.0 else along[size - 1] + hypot(px - x[size - 1], py - y[size - 1]) * Mercator.metres(py)
        size++
    }

    // ---------------------------------------------------------------- reading it

    /** Metres from the start at the time [t]; the speed then goes to [paceAt]. */
    fun alongAt(t: Long): Double {
        if (count == 0) return 0.0
        if (t <= time[0] || count == 1) {
            paceAt = if (t < time[0]) 0f else speed[0]
            return 0.0
        }
        if (t >= time[count - 1]) {
            paceAt = speed[count - 1]
            return length
        }
        var low = 0
        var high = count - 1
        while (high - low > 1) {
            val mid = (low + high) / 2
            if (time[mid] <= t) low = mid else high = mid
        }
        val a0 = along[knot[low]]
        val a1 = along[knot[high]]
        val dt = (time[high] - time[low]) / 1000.0
        val u = (t - time[low]) / 1000.0 / dt
        val mean = (a1 - a0) / dt
        // The speeds at both ends shape the way between them, but it never runs backwards.
        val v0 = speed[low].toDouble().coerceIn(0.0, 3 * mean)
        val v1 = speed[high].toDouble().coerceIn(0.0, 3 * mean)
        paceAt = if (dt > 20) mean.toFloat() else (speed[low] + (speed[high] - speed[low]) * u).toFloat()
        val u2 = u * u
        val u3 = u2 * u
        return (2 * u3 - 3 * u2 + 1) * a0 + (u3 - 2 * u2 + u) * dt * v0 + (-2 * u3 + 3 * u2) * a1 + (u3 - u2) * dt * v1
    }

    var paceAt = 0f
        private set

    /** The time when [m] metres were ridden. */
    fun timeAt(m: Double): Long {
        if (count == 0) return 0
        var low = 0
        var high = count - 1
        while (high - low > 1) {
            val mid = (low + high) / 2
            if (along[knot[mid]] <= m) low = mid else high = mid
        }
        if (low == high) return time[low]
        val a0 = along[knot[low]]
        val a1 = along[knot[high]]
        val u = if (a1 - a0 < 1e-6) 0.0 else ((m - a0) / (a1 - a0)).coerceIn(0.0, 1.0)
        return time[low] + ((time[high] - time[low]) * u).toLong()
    }

    /** The place [m] metres from the start, into [out] (x and y on the world map). Beyond the ends it goes straight on. */
    fun at(m: Double, out: DoubleArray) {
        if (size == 0) return
        if (size == 1) {
            out[0] = x[0]
            out[1] = y[0]
            return
        }
        val i = indexAt(m)
        val d = along[i + 1] - along[i]
        val u = if (d < 1e-9) 0.0 else (m - along[i]) / d
        out[0] = x[i] + (x[i + 1] - x[i]) * u
        out[1] = y[i] + (y[i + 1] - y[i]) * u
    }

    /** The drawn point before [m] metres (never the last one). */
    fun indexAt(m: Double): Int {
        var low = 0
        var high = size - 1
        while (high - low > 1) {
            val mid = (low + high) / 2
            if (along[mid] <= m) low = mid else high = mid
        }
        return low
    }

    private val a = DoubleArray(2)
    private val b = DoubleArray(2)

    /** Where the line leads [m] metres from the start, looked at over [span] metres. NaN if it goes nowhere. */
    fun headingAt(m: Double, span: Double): Float {
        if (size < 2) return Float.NaN
        at((m - span / 2).coerceIn(0.0, length), a)
        at((m + span / 2).coerceIn(0.0, length), b)
        if (hypot(b[0] - a[0], b[1] - a[1]) < 1e-12) return Float.NaN
        return heading(b[0] - a[0], b[1] - a[1])
    }

    companion object {
        /** How much a new GPS position counts against the one expected. */
        private const val TRUST = 0.4

        /** The compass direction of a step on the world map (its y points south). */
        fun heading(dx: Double, dy: Double): Float = ((Math.toDegrees(atan2(dx, -dy)) + 360) % 360).toFloat()

        fun turn(from: Float, to: Float): Float {
            val d = (to - from) % 360
            return if (d > 180) d - 360 else if (d < -180) d + 360 else d
        }

        fun east(heading: Float) = sin(Math.toRadians(heading.toDouble())).toFloat()
        fun north(heading: Float) = cos(Math.toRadians(heading.toDouble())).toFloat()
    }
}
