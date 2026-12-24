package com.audiorouter.world

import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * What stands beside the road: trees, street lamps, the flag at the start. Trees are 1 m tall
 * here and grow to their size on the map. Leaves are small pictures (see [LeafArt]); in their
 * vertices the colour's red and green say which part of the picture, blue how much light
 * gets there.
 */
internal object Props {
    /** The model of one kind of tree; [simple]: for far away, with a tenth of the triangles. */
    fun tree(kind: Int, simple: Boolean): Model = when (kind) {
        TileMesher.CONIFER -> conifer(simple)
        TileMesher.PALM -> palm(simple)
        TileMesher.BUSH -> bush(simple)
        else -> leafy(simple)
    }

    private fun leafy(simple: Boolean) = ModelBuilder().apply {
        val random = Random(4)
        look(0x5B4836)
        if (simple) {
            tube(v(0, 0, -0.02), v(0, 0, 0.45), 0.022f, 4, 0.012f)
        } else {
            tube(listOf(v(0, 0, -0.02), v(0.004, 0.004, 0.18), v(-0.006, 0, 0.42), v(0.008, 0.004, 0.66)), listOf(0.030f, 0.021f, 0.016f, 0.006f), 7, smooth = 2)
            for (k in 0 until 4) {
                val a = 2 * PI * k / 4 + 0.4
                tube(v(0, 0, 0.30 + 0.05 * k), v(0.20 * cos(a), 0.20 * sin(a), 0.52 + 0.06 * k), 0.010f, 5, 0.004f)
            }
        }
        val center = v(0, 0, 0.64)
        cards(if (simple) 10 else 72, random, center, v(0.27, 0.27, 0.29), if (simple) 0.52f else 0.27f, 0f, 0f)
    }.build()

    private fun bush(simple: Boolean) = ModelBuilder().apply {
        cards(if (simple) 5 else 14, Random(9), v(0, 0, 0.30), v(0.36, 0.36, 0.22), if (simple) 0.72f else 0.50f, 0f, 0f)
    }.build()

    /** Leafy squares all over an egg-shaped crown, facing outwards and a little anyhow. */
    private fun ModelBuilder.cards(count: Int, random: Random, center: V, size: V, side: Float, u: Float, w: Float) {
        for (k in 0 until count) {
            // Evenly over the egg (a spiral from top to bottom).
            val z = 1 - 2 * (k + 0.5f) / count
            val r = sqrt(1 - z * z)
            val a = k * 2.39996f
            val out = v(r * cos(a), r * sin(a), z)
            val at = center + v(out.x * size.x, out.y * size.y, out.z * size.z) * (0.62f + 0.38f * random.nextFloat())
            val face = (out + v(random.nextFloat() - 0.5f, random.nextFloat() - 0.5f, random.nextFloat() - 0.2f) * 0.9f).unit()
            val across = face.cross(v(0.1, 0.2, 1)).unit()
            val up = face.cross(across)
            val turn = random.nextFloat() * 6.28f
            val e = across * cos(turn) + up * sin(turn)
            val f = up * cos(turn) - across * sin(turn)
            val half = side * (0.42f + 0.16f * random.nextFloat())
            leaf(at, e * half, f * half, (at - center).unit(), u, w, (0.40f + 0.55f * ((out.z + 1) / 2) + 0.16f * (random.nextFloat() - 0.5f)).coerceIn(0.2f, 1f))
        }
    }

    /** One picture of leaves around [at]; [normal] is that of the whole crown, which looks softer. */
    private fun ModelBuilder.leaf(at: V, right: V, up: V, normal: V, u: Float, w: Float, light: Float) {
        finish = Finish.LEAF
        val corners = listOf(at - right - up, at + right - up, at + right + up, at - right + up)
        val uv = listOf(0f to 0.5f, 0.5f to 0.5f, 0.5f to 0f, 0f to 0f)
        val base = begin()
        corners.forEachIndexed { i, p ->
            val (du, dw) = uv[i]
            color = (((u + du) * 254).toInt() shl 16) or (((w + dw) * 254).toInt() shl 8) or (light * 255).toInt()
            put(p, (normal * 0.8f + (p - at).unit() * 0.35f).unit())
        }
        triangle(base, base + 1, base + 2)
        triangle(base, base + 2, base + 3)
    }

