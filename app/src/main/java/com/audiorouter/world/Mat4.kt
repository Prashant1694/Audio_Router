package com.audiorouter.world

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** 4 × 4 matrices in the order graphics chips want (column by column). */
internal object Mat4 {
    fun identity() = FloatArray(16) { if (it % 5 == 0) 1f else 0f }

    fun mul(a: FloatArray, b: FloatArray): FloatArray = FloatArray(16) { i ->
        val c = i / 4 * 4
        val r = i % 4
        a[r] * b[c] + a[r + 4] * b[c + 1] + a[r + 8] * b[c + 2] + a[r + 12] * b[c + 3]
    }

    fun perspective(fovYDeg: Float, aspect: Float, near: Float, far: Float): FloatArray {
        val f = 1 / tan(Math.toRadians(fovYDeg / 2.0)).toFloat()
        return FloatArray(16).also {
            it[0] = f / aspect
            it[5] = f
            it[10] = (far + near) / (near - far)
            it[11] = -1f
            it[14] = 2 * far * near / (near - far)
        }
    }

    fun ortho(half: Float, depth: Float): FloatArray = identity().also {
        it[0] = 1 / half
        it[5] = 1 / half
        it[10] = -1 / depth
    }

    /** Looks from [eye] to [at]. [up] must not point the same way. */
    fun look(eye: V, at: V, up: V): FloatArray {
        val f = (at - eye).unit()
        val s = f.cross(up).unit()
        val u = s.cross(f)
        return floatArrayOf(
            s.x, u.x, -f.x, 0f,
            s.y, u.y, -f.y, 0f,
            s.z, u.z, -f.z, 0f,
            -s.dot(eye), -u.dot(eye), f.dot(eye), 1f,
        )
    }

    fun move(x: Float, y: Float, z: Float) = identity().also {
        it[12] = x
        it[13] = y
        it[14] = z
    }

    fun scale(k: Float) = identity().also {
        it[0] = k
        it[5] = k
        it[10] = k
    }

    /** Turns by [deg] around [axis] (against the clock seen from its tip). */
    fun turn(deg: Float, axis: V): FloatArray {
        val a = axis.unit()
        val r = Math.toRadians(deg.toDouble())
        val c = cos(r).toFloat()
        val s = sin(r).toFloat()
        val k = 1 - c
        return floatArrayOf(
            a.x * a.x * k + c, a.y * a.x * k + a.z * s, a.z * a.x * k - a.y * s, 0f,
            a.x * a.y * k - a.z * s, a.y * a.y * k + c, a.z * a.y * k + a.x * s, 0f,
            a.x * a.z * k + a.y * s, a.y * a.z * k - a.x * s, a.z * a.z * k + c, 0f,
            0f, 0f, 0f, 1f,
        )
    }

    /** Turns by [deg] around the line through [at] along [axis]. */
    fun turnAround(at: V, deg: Float, axis: V): FloatArray = mul(move(at.x, at.y, at.z), mul(turn(deg, axis), move(-at.x, -at.y, -at.z)))

    fun apply(m: FloatArray, p: V): V = V(
        m[0] * p.x + m[4] * p.y + m[8] * p.z + m[12], m[1] * p.x + m[5] * p.y + m[9] * p.z + m[13], m[2] * p.x + m[6] * p.y + m[10] * p.z + m[14],
    )

    /** Where [p] ends up on the screen: x and y from -1 to 1, and the distance; null behind the camera. */
    fun project(m: FloatArray, p: V): V? {
        val w = m[3] * p.x + m[7] * p.y + m[11] * p.z + m[15]
        if (w <= 0.01f) return null
        val q = apply(m, p)
        return V(q.x / w, q.y / w, w)
    }

    fun length(x: Float, y: Float, z: Float) = sqrt(x * x + y * y + z * z)

    fun invert(m: FloatArray): FloatArray {
        // Gauss–Jordan, in doubles: far and near differ by a factor of 100,000.
        val a = Array(4) { r -> DoubleArray(8) { c -> if (c < 4) m[c * 4 + r].toDouble() else if (c - 4 == r) 1.0 else 0.0 } }
        for (i in 0 until 4) {
            val best = (i until 4).maxBy { kotlin.math.abs(a[it][i]) }
            val t = a[i]
            a[i] = a[best]
            a[best] = t
            val d = a[i][i].let { if (it == 0.0) 1e-30 else it }
            for (c in 0 until 8) a[i][c] /= d
            for (r in 0 until 4) if (r != i) {
                val k = a[r][i]
                for (c in 0 until 8) a[r][c] -= k * a[i][c]
            }
        }
        return FloatArray(16) { a[it % 4][4 + it / 4].toFloat() }
    }
}
