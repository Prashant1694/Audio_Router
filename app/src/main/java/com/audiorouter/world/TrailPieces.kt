package com.audiorouter.world

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.hypot
import kotlin.math.max

/**
 * A ridden line on the graphics chip, in pieces, so a growing line only sends its end again.
 * From far away it's drawn with fewer points: nobody sees the difference, and it stays smooth.
 */
internal class TrailPieces(private val strip: GpuBuffer) {
    /** The line with points at least [apart] metres from each other. */
    private class Level(val apart: Double) {
        val picked = IntList(256)
        /** The end of the line, if it isn't among the picked. */
        var end = -1
        val pieces = ArrayList<Piece>()
        /** Points of the path from here on aren't in it yet. */
        var stale = 0

        val size: Int get() = picked.size + if (end >= 0) 1 else 0
        operator fun get(k: Int) = if (k < picked.size) picked[k] else end
    }

    private class Piece(val x: Double, val y: Double, val metres: Double, val array: Int, val buffer: Int, val from: Double, val box: DoubleArray) {
        var points = 0

        fun delete() {
            GLES30.glDeleteVertexArrays(1, intArrayOf(array), 0)
            GLES30.glDeleteBuffers(1, intArrayOf(buffer), 0)
        }
    }

    private val levels = doubleArrayOf(0.0, 12.0, 70.0, 420.0, 2500.0).map(::Level)
    private var current = levels[0]

    /** Brings the pieces in line with [path] for this camera. */
    fun update(path: RidePath, c: Camera) {
        if (path.changedFrom < path.size) {
            for (l in levels) l.stale = minOf(l.stale, path.changedFrom)
            path.drawn()
        }
        val pixel = c.distance * c.pixel
        current = levels.last { it.apart <= max(0.0, pixel * 2.5 - 3) || it.apart == 0.0 }
        build(current, path)
    }

    private fun build(l: Level, path: RidePath) {
        if (l.stale >= path.size) return
        l.end = -1
        var keep = l.picked.size
        while (keep > 0 && l.picked[keep - 1] >= l.stale) keep--
        l.picked.cut(keep)
        var last = if (keep == 0) -1.0 else path.along[l.picked[keep - 1]]
        for (i in (if (keep == 0) 0 else l.picked[keep - 1] + 1) until path.size) {
            if (last < 0 || path.along[i] - last >= l.apart) {
                l.picked.add(i)
                last = path.along[i]
            }
        }
        if (l.picked[l.picked.size - 1] != path.size - 1) l.end = path.size - 1
        l.stale = path.size

        // The corner at the last point kept looks different now, too.
        val from = max(0, keep - 2) / STEP
        while (l.pieces.size > from) l.pieces.removeAt(l.pieces.size - 1).delete()
        var at = from * STEP
        while (at < l.size - 1) {
            l.pieces += piece(l, path, at, minOf(at + STEP, l.size - 1))
            at += STEP
        }
    }