    private fun conifer(simple: Boolean) = ModelBuilder().apply {
        val random = Random(3)
        look(0x4E3B2C)
        tube(v(0, 0, -0.02), v(0, 0, 0.92), 0.022f, if (simple) 4 else 7, 0.003f)
        val layers = if (simple) 4 else 9
        for (l in 0 until layers) {
            val t = l.toFloat() / (layers - 1)
            val z = 0.17f + 0.74f * t
            val reach = 0.235f * (1 - t) + 0.035f
            val around = if (simple) 4 else (8 - 3 * t).toInt()
            for (k in 0 until around) {
                val a = 2 * PI * (k + 0.5 * (l % 2) + 0.25 * random.nextFloat()) / around
                val out = v(cos(a), sin(a), -0.38)
                val side = v(-sin(a), cos(a), 0)
                val wide = reach * if (simple) 0.95f else 0.72f
                leaf(v(0, 0, z) + out * (reach * 0.52f), side * wide, out * (-reach * 0.56f), v(cos(a) * 0.8, sin(a) * 0.8, 0.6), 0.5f, 0f, 0.5f + 0.5f * t)
            }
        }
        leaf(v(0, 0, 0.93), v(0.035, 0, 0), v(0, 0, 0.07), v(0, 0, 1), 0.5f, 0f, 1f)
        leaf(v(0, 0, 0.93), v(0, 0.035, 0), v(0, 0, 0.07), v(0, 0, 1), 0.5f, 0f, 1f)
    }.build()

    private fun palm(simple: Boolean) = ModelBuilder().apply {
        look(0x7A6A55)
        val top = v(0.045, 0, 0.80)
        tube(listOf(v(0, 0, -0.02), v(0.005, 0, 0.27), v(0.022, 0, 0.55), top), listOf(0.022f, 0.016f, 0.0145f, 0.013f), if (simple) 4 else 8, smooth = if (simple) 1 else 3)
        val fronds = if (simple) 6 else 13
        for (k in 0 until fronds) {
            val a = 2 * PI * k / fronds + 0.3 * (k % 3)
            val lift = if (k % 2 == 0) 0.20 else 0.06
            val out = v(cos(a), sin(a), 0)
            val side = v(-sin(a), cos(a), 0) * 0.075f
            // Each one a bent strip: up first, then hanging down.
            val bend = listOf(0.0 to 0.0, 0.13 to lift * 0.75, 0.25 to lift * 0.72, 0.36 to lift * 0.1 - 0.04)
            finish = Finish.LEAF
            val base = begin()
            bend.forEachIndexed { i, (far, high) ->
                val p = top + out * far.toFloat() + v(0, 0, high)
                val t = i / 3f
                for (s in listOf(-1f, 1f)) {
                    color = (((if (s < 0) 0f else 0.5f) * 254).toInt() shl 16) or (((1f - 0.5f * t) * 254).toInt() shl 8) or (200 + 50 * i / 3)
                    put(p + side * s, (v(0, 0, 1) + out * (0.6f * t) + side * (s * 4)).unit())
                }
            }
            for (i in 0 until 3) {
                triangle(base + 2 * i, base + 2 * i + 1, base + 2 * i + 3)
                triangle(base + 2 * i, base + 2 * i + 3, base + 2 * i + 2)
            }
        }
    }.build()

    /** A street lamp, 8 m tall; its arm reaches to x = 1.6 m. */
    fun lamp(): Model = ModelBuilder().apply {
        look(0x6B7076, Finish.METAL)
        tube(v(0, 0, -0.1), v(0, 0, 7.4), 0.085f, 7, 0.05f)
        tube(listOf(v(0, 0, 7.35), v(0.25, 0, 7.85), v(0.8, 0, 8.02), v(1.35, 0, 8.02)), listOf(0.05f, 0.042f, 0.036f, 0.034f), 6, smooth = 3)
        box(v(1.55, 0, 8.03), v(0.34, 0.13, 0.05), bevel = 0.03f)
        look(0xFFE2B0, Finish.LAMP)
        box(v(1.57, 0, 7.975), v(0.27, 0.10, 0.012))
    }.build()

    /** Where the ride began: a flag on a pole ([goal]: the chequered one, where it ended). About 1 m tall, scaled on the map. */
    fun flag(goal: Boolean): Model = ModelBuilder().apply {
        look(0xDDE1E5, Finish.METAL)
        tube(v(0, 0, 0), v(0, 0, 1), 0.014f, 10)
        ellipsoid(v(0, 0, 1.01), v(0.024, 0.024, 0.024), around = 12, rings = 8)
        look(if (goal) 0x202225 else 0x1FA45B, Finish.PLASTIC)
        ellipsoid(v(0, 0, 0.012), v(0.10, 0.10, 0.02), around = 20, rings = 6)
        val columns = 8
        val rows = 5
        fun cloth(c: Int, r: Int): V {
            val x = 0.55f * c / columns
            return v(0.014 + x, 0.030 * sin(c * 0.95) * c / columns, 0.97 - 0.36 * r / rows - 0.02 * sin(c * 0.8))
        }
        for (c in 0 until columns) for (r in 0 until rows) {
            val white = (c + r) % 2 == 0
            look(if (goal) (if (white) 0xF5F6F7 else 0x17181A) else 0x22B566, Finish.FLAG)
            face(cloth(c, r + 1), cloth(c + 1, r + 1), cloth(c + 1, r), cloth(c, r))
        }
    }.build()
}
