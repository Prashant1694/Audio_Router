package com.audiorouter.world

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/** A point or direction, in metres: x forward (or east), y left (or north), z up. */
internal data class V(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: V) = V(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: V) = V(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Float) = V(x * k, y * k, z * k)
    fun dot(o: V) = x * o.x + y * o.y + z * o.z
    fun cross(o: V) = V(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    val length: Float get() = sqrt(dot(this))
    fun unit(): V = length.let { if (it < 1e-9f) V(0f, 0f, 1f) else this * (1 / it) }
}

internal fun v(x: Number, y: Number, z: Number) = V(x.toFloat(), y.toFloat(), z.toFloat())

/** How a surface takes the light. */
object Finish {
    /** Cloth, rubber, leaves. */
    const val MATTE = 0
    /** Coloured in the rider's own colour, with a clear coat. */
    const val PAINT = 1
    const val PLASTIC = 2
    const val METAL = 3
    const val CHROME = 4
    const val GLASS = 5
    /** Lit from inside when it's on: headlight, tail light, lamp. */
    const val HEADLIGHT = 6
    const val TAILLIGHT = 7
    const val LAMP = 8
    /** The rider's colour on cloth. */
    const val FABRIC = 9
    /** Leaves: the vertex colour is a place in their picture (see [Props]). */
    const val LEAF = 10
    /** Thin cloth: light shines through. */
    const val FLAG = 11
}

/** A finished model: [vertices] of [ModelBuilder.STRIDE] bytes (position, normal and part, colour and finish). */
class Model(val vertices: ByteBuffer, val vertexCount: Int, val indices: ByteBuffer, val indexCount: Int)

/**
 * Builds models from simple bodies (tubes, turned parts, boxes, lofts), so the app needs no
 * model files. [part] tells the renderer what moves together, e.g. a wheel.
 */
internal class ModelBuilder {
    private val vertices = VertexWriter(1 shl 16)
    private val indices = IntList(1 shl 13)
    private var count = 0

    var part = 0
    var color = 0xFFFFFF
    var finish = Finish.MATTE

    /** Mirrors what follows to the other side of the bike (y to -y) as well, if set. */
    var bothSides = false

    fun look(color: Int, finish: Int = Finish.MATTE) {
        this.color = color
        this.finish = finish
    }

    /** For shapes made by hand: the number of the next vertex, then [put] the corners and [triangle]s. */
    fun begin(): Int = count

    fun put(p: V, normal: V) {
        vertex(p, normal)
    }

    fun triangle(a: Int, b: Int, c: Int) = indices.triangle(a, b, c)

    private fun vertex(p: V, n: V): Int {
        vertices.f32(p.x)
        vertices.f32(p.y)
        vertices.f32(p.z)
        vertices.i8((n.x * 127).toInt())
        vertices.i8((n.y * 127).toInt())
        vertices.i8((n.z * 127).toInt())
        vertices.i8(part)
        vertices.i8(color ushr 16)
        vertices.i8(color ushr 8)
        vertices.i8(color)
        vertices.i8(finish)
        return count++
    }

    /**
     * A surface through rows of points, with soft shading. [closed]: each row is a ring. The
     * outside is where u × v points (u along a row, v from row to row), or the other side if [flip].
     */
    fun surface(rows: List<List<V>>, closed: Boolean, flip: Boolean = false) {
        mesh(rows, closed, flip)
        if (bothSides) mesh(rows.map { r -> r.map { it.copy(y = -it.y) } }, closed, !flip)
    }

    private fun mesh(rows: List<List<V>>, closed: Boolean, flip: Boolean) {
        val n = rows[0].size
        val m = rows.size
        val normals = Array(m) { Array(n) { V(0f, 0f, 0f) } }
        val across = if (closed) n else n - 1
        for (r in 0 until m - 1) for (c in 0 until across) {
            val d = (c + 1) % n
            val a = rows[r][c]
            val b = rows[r][d]
            val e = rows[r + 1][c]
            val f = rows[r + 1][d]
            val normal = (f - a).cross(e - b) // as large as the face, so big faces count more
            for ((i, k) in listOf(r to c, r to d, r + 1 to c, r + 1 to d)) normals[i][k] = normals[i][k] + normal
        }
        // Points on top of each other (a pole, a tip) share one normal.
        for (r in 0 until m) {
            if ((1 until n).all { (rows[r][it] - rows[r][0]).length < 1e-5f }) {
                val sum = normals[r].fold(V(0f, 0f, 0f)) { s, v -> s + v }
                for (c in 0 until n) normals[r][c] = sum
            }
        }
        val side = if (flip) -1f else 1f
        val base = count
        for (r in 0 until m) for (c in 0 until n) vertex(rows[r][c], normals[r][c].unit() * side)
        for (r in 0 until m - 1) for (c in 0 until across) {
            val d = (c + 1) % n
            val a = base + r * n + c
            val b = base + r * n + d
            val e = base + (r + 1) * n + c
            val f = base + (r + 1) * n + d
            if (flip) {
                indices.triangle(a, f, b)
                indices.triangle(a, e, f)
            } else {
                indices.triangle(a, b, f)
                indices.triangle(a, f, e)
            }
        }
    }

