package com.audiorouter.stickers

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** The rider's colours. */
internal object Ink {
    const val SHELL = 0xFFFF5B3F.toInt()
    const val SHELL_LIGHT = 0xFFFF9466.toInt()
    const val SHELL_DARK = 0xFFD63A2B.toInt()
    const val CREAM = 0xFFFFF3E2.toInt()
    const val LINE = 0xFF20243F.toInt()
    const val VISOR = 0xFF1B2040.toInt()
    const val VISOR_LIGHT = 0xFF3B4680.toInt()
    const val EYE = 0xFFF3FCFF.toInt()
    const val JACKET = 0xFF3B4688.toInt()
    const val JACKET_DARK = 0xFF2A3266.toInt()
    const val GLOVE = 0xFF2F3769.toInt()
    const val GLOVE_LIGHT = 0xFF55619F.toInt()
    const val PINK = 0xFFFF7FA0.toInt()
    const val RED = 0xFFFF3355.toInt()
    const val BLUE = 0xFF3FA9FF.toInt()
    const val GREEN = 0xFF1FC27A.toInt()
    const val YELLOW = 0xFFFFC933.toInt()
    const val VIOLET = 0xFF7B5CFF.toInt()
}

/** A pencil box over a canvas, in the units the canvas is scaled to. */
internal class Pen(val c: Canvas) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    fun at(x: Float, y: Float, scale: Float = 1f, turn: Float = 0f, mirrored: Boolean = false, draw: Pen.() -> Unit) {
        c.save()
        c.translate(x, y)
        c.rotate(turn)
        c.scale(if (mirrored) -scale else scale, scale)
        draw()
        c.restore()
    }

    fun shape(color: Int, build: Path.() -> Unit) = shape(color, Path().apply(build))

    fun shape(color: Int, path: Path) {
        fill.shader = null
        fill.color = color
        c.drawPath(path, fill)
    }

    fun shape(shader: Shader, path: Path) {
        fill.color = Color.BLACK
        fill.shader = shader
        c.drawPath(path, fill)
        fill.shader = null
    }

    fun line(color: Int, width: Float, build: Path.() -> Unit) = line(color, width, Path().apply(build))

    fun line(color: Int, width: Float, path: Path) {
        line.color = color
        line.strokeWidth = width
        c.drawPath(path, line)
    }

    fun oval(color: Int, x: Float, y: Float, rx: Float, ry: Float = rx) {
        fill.shader = null
        fill.color = color
        c.drawOval(x - rx, y - ry, x + rx, y + ry, fill)
    }

    fun ring(color: Int, width: Float, x: Float, y: Float, r: Float) {
        line.color = color
        line.strokeWidth = width
        c.drawCircle(x, y, r, line)
    }

    fun box(color: Int, l: Float, t: Float, r: Float, b: Float, round: Float) {
        fill.shader = null
        fill.color = color
        c.drawRoundRect(l, t, r, b, round, round, fill)
    }

    fun box(shader: Shader, l: Float, t: Float, r: Float, b: Float, round: Float) = shape(shader, Path().apply { addRoundRect(l, t, r, b, round, round, Path.Direction.CW) })

    /** Only inside [path]. */
    fun inside(path: Path, draw: Pen.() -> Unit) {
        c.save()
        c.clipPath(path)
        draw()
        c.restore()
    }

    fun soft(color: Int, blur: Float, path: Path) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = color
        p.maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
        c.drawPath(path, p)
    }

    /** Big round letters, white around them, a dark edge outside that. */
    fun words(text: String, x: Float, y: Float, size: Float, color: Int, turn: Float = -5f, most: Float = 470f) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            fontVariationSettings = "'wght' 900"
            textSize = size
            textAlign = Paint.Align.CENTER
            letterSpacing = -0.01f
        }
        val width = p.measureText(text)
        if (width > most) p.textSize = size * most / width
        c.save()
        c.translate(x, y)
        c.rotate(turn)
        p.strokeJoin = Paint.Join.ROUND
        p.style = Paint.Style.STROKE
        p.color = Color.WHITE
        p.strokeWidth = size * 0.3f
        c.drawText(text, 0f, 0f, p)
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f, -size * 0.75f, 0f, size * 0.1f, mix(color, Color.WHITE, 0.16f), mix(color, Color.BLACK, 0.12f), Shader.TileMode.CLAMP)
        c.drawText(text, 0f, 0f, p)
        c.restore()
    }
}

