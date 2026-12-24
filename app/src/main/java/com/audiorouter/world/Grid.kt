package com.audiorouter.world

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * A tile as a small picture of [n] × [n] squares, to know what's where: so no tree grows on a
 * road or in a house. Coordinates are the tile's, 0..[extent].
 */
internal class Grid(val n: Int, private val extent: Int) {
    val cells = ByteArray(n * n)
    private var crossings = FloatArray(64)

    /** The square at [x], [y], or [outside] beyond the tile. */
    fun at(x: Float, y: Float, outside: Int): Int {
        val cx = floor(x * n / extent).toInt()
        val cy = floor(y * n / extent).toInt()
        return if (cx in 0 until n && cy in 0 until n) cells[cy * n + cx].toInt() else outside
    }

    /** Fills an area (outline and holes together; what's inside an odd number of rings is in). */
    fun fill(rings: List<IntArray>, value: Int) {
        var top = Int.MAX_VALUE
        var bottom = Int.MIN_VALUE
        for (ring in rings) for (i in 1 until ring.size step 2) {
            top = min(top, ring[i])
            bottom = max(bottom, ring[i])
        }
        val scale = n.toFloat() / extent
        val first = max(0, ceil(top * scale - 0.5f).toInt())
        val last = min(n - 1, floor(bottom * scale - 0.5f).toInt())
        for (row in first..last) {
            val y = (row + 0.5f) / scale
            var count = 0
            for (ring in rings) {
                var j = ring.size - 2
                for (i in ring.indices step 2) {
                    val y1 = ring[j + 1]
                    val y2 = ring[i + 1]
                    if ((y1 <= y) != (y2 <= y)) {
                        if (count == crossings.size) crossings = crossings.copyOf(count * 2)
                        crossings[count++] = ring[j] + (y - y1) / (y2 - y1) * (ring[i] - ring[j])
                    }
                    j = i
                }
            }
            crossings.sort(0, count)
            for (k in 0 until count - 1 step 2) {
                val from = max(0, ceil(crossings[k] * scale - 0.5f).toInt())
                val to = min(n - 1, floor(crossings[k + 1] * scale - 0.5f).toInt())
                if (to >= from) cells.fill(value.toByte(), row * n + from, row * n + to + 1)
            }
        }
    }

    /** Marks every square within [half] of the line through [points]. */
    fun line(points: IntArray, half: Float, value: Int) {
        val scale = n.toFloat() / extent
        val reach = half * scale + 0.35f
        for (i in 2 until points.size step 2) {
            val ax = points[i - 2] * scale - 0.5f
            val ay = points[i - 1] * scale - 0.5f
            val bx = points[i] * scale - 0.5f
            val by = points[i + 1] * scale - 0.5f
            val dx = bx - ax
            val dy = by - ay
            val length2 = (dx * dx + dy * dy).coerceAtLeast(1e-6f)
            for (row in max(0, ceil(min(ay, by) - reach).toInt())..min(n - 1, floor(max(ay, by) + reach).toInt())) {
                for (col in max(0, ceil(min(ax, bx) - reach).toInt())..min(n - 1, floor(max(ax, bx) + reach).toInt())) {
                    val t = (((col - ax) * dx + (row - ay) * dy) / length2).coerceIn(0f, 1f)
                    val ex = ax + dx * t - col
                    val ey = ay + dy * t - row
                    if (ex * ex + ey * ey <= reach * reach) cells[row * n + col] = value.toByte()
                }
            }
        }
    }
}
