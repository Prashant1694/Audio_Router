package com.audiorouter.world

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Pictures worked out on the phone, so the app carries no image files for its 3D world. */
internal object Art {
    const val NOISE = 256
    const val LEAVES = 512

    /**
     * Unevenness for every surface, repeating without a seam: red and green are soft clouds,
     * blue is fine grain, alpha is patches with clear edges. Each has its middle at a half.
     */
    fun noise(): ByteArray {
        val channels = listOf(clouds(1, 4, 6), clouds(2, 8, 5), clouds(3, 32, 3), patches(4, 9))
        val out = ByteArray(NOISE * NOISE * 4)
        channels.forEachIndexed { c, values ->
            // Spread evenly: as many dark places as bright ones.
            val sorted = values.copyOf().also { it.sort() }
            val low = sorted[sorted.size / 100]
            val high = sorted[sorted.size * 99 / 100]
            for (i in values.indices) out[i * 4 + c] = ((values[i] - low) / (high - low) * 255).toInt().coerceIn(0, 255).toByte()
        }
        return out
    }

    private fun clouds(seed: Int, cells: Int, octaves: Int): FloatArray {
        val out = FloatArray(NOISE * NOISE)
        var weight = 1f
        var n = cells
        for (o in 0 until octaves) {
            if (n > NOISE / 2) break
            val random = Random(seed * 1000L + o)
            val slopes = FloatArray(n * n * 2)
            for (i in 0 until n * n) {
                val a = random.nextDouble() * 2 * PI
                slopes[2 * i] = cos(a).toFloat()
                slopes[2 * i + 1] = sin(a).toFloat()
            }
            for (y in 0 until NOISE) for (x in 0 until NOISE) {
                val fx = (x + 0.5f) * n / NOISE
                val fy = (y + 0.5f) * n / NOISE
                val ix = floor(fx).toInt()
                val iy = floor(fy).toInt()
                val dx = fx - ix
                val dy = fy - iy
                fun corner(cx: Int, cy: Int): Float {
                    val i = ((iy + cy) % n) * n + (ix + cx) % n
                    return slopes[2 * i] * (dx - cx) + slopes[2 * i + 1] * (dy - cy)
                }
                val u = dx * dx * dx * (dx * (dx * 6 - 15) + 10)
                val v = dy * dy * dy * (dy * (dy * 6 - 15) + 10)
                val top = corner(0, 0) + (corner(1, 0) - corner(0, 0)) * u
                val bottom = corner(0, 1) + (corner(1, 1) - corner(0, 1)) * u
                out[y * NOISE + x] += (top + (bottom - top) * v) * weight
            }
            weight *= 0.55f
            n *= 2
        }
        return out
    }

    private fun patches(seed: Int, cells: Int): FloatArray {
        val random = Random(seed.toLong())
        val px = FloatArray(cells * cells) { random.nextFloat() }
        val py = FloatArray(cells * cells) { random.nextFloat() }
        val tone = FloatArray(cells * cells) { random.nextFloat() }
        return FloatArray(NOISE * NOISE) { i ->
            val fx = (i % NOISE + 0.5f) * cells / NOISE
            val fy = (i / NOISE + 0.5f) * cells / NOISE
            var best = 9f
            var value = 0f
            for (cy in floor(fy).toInt() - 1..floor(fy).toInt() + 1) for (cx in floor(fx).toInt() - 1..floor(fx).toInt() + 1) {
                val k = Math.floorMod(cy, cells) * cells + Math.floorMod(cx, cells)
                val d = hypot(cx + px[k] - fx, cy + py[k] - fy)
                if (d < best) {
                    best = d
                    value = tone[k]
                }
            }
            value - best * 0.25f
        }
    }

