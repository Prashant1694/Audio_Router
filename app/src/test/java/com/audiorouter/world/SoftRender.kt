package com.audiorouter.world

import java.awt.image.BufferedImage
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** What shines on a model: the sun from [to], the sky from above, the ground's reflection, and [rim]: light around its edges. */
internal class Lamp(val to: V = v(0.35, 0.45, 0.82), val sun: V = v(0.85, 0.85, 0.85), val sky: V = v(0.5, 0.5, 0.5), val ground: V = v(0.14, 0.14, 0.14), val rim: V = v(0, 0, 0))

/** Draws models on the computer without a graphics chip, to look at their shape. [cut]: nothing behind them. */
internal class SoftRender(private val w: Int, private val h: Int, private val lamp: Lamp = Lamp(), cut: Boolean = false) {
    private val image = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
    private val depth = FloatArray(w * h) { Float.MAX_VALUE }
    private val sun = lamp.to.unit()

    init {
        if (!cut) for (y in 0 until h) for (x in 0 until w) image.setRGB(x, y, (0xFF shl 24) or if (y > h * 0.62) 0x8A8D90 else 0xC9D6E2)
    }

    fun draw(model: Model, eye: V, target: V, focal: Float, paint: Int, hidden: Set<Int> = emptySet(), offsetX: Int = 0, width: Int = w) {
        val f = (target - eye).unit()
        val r = f.cross(v(0, 0, 1)).unit()
        val u = r.cross(f)
        val b = model.vertices.duplicate().order(ByteOrder.nativeOrder())
        val n = model.vertexCount
        val s = ModelBuilder.STRIDE
        val sx = FloatArray(n)
        val sy = FloatArray(n)
        val sz = FloatArray(n)
        val rgb = IntArray(n)
        for (i in 0 until n) {
            val p = v(b.getFloat(i * s), b.getFloat(i * s + 4), b.getFloat(i * s + 8))
            val d = p - eye
            sz[i] = d.dot(f)
            sx[i] = offsetX + width / 2 + d.dot(r) / sz[i] * focal * h
            sy[i] = h / 2 - d.dot(u) / sz[i] * focal * h
            rgb[i] = light(b, i * s, p, eye, paint)
        }
        val idx = model.indices.duplicate().order(ByteOrder.nativeOrder()).asIntBuffer()
        for (t in 0 until model.indexCount step 3) {
            val i = idx[t]
            val j = idx[t + 1]
            val k = idx[t + 2]
            if (b.get(i * s + 15).toInt() in hidden) continue
            fill(sx, sy, sz, rgb, i, j, k, offsetX, offsetX + width)
        }
    }

    private fun light(b: ByteBuffer, at: Int, p: V, eye: V, paint: Int): Int {
        var n = v(b.get(at + 12) / 127f, b.get(at + 13) / 127f, b.get(at + 14) / 127f).unit()
        val view = (eye - p).unit()
        if (n.dot(view) < 0) n *= -1f
        val finish = b.get(at + 19).toInt()
        val own = finish == Finish.PAINT || finish == Finish.FABRIC
        val gloss = when (finish) { Finish.PAINT, Finish.GLASS -> 0.9f; Finish.CHROME -> 1f; Finish.METAL -> 0.45f; Finish.PLASTIC -> 0.25f; else -> 0.04f }
        val half = (view + sun).unit()
        val spec = max(0f, n.dot(half)).pow(if (gloss > 0.8f) 90f else 25f) * gloss
        val mirror = n * (2 * n.dot(view)) - view
        val sky = (0.5f + mirror.z * 0.5f) * gloss * 0.35f
        val direct = max(0f, n.dot(sun))
        val up = n.z * 0.5f + 0.5f
        val edge = (1 - n.dot(view)).coerceIn(0f, 1f).pow(3f)
        val glow = if (finish in Finish.HEADLIGHT..Finish.LAMP) 0.6f else 0f
        var out = 0
        for (c in 0 until 3) {
            val a = (b.get(at + 16 + c).toInt() and 0xFF) / 255f * (if (own) (paint shr (16 - 8 * c) and 0xFF) / 255f else 1f)
            fun V.part() = when (c) { 0 -> x; 1 -> y; else -> z }
            val lit = lamp.sun.part() * direct + lamp.ground.part() * (1 - up) + lamp.sky.part() * up
            val x = (a * (lit + glow) + (spec + sky) * lamp.sun.part() / 0.85f + edge * lamp.rim.part()).coerceIn(0f, 1f)
            out = (out shl 8) or (x * 255).toInt()
        }
        return out
    }

    private fun fill(x: FloatArray, y: FloatArray, z: FloatArray, rgb: IntArray, i: Int, j: Int, k: Int, left: Int, right: Int) {
        if (z[i] < 0.05f || z[j] < 0.05f || z[k] < 0.05f) return
        val area = (x[j] - x[i]) * (y[k] - y[i]) - (x[k] - x[i]) * (y[j] - y[i])
        if (area == 0f) return
        for (py in max(0, min(y[i], min(y[j], y[k])).toInt())..min(h - 1, max(y[i], max(y[j], y[k])).toInt() + 1)) {
            for (px in max(left, min(x[i], min(x[j], x[k])).toInt())..min(right - 1, max(x[i], max(x[j], x[k])).toInt() + 1)) {
                val a = ((x[j] - px) * (y[k] - py) - (x[k] - px) * (y[j] - py)) / area
                val b = ((x[k] - px) * (y[i] - py) - (x[i] - px) * (y[k] - py)) / area
                val c = 1 - a - b
                if (a < 0 || b < 0 || c < 0) continue
                val d = a * z[i] + b * z[j] + c * z[k]
                if (d >= depth[py * w + px]) continue
                depth[py * w + px] = d
                var out = 0
                for (s in intArrayOf(16, 8, 0)) {
                    val v = a * (rgb[i] shr s and 0xFF) + b * (rgb[j] shr s and 0xFF) + c * (rgb[k] shr s and 0xFF)
                    out = (out shl 8) or v.toInt().coerceIn(0, 255)
                }
                image.setRGB(px, py, (0xFF shl 24) or out)
            }
        }
    }

    fun save(file: File) {
        file.parentFile?.mkdirs()
        ImageIO.write(image, "png", file)
    }

    /** The picture [k] times smaller, with smooth edges: red, green, blue and alpha in one number per pixel. */
    fun smaller(k: Int): IntArray = IntArray((w / k) * (h / k)) { i ->
        val x0 = i % (w / k) * k
        val y0 = i / (w / k) * k
        val sum = IntArray(4)
        for (y in y0 until y0 + k) for (x in x0 until x0 + k) {
            val c = image.getRGB(x, y)
            if (c ushr 24 == 0) continue
            sum[0] += c shr 16 and 255
            sum[1] += c shr 8 and 255
            sum[2] += c and 255
            sum[3]++
        }
        val n = max(sum[3], 1)
        (sum[3] * 255 / (k * k) shl 24) or (sum[0] / n shl 16) or (sum[1] / n shl 8) or sum[2] / n
    }
}