internal fun mix(a: Int, b: Int, t: Float): Int = Color.argb(
    (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t).toInt(),
    (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
    (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
    (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
)

internal fun Int.faint(alpha: Float): Int = (this and 0xFFFFFF) or ((alpha * 255).toInt().coerceIn(0, 255) shl 24)

internal fun down(y0: Float, y1: Float, vararg colors: Int) = LinearGradient(0f, y0, 0f, y1, colors, null, Shader.TileMode.CLAMP)

internal fun glow(x: Float, y: Float, r: Float, vararg colors: Int) = RadialGradient(x, y, r, colors, null, Shader.TileMode.CLAMP)

internal fun Path.pie(cx: Float, cy: Float, r: Float, from: Float, sweep: Float) = arcTo(RectF(cx - r, cy - r, cx + r, cy + r), from, sweep, true)

internal fun heart(cx: Float, cy: Float, s: Float) = Path().apply {
    moveTo(cx, cy + s * 0.9f)
    cubicTo(cx - s * 1.5f, cy - s * 0.1f, cx - s * 0.95f, cy - s * 1.15f, cx, cy - s * 0.35f)
    cubicTo(cx + s * 0.95f, cy - s * 1.15f, cx + s * 1.5f, cy - s * 0.1f, cx, cy + s * 0.9f)
    close()
}

internal fun star(cx: Float, cy: Float, r: Float, inner: Float = 0.5f, points: Int = 5, turn: Float = -90f) = Path().apply {
    for (i in 0 until points * 2) {
        val a = (turn + i * 180f / points) / 180 * PI
        val d = if (i % 2 == 0) r else r * inner
        val x = cx + (cos(a) * d).toFloat()
        val y = cy + (sin(a) * d).toFloat()
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

/** A drawing on nothing, cut out of white paper: [edge] pixels of white around it and a soft shadow. */
internal fun cutOut(side: Int, edge: Float = 11f, draw: Pen.() -> Unit): Bitmap {
    val drawing = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
    Canvas(drawing).apply { scale(side / 512f, side / 512f) }.let { Pen(it).draw() }
    val solid = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
    // (Half-clear parts count in full, else the paper would be thin under them.)
    val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN) }
    Canvas(solid).apply {
        val r = edge * side / 512f
        for (ringPart in listOf(1f, 0.55f)) {
            for (i in 0 until 48) {
                val a = i / 48.0 * 2 * PI
                drawBitmap(drawing, (cos(a) * r * ringPart).toFloat(), (sin(a) * r * ringPart).toFloat(), white)
            }
        }
        drawBitmap(drawing, 0f, 0f, white)
    }
    val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
    Canvas(out).apply {
        val k = side / 512f
        val offset = IntArray(2)
        val blur = Paint().apply { maskFilter = BlurMaskFilter(5f * k, BlurMaskFilter.Blur.NORMAL) }
        val shadow = solid.extractAlpha(blur, offset)
        drawBitmap(shadow, offset[0].toFloat(), offset[1] + 3f * k, Paint().apply { color = 0x3A101530 })
        drawBitmap(solid, 0f, 0f, null)
        drawBitmap(drawing, 0f, 0f, null)
    }
    // The shadow in few steps of clearness: nobody sees it, and the file is much smaller.
    val pixels = IntArray(side * side).also { out.getPixels(it, 0, side, 0, 0, side, side) }
    for (i in pixels.indices) {
        val alpha = pixels[i] ushr 24
        if (alpha in 1..0x3C) pixels[i] = (pixels[i] and 0xFFFFFF) or ((alpha / 10 * 10) shl 24)
    }
    out.setPixels(pixels, 0, side, 0, 0, side, side)
    return out
}