    /**
     * Leaves for the trees, a quarter of the picture each: a bunch of leaves (top left), a fir
     * branch hanging from the top (top right), a palm frond growing from the bottom (bottom
     * left). Green is how bright a leaf is, alpha where there is one. The smaller versions keep
     * as much leaf as the big one, or trees would get thin in the distance.
     */
    fun leaves(): List<ByteArray> {
        val canvas = Canvas(LEAVES)
        val half = LEAVES / 2f
        val random = Random(11)

        // A bunch: small leaves on twigs that spread from the middle.
        repeat(420) { k ->
            val a = k * 2.39996f
            // Dense inside, loose at the rim: no crown has a clear edge.
            val r = Math.pow((k + 0.5) / 420, 0.72).toFloat() * 0.96f
            val x = half / 2 + cos(a) * r * half * 0.47f
            val y = half / 2 + sin(a) * r * half * 0.47f
            val turn = a + (random.nextFloat() - 0.5f) * 1.9f
            val long = half * (0.036f + 0.026f * random.nextFloat()) * (1.1f - 0.35f * r)
            canvas.leaf(x, y, turn, long, long * (0.40f + 0.14f * random.nextFloat()), 0.20f + 0.80f * random.nextFloat())
        }

        // A fir branch: twigs to both sides, needles on each.
        val stem = half * 1.5f
        for (k in 0 until 21) {
            val t = k / 20f
            val y = half * (0.02f + 0.90f * t)
            val reach = half * 0.47f * (1 - t * 0.93f) * (0.80f + 0.2f * random.nextFloat())
            for (side in listOf(-1f, 1f)) {
                val dx = side * 0.86f
                val dy = 0.52f
                canvas.line(stem, y, stem + dx * reach, y + dy * reach, half * 0.007f, 0.3f)
                val needles = (reach / (half * 0.017f)).toInt()
                for (n in 0..needles) {
                    val s = n / needles.toFloat().coerceAtLeast(1f)
                    val nx = stem + dx * reach * s
                    val ny = y + dy * reach * s
                    val length = half * (0.052f - 0.022f * s)
                    val light = 0.40f + 0.60f * random.nextFloat()
                    for (w in listOf(-0.75f, 0.75f)) {
                        val a = kotlin.math.atan2(dy, dx) + w * (0.8f + 0.5f * random.nextFloat())
                        canvas.line(nx, ny, nx + cos(a) * length, ny + sin(a) * length, half * 0.0085f, light)
                    }
                }
            }
        }
        canvas.line(stem, 0f, stem, half * 0.95f, half * 0.012f, 0.25f)

        // A palm frond: narrow leaflets on a rib, longest in the middle.
        val rib = half / 2
        for (k in 0 until 46) {
            val t = k / 45f
            val y = half * (1.97f - 0.92f * t)
            val reach = half * 0.46f * sin((0.18 + 0.80 * t) * PI).toFloat().coerceAtLeast(0.12f)
            for (side in listOf(-1f, 1f)) {
                val droop = 0.42f + 0.5f * t + 0.12f * random.nextFloat()
                canvas.leaf(
                    rib + side * reach * 0.5f, y - droop * reach * 0.5f, kotlin.math.atan2(-droop, side), reach * 0.56f, half * 0.0155f, 0.45f + 0.55f * random.nextFloat(),
                )
            }
        }
        canvas.line(rib, half * 2f, rib, half * 1.03f, half * 0.011f, 0.9f)

        val levels = ArrayList<ByteArray>()
        levels += canvas.bytes()
        val solid = share(levels[0], 1f)
        var size = LEAVES
        while (size > 4) {
            size /= 2
            val next = halved(levels.last(), size)
            // The same share of leaf as in the big picture.
            var low = 0.5f
            var high = 6f
            repeat(12) { if (share(next, (low + high) / 2) < solid) low = (low + high) / 2 else high = (low + high) / 2 }
            for (i in 3 until next.size step 4) next[i] = ((next[i].toInt() and 0xFF) * high).toInt().coerceAtMost(255).toByte()
            levels += next
        }
        return levels
    }