    private fun piece(l: Level, path: RidePath, from: Int, to: Int): Piece {
        val x0 = path.x[l[from]]
        val y0 = path.y[l[from]]
        val metres = Mercator.metres(y0)
        val n = to - from + 1
        val out = ByteBuffer.allocateDirect(n * 2 * STRIDE).order(ByteOrder.nativeOrder())
        val box = doubleArrayOf(1.0, 1.0, 0.0, 0.0)
        fun east(k: Int) = (path.x[l[k]] - x0) * metres
        fun north(k: Int) = (y0 - path.y[l[k]]) * metres
        for (k in from..to) {
            val e = east(k)
            val nn = north(k)
            // Across the line, longer in corners so it keeps its width.
            var ae = e - east(max(0, k - 1))
            var an = nn - north(max(0, k - 1))
            var be = east(minOf(l.size - 1, k + 1)) - e
            var bn = north(minOf(l.size - 1, k + 1)) - nn
            val la = hypot(ae, an)
            val lb = hypot(be, bn)
            if (la > 1e-6) {
                ae /= la
                an /= la
            }
            if (lb > 1e-6) {
                be /= lb
                bn /= lb
            }
            var me = ae + be
            var mn = an + bn
            val lm = hypot(me, mn)
            if (lm < 0.2) {
                me = if (la > 1e-6) ae else be
                mn = if (la > 1e-6) an else bn
            } else {
                me /= lm
                mn /= lm
            }
            val stretch = if (la > 1e-6 && lb > 1e-6) 1 / max(me * ae + mn * an, 0.55) else 1.0
            val speed = (path.pace[l[k]] * 5).toInt().coerceIn(0, 255).toByte()
            val along = path.along[l[k]].toFloat()
            for (side in intArrayOf(1, -1)) {
                out.putFloat(e.toFloat()).putFloat(nn.toFloat())
                out.put((-mn * stretch * side * 63).toInt().coerceIn(-127, 127).toByte())
                out.put((me * stretch * side * 63).toInt().coerceIn(-127, 127).toByte())
                out.put(side.toByte()).put(speed)
                out.putFloat(along)
            }
            val px = path.x[l[k]]
            val py = path.y[l[k]]
            if (px < box[0]) box[0] = px
            if (py < box[1]) box[1] = py
            if (px > box[2]) box[2] = px
            if (py > box[3]) box[3] = py
        }
        out.flip()
        return buffers(x0, y0, metres, path.along[l[from]], box).also {
            it.points = n
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, it.buffer)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, out.remaining(), out, GLES30.GL_STATIC_DRAW)
        }
    }

    private var tip: Piece? = null

    /** From the end of the line to a bike that has already rolled on ([x], [y] on the world map). */
    fun drawTip(program: Program, c: Camera, path: RidePath, x: Double, y: Double, height: Float) {
        val x0 = path.x[path.size - 1]
        val y0 = path.y[path.size - 1]
        val e = (x - x0) * c.metres
        val n = (y0 - y) * c.metres
        val l = hypot(e, n)
        if (l < 0.05 || l > 80) return
        val out = ByteBuffer.allocateDirect(4 * STRIDE).order(ByteOrder.nativeOrder())
        val along = path.length.toFloat()
        for (k in 0..1) for (side in intArrayOf(1, -1)) {
            out.putFloat((e * k).toFloat()).putFloat((n * k).toFloat())
            out.put((-n / l * side * 63).toInt().toByte()).put((e / l * side * 63).toInt().toByte()).put(side.toByte())
            out.put((path.pace[path.size - 1] * 5).toInt().coerceIn(0, 255).toByte())
            out.putFloat(along + (l * k).toFloat())
        }
        out.flip()
        val p = tip ?: buffers(0.0, 0.0, 1.0, 0.0, doubleArrayOf(0.0, 0.0, 0.0, 0.0)).also { tip = it }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, p.buffer)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, out.remaining(), out, GLES30.GL_STREAM_DRAW)
        program.set("uFrom", c.east(x0), c.north(y0), 1f, height)
        program.set("uTo2", 1e8f)
        GLES30.glBindVertexArray(p.array)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, 6, GLES30.GL_UNSIGNED_SHORT, 0)
    }

    private fun buffers(x: Double, y: Double, metres: Double, from: Double, box: DoubleArray): Piece {
        val ids = IntArray(2)
        GLES30.glGenVertexArrays(1, ids, 0)
        GLES30.glGenBuffers(1, ids, 1)
        GLES30.glBindVertexArray(ids[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[1])
        ATTRIBUTES.forEach { GpuMesh.read(it, STRIDE, 0) }
        strip.bindIndices()
        GLES30.glBindVertexArray(0)
        return Piece(x, y, metres, ids[0], ids[1], from, box)
    }

    /** Draws it up to [to] metres from the start, [height] above the ground. [drawn] hears the number of triangles. */
    fun draw(program: Program, c: Camera, to: Double, height: Float, drawn: (Int) -> Unit) {
        val reach = c.distance * 0.05f + 5
        for (p in current.pieces) {
            if (p.from > to) break
            if (!c.sees(c.east(p.box[0]) - reach, c.north(p.box[3]) - reach, c.east(p.box[2]) + reach, c.north(p.box[1]) + reach, 1f)) continue
            program.set("uFrom", c.east(p.x), c.north(p.y), (c.metres / p.metres).toFloat(), height)
            program.set("uTo2", minOf(to, 1e8).toFloat())
            GLES30.glBindVertexArray(p.array)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, (p.points - 1) * 6, GLES30.GL_UNSIGNED_SHORT, 0)
            drawn((p.points - 1) * 2)
        }
    }

    fun delete() {
        for (l in levels) {
            l.pieces.forEach { it.delete() }
            l.pieces.clear()
        }
        tip?.delete()
        tip = null
    }

    companion object {
        private const val STEP = 500
        private const val STRIDE = 16
        private val ATTRIBUTES = listOf(
            Attribute(0, 2, GLES30.GL_FLOAT, 0), Attribute(1, 3, GLES30.GL_BYTE, 8), Attribute(2, 1, GLES30.GL_UNSIGNED_BYTE, 11), Attribute(3, 1, GLES30.GL_FLOAT, 12),
        )

        /** Which corners make the triangles, the same for every piece. */
        fun strip(): ByteBuffer {
            val out = ByteBuffer.allocateDirect(STEP * 12).order(ByteOrder.nativeOrder())
            for (i in 0 until STEP) for (k in intArrayOf(0, 1, 2, 1, 3, 2)) out.putShort((2 * i + k).toShort())
            out.flip()
            return out
        }
    }
}
