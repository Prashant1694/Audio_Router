package com.audiorouter.world

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** The roads of one tile in a grid, so the one at a place is found quickly. */
internal class RoadGrid(private val id: TileId, val lines: RoadLines) {
    /** Road number and point number (its piece begins there), for each square one after the other. */
    private val starts = IntArray(N * N + 1)
    private val pieces: IntArray

    init {
        val lists = arrayOfNulls<IntList>(N * N)
        lines.roads.forEachIndexed { r, road ->
            val p = road.points
            for (i in 0 until p.size - 2 step 2) {
                val x0 = col(min(p[i], p[i + 2]))
                val x1 = col(max(p[i], p[i + 2]))
                val y0 = row(min(p[i + 1], p[i + 3]))
                val y1 = row(max(p[i + 1], p[i + 3]))
                for (y in max(0, y0)..min(N - 1, y1)) for (x in max(0, x0)..min(N - 1, x1)) {
                    val list = lists[y * N + x] ?: IntList(8).also { lists[y * N + x] = it }
                    list.add(r)
                    list.add(i)
                }
            }
        }
        pieces = IntArray(lists.sumOf { it?.size ?: 0 })
        var at = 0
        lists.forEachIndexed { k, list ->
            starts[k] = at
            if (list != null) for (i in 0 until list.size) pieces[at++] = list[i]
        }
        starts[N * N] = at
    }

    private fun col(x: Double) = Math.floor((x - id.west) / id.size * N).toInt()
    private fun row(y: Double) = Math.floor((y - id.north) / id.size * N).toInt()

    /** Calls [use] with every piece of road near [x], [y] (some twice). */
    inline fun near(x: Double, y: Double, use: (road: RoadLines.Road, at: Int) -> Unit) {
        val c = col(x)
        val r = row(y)
        for (cy in max(0, r - 1)..min(N - 1, r + 1)) for (cx in max(0, c - 1)..min(N - 1, c + 1)) {
            for (k in starts[cy * N + cx] until starts[cy * N + cx + 1] step 2) use(lines.roads[pieces[k]], pieces[k + 1])
        }
    }

    companion object {
        /** Squares of about 30 m. */
        private const val N = 72
    }
}

/** All roads known by now, for moving a ride onto them and for saying where it is. */
internal class Roads : RoadFinder {
    private val grids = HashMap<TileId, RoadGrid>()
    private var leftHand: Boolean? = null

    fun add(id: TileId, grid: RoadGrid) {
        grids[id] = grid
    }

    fun remove(id: TileId) {
        grids.remove(id)
    }

    fun has(x: Double, y: Double) = TileId.at(x, y, TileId.MAX_Z) in grids

    override fun onto(x: Double, y: Double, heading: Float, out: RoadFinder.Found): Boolean {
        val grid = grids[TileId.at(x, y, TileId.MAX_Z)] ?: return false
        val metres = Mercator.metres(y)
        var best = 1e9f
        var second = 1e9f
        var bestE = 0f
        var bestN = 0f
        var bestRoad: RoadLines.Road? = null
        var direction = 0f
        grid.near(x, y) { road, i ->
            val p = road.points
            val ax = (p[i] - x) * metres
            val ay = (y - p[i + 1]) * metres
            val dx = (p[i + 2] - p[i]) * metres
            val dy = (p[i + 1] - p[i + 3]) * metres
            val l2 = dx * dx + dy * dy
            if (l2 < 1e-4) return@near
            val t = (-(ax * dx + ay * dy) / l2).coerceIn(0.0, 1.0)
            val e = (ax + dx * t).toFloat()
            val n = (ay + dy * t).toFloat()
            val d = hypot(e, n)
            if (d > REACH_M) return@near
            val course = RidePath.heading(dx, -dy)
            var off = abs(RidePath.turn(course, heading))
            // Most roads go both ways; the wrong way down a one-way street is unlikely, not impossible.
            val against = off > 90
            if (against) off = 180 - off
            if (off > 40) return@near
            val cost = d + off * 0.22f + (if (against && road.oneWay == 1 || !against && road.oneWay == -1) 9f else 0f) +
                (if (road.tunnel) 7f else 0f) + max(0, 7 - road.rank) * 1.6f
            if (road === bestRoad) {
                if (cost < best) {
                    best = cost
                    bestE = e
                    bestN = n
                    direction = if (against) (course + 180) % 360 else course
                }
            } else if (cost < best) {
                second = best
                best = cost
                bestE = e
                bestN = n
                bestRoad = road
                direction = if (against) (course + 180) % 360 else course
            } else {
                second = min(second, cost)
            }
        }
        val road = bestRoad ?: return false
        if (best > REACH_M) return false
        val half = road.halfWidthM
        out.east = bestE
        out.north = bestN
        out.course = direction
        out.side = -(bestE * RidePath.north(direction) - bestN * RidePath.east(direction))
        // On the asphalt, and on the right side of a road that goes both ways.
        val left = leftHand ?: isLeftHand(Mercator.lat(y), Mercator.lng(x)).also { leftHand = it }
        when {
            road.oneWay != 0 || road.rank < 7 -> {
                out.from = -half * 0.6f
                out.to = half * 0.6f
            }
            left -> {
                out.from = -half * 0.72f
                out.to = -half * 0.30f
            }
            else -> {
                out.from = half * 0.30f
                out.to = half * 0.72f
            }
        }
        // Two roads side by side and no telling which: better not to pretend.
        out.sure = ((second - best) / 5f).coerceIn(0.25f, 1f)
        return true
    }