    /** A flat face; the outside is where its corners run counter-clockwise. */
    fun face(vararg corners: V) {
        fan(corners.toList())
        if (bothSides) fan(corners.map { it.copy(y = -it.y) }.reversed())
    }

    private fun fan(p: List<V>) {
        val n = (p[1] - p[0]).cross(p[2] - p[0]).unit()
        val base = count
        p.forEach { vertex(it, n) }
        for (k in 2 until p.size) indices.triangle(base, base + k - 1, base + k)
    }

    /** One cross-section of a [loft]: an ellipse with half axes [right] and [up]; [square] > 2 makes it boxier. */
    class Section(val center: V, val right: V, val up: V, val square: Float = 2f)

    /** A body through cross-sections, closed at both ends. */
    fun loft(sections: List<Section>, around: Int = 16, smooth: Int = 1) {
        val all = if (smooth <= 1) sections else between(sections, smooth)
        val rows = all.map { s ->
            List(around) { i ->
                val a = 2 * PI * i / around
                val c = cos(a).toFloat()
                val d = sin(a).toFloat()
                val e = 2 / s.square
                s.center + s.right * (sign(c) * abs(c).pow(e)) + s.up * (sign(d) * abs(d).pow(e))
            }
        }
        val axis = all.last().center - all.first().center
        val forward = all.first().right.cross(all.first().up).dot(axis) > 0
        surface(rows, closed = true, flip = !forward)
        end(rows.first(), axis * -1f)
        end(rows.last(), axis)
    }

    /** Closes a ring with a flat face looking towards [out]. */
    private fun end(ring: List<V>, out: V) {
        val n = (ring[1] - ring[0]).cross(ring[ring.size / 2] - ring[0])
        face(*(if (n.dot(out) >= 0) ring else ring.reversed()).toTypedArray())
    }

    private fun between(s: List<Section>, steps: Int): List<Section> {
        val out = ArrayList<Section>()
        for (i in 0 until s.size - 1) for (k in 0 until steps) {
            val t = k.toFloat() / steps
            fun mix(get: (Section) -> V) = curve(get(s[maxOf(0, i - 1)]), get(s[i]), get(s[i + 1]), get(s[minOf(s.size - 1, i + 2)]), t)
            out += Section(mix { it.center }, mix { it.right }, mix { it.up }, s[i].square + (s[i + 1].square - s[i].square) * t)
        }
        out += s.last()
        return out
    }

    /** A round tube along [path] with a radius at every point; [smooth] > 1 bends it softly through them. */
    fun tube(path: List<V>, radii: List<Float>, around: Int = 10, smooth: Int = 1, flatten: Float = 1f) {
        var points = path
        var r = radii
        if (smooth > 1) {
            val p = ArrayList<V>()
            val q = ArrayList<Float>()
            for (i in 0 until path.size - 1) for (k in 0 until smooth) {
                val t = k.toFloat() / smooth
                p += curve(path[maxOf(0, i - 1)], path[i], path[i + 1], path[minOf(path.size - 1, i + 2)], t)
                q += curve(v(radii[maxOf(0, i - 1)], 0, 0), v(radii[i], 0, 0), v(radii[i + 1], 0, 0), v(radii[minOf(path.size - 1, i + 2)], 0, 0), t).x
            }
            p += path.last()
            q += radii.last()
            points = p
            r = q
        }
        // The cross-sections turn as little as possible from one to the next.
        var side = (points[1] - points[0]).let { d -> d.cross(if (abs(d.unit().y) < 0.9f) v(0, 1, 0) else v(1, 0, 0)) }.unit()
        val sections = points.indices.map { i ->
            val d = (points[minOf(points.size - 1, i + 1)] - points[maxOf(0, i - 1)]).unit()
            side = (side - d * side.dot(d)).unit()
            Section(points[i], side * r[i], d.cross(side) * (r[i] * flatten))
        }
        loft(sections, around)
    }