    private fun share(bytes: ByteArray, k: Float): Float {
        var n = 0
        for (i in 3 until bytes.size step 4) if ((bytes[i].toInt() and 0xFF) * k > 0.42f * 255) n++
        return n / (bytes.size / 4f)
    }

    private fun halved(from: ByteArray, size: Int): ByteArray {
        val out = ByteArray(size * size * 4)
        for (y in 0 until size) for (x in 0 until size) {
            var alpha = 0
            var tone = 0
            for (k in 0 until 4) {
                val i = ((y * 2 + (k shr 1)) * size * 2 + x * 2 + (k and 1)) * 4
                val a = from[i + 3].toInt() and 0xFF
                alpha += a
                tone += (from[i + 1].toInt() and 0xFF) * (a + 1)
            }
            val i = (y * size + x) * 4
            val g = (tone / (alpha + 4)).toByte()
            out[i] = g
            out[i + 1] = g
            out[i + 2] = g
            out[i + 3] = (alpha / 4).toByte()
        }
        return out
    }

    /** Draws soft-edged shapes; what comes later covers what was there. */
    private class Canvas(private val size: Int) {
        private val tone = FloatArray(size * size) { 0.6f }
        private val alpha = FloatArray(size * size)

        private inline fun area(x0: Float, y0: Float, x1: Float, y1: Float, draw: (px: Float, py: Float, i: Int) -> Unit) {
            for (y in max(0, floor(y0).toInt())..min(size - 1, floor(y1).toInt())) {
                for (x in max(0, floor(x0).toInt())..min(size - 1, floor(x1).toInt())) draw(x + 0.5f, y + 0.5f, y * size + x)
            }
        }

        private fun put(i: Int, cover: Float, light: Float) {
            if (cover <= 0f) return
            val c = min(cover, 1f)
            tone[i] += (light - tone[i]) * c
            alpha[i] = max(alpha[i], c)
        }

        /** A pointed leaf around [x], [y]: [long] and [wide] are half its size. */
        fun leaf(x: Float, y: Float, turn: Float, long: Float, wide: Float, light: Float) {
            val c = cos(turn)
            val s = sin(turn)
            val r = long + 1
            area(x - r, y - r, x + r, y + r) { px, py, i ->
                val u = ((px - x) * c + (py - y) * s) / long
                val w = (-(px - x) * s + (py - y) * c)
                val edge = wide * (1 - u * u) * (1 - 0.25f * u)
                if (abs(u) < 1) {
                    val vein = if (abs(w) < wide * 0.10f) 0.12f else 0f
                    put(i, edge - abs(w) + 0.5f, light * (0.86f + 0.14f * (if (w > 0) 1f else 0f)) + vein)
                }
            }
        }

        fun line(x0: Float, y0: Float, x1: Float, y1: Float, half: Float, light: Float) {
            val dx = x1 - x0
            val dy = y1 - y0
            val l2 = (dx * dx + dy * dy).coerceAtLeast(1e-3f)
            area(min(x0, x1) - half - 1, min(y0, y1) - half - 1, max(x0, x1) + half + 1, max(y0, y1) + half + 1) { px, py, i ->
                val t = (((px - x0) * dx + (py - y0) * dy) / l2).coerceIn(0f, 1f)
                put(i, half * (1.15f - 0.6f * t) - hypot(px - x0 - dx * t, py - y0 - dy * t) + 0.5f, light)
            }
        }

        fun bytes(): ByteArray {
            // Around the leaves their own colour goes on, or they'd get a dark rim.
            repeat(4) {
                val before = tone.copyOf()
                for (y in 1 until size - 1) for (x in 1 until size - 1) {
                    val i = y * size + x
                    if (alpha[i] < 0.05f) tone[i] = (before[i - 1] + before[i + 1] + before[i - size] + before[i + size]) / 4
                }
            }
            return ByteArray(size * size * 4) { i -> ((if (i % 4 == 3) alpha[i / 4] else tone[i / 4]) * 255).toInt().coerceIn(0, 255).toByte() }
        }
    }
}