    /** The name of the road at a place, or its number. */
    fun nameAt(x: Double, y: Double, heading: Float): String? {
        val grid = grids[TileId.at(x, y, TileId.MAX_Z)] ?: return null
        val metres = Mercator.metres(y)
        var best = 24.0
        var found: RoadLines.Name? = null
        for (name in grid.lines.names) {
            val p = name.points
            for (i in 0 until p.size - 2 step 2) {
                val ax = (p[i] - x) * metres
                val ay = (y - p[i + 1]) * metres
                if (abs(ax) > 3000 || abs(ay) > 3000) continue
                val dx = (p[i + 2] - p[i]) * metres
                val dy = (p[i + 1] - p[i + 3]) * metres
                val l2 = dx * dx + dy * dy
                if (l2 < 1e-4) continue
                val t = (-(ax * dx + ay * dy) / l2).coerceIn(0.0, 1.0)
                var off = abs(RidePath.turn(RidePath.heading(dx, -dy), heading))
                if (off > 90) off = 180 - off
                val d = hypot(ax + dx * t, ay + dy * t) + off * 0.25 + max(0, 7 - name.rank) * 1.5
                if (d < best) {
                    best = d
                    found = name
                }
            }
        }
        return found?.let { it.name ?: it.ref }
    }

    companion object {
        private const val REACH_M = 22f

        /** Where people ride on the left, in rough boxes: south, west, north, east. */
        private val LEFT = listOf(
            doubleArrayOf(5.5, 68.0, 29.0, 92.7), doubleArrayOf(23.5, 61.0, 37.1, 79.0), doubleArrayOf(26.3, 79.0, 31.0, 97.5), // India and its neighbours
            doubleArrayOf(23.9, 92.5, 26.3, 94.3), doubleArrayOf(10.5, 92.2, 13.7, 93.1),
            doubleArrayOf(49.8, -10.8, 61.0, 1.9), // Britain and Ireland
            doubleArrayOf(-11.1, 95.0, 7.4, 141.1), doubleArrayOf(5.6, 97.3, 20.5, 105.6), // Indonesia, Malaysia, Thailand
            doubleArrayOf(24.0, 122.9, 45.6, 146.0), doubleArrayOf(22.1, 113.5, 22.6, 114.5), // Japan, Hong Kong
            doubleArrayOf(-44.0, 112.0, -10.0, 154.0), doubleArrayOf(-12.0, 141.0, -1.0, 156.0), doubleArrayOf(-47.5, 166.0, -34.0, 179.0), // Australia, New Zealand
            doubleArrayOf(-35.0, 16.4, -8.2, 41.0), doubleArrayOf(-8.2, 29.5, 4.3, 41.9), // southern and eastern Africa
            doubleArrayOf(34.5, 32.2, 35.8, 34.7), doubleArrayOf(35.7, 14.1, 36.1, 14.6), // Cyprus, Malta
            doubleArrayOf(17.6, -78.5, 18.6, -76.1), doubleArrayOf(20.9, -79.3, 27.3, -72.7), // Jamaica, Bahamas
            doubleArrayOf(10.0, -62.0, 14.2, -59.4), doubleArrayOf(1.2, -61.4, 8.5, -54.0), // Trinidad and Barbados, Guyana and Suriname
        )

        /** Places inside those boxes where they ride on the right. */
        private val RIGHT = listOf(
            doubleArrayOf(29.4, 60.5, 38.5, 66.2), doubleArrayOf(33.5, 66.2, 38.5, 69.9), doubleArrayOf(29.45, 84.2, 31.0, 97.5), // Afghanistan, Tibet
            doubleArrayOf(9.9, 97.0, 17.0, 98.4), doubleArrayOf(17.95, 101.2, 22.5, 107.7), doubleArrayOf(14.3, 105.5, 18.0, 107.7), // Myanmar, Laos
            doubleArrayOf(10.4, 102.6, 14.3, 107.6), doubleArrayOf(8.4, 104.4, 11.6, 107.0), doubleArrayOf(5.0, 121.8, 7.5, 126.7), // Cambodia, Vietnam, Philippines
            doubleArrayOf(34.3, 125.0, 38.6, 129.6), doubleArrayOf(38.6, 122.9, 45.6, 131.5), doubleArrayOf(42.3, 130.0, 45.6, 139.0), // Korea, China, Russia
            doubleArrayOf(-17.4, 11.6, -4.4, 21.9), doubleArrayOf(-4.5, 28.9, -1.0, 30.8), // Angola, Rwanda and Burundi
            doubleArrayOf(49.8, -2.3, 50.3, 1.9), doubleArrayOf(50.3, 1.5, 51.05, 1.9), // France's coast
        )

        fun isLeftHand(lat: Double, lng: Double): Boolean {
            fun List<DoubleArray>.has() = any { (south, west, north, east) -> lat in south..north && lng in west..east }
            return LEFT.has() && !RIGHT.has()
        }
    }
}