    fun tube(from: V, to: V, radius: Float, around: Int = 8, end: Float = radius) = tube(listOf(from, to), listOf(radius, end), around)

    /**
     * A turned part: [profile] (radius, offset along the axis) rotated around the axle through
     * [center], which points to the left (y). Only from [from] to [to] degrees if given (a mudguard).
     */
    fun turned(center: V, profile: List<Pair<Float, Float>>, around: Int = 32, from: Float = 0f, to: Float = 360f) {
        val whole = to - from >= 359.9f
        val steps = if (whole) around else around + 1
        val rows = profile.map { (r, y) ->
            List(steps) { i ->
                val a = Math.toRadians((from + (to - from) * i / around).toDouble())
                center + v(r * cos(a), y, r * sin(a))
            }
        }
        surface(rows, closed = whole, flip = false)
    }

    /** A box around [center] with half sizes, turned by the axes [forward] and [up]; edges cut by [bevel]. */
    fun box(center: V, half: V, forward: V = v(1, 0, 0), up: V = v(0, 0, 1), bevel: Float = 0f) {
        val f = forward.unit()
        val left = up.cross(f).unit()
        val u = f.cross(left)
        if (bevel > 0) {
            // Boxy cross-sections with a smaller one at each end give soft edges.
            val inner = 1 - bevel / maxOf(half.y, half.z)
            fun section(x: Float, k: Float) = Section(center + f * x, left * (half.y * k), u * (half.z * k), 7f)
            loft(listOf(section(-half.x, inner), section(-half.x + bevel, 1f), section(half.x - bevel, 1f), section(half.x, inner)), around = 20)
            return
        }
        fun c(x: Int, y: Int, z: Int) = center + f * (half.x * x) + left * (half.y * y) + u * (half.z * z)
        face(c(1, -1, -1), c(1, 1, -1), c(1, 1, 1), c(1, -1, 1))
        face(c(-1, 1, -1), c(-1, -1, -1), c(-1, -1, 1), c(-1, 1, 1))
        face(c(1, 1, -1), c(-1, 1, -1), c(-1, 1, 1), c(1, 1, 1))
        face(c(-1, -1, -1), c(1, -1, -1), c(1, -1, 1), c(-1, -1, 1))
        face(c(-1, -1, 1), c(1, -1, 1), c(1, 1, 1), c(-1, 1, 1))
        face(c(-1, 1, -1), c(1, 1, -1), c(1, -1, -1), c(-1, -1, -1))
    }

    /** An egg with half axes [half], turned by [forward] and [up]. */
    fun ellipsoid(center: V, half: V, forward: V = v(1, 0, 0), up: V = v(0, 0, 1), around: Int = 16, rings: Int = 10) {
        val f = forward.unit()
        val left = up.cross(f).unit()
        val u = f.cross(left)
        val rows = List(rings + 1) { r ->
            val a = PI * r / rings
            List(around) { c ->
                val b = 2 * PI * c / around
                center + f * (half.x * sin(a) * cos(b)).toFloat() + left * (half.y * sin(a) * sin(b)).toFloat() + u * (-half.z * cos(a)).toFloat()
            }
        }
        surface(rows, closed = true)
    }

    fun build(): Model {
        val mesh = Mesh.of(vertices, STRIDE, indices)
        return Model(mesh.vertices, mesh.vertexCount, mesh.indices, mesh.indexCount)
    }

    companion object {
        const val STRIDE = 20

        /** A soft curve through [b] and [c] (Catmull–Rom). */
        fun curve(a: V, b: V, c: V, d: V, t: Float): V {
            val t2 = t * t
            val t3 = t2 * t
            return (b * 2f + (c - a) * t + (a * 2f - b * 5f + c * 4f - d) * t2 + (b * 3f - a - c * 3f + d) * t3) * 0.5f
        }

        internal fun FloatArray.toBuffer(): ByteBuffer =
            ByteBuffer.allocateDirect(size * 4).order(ByteOrder.nativeOrder()).also { b ->
                b.asFloatBuffer().put(this)
                b.position(0)
            }
    }
}
