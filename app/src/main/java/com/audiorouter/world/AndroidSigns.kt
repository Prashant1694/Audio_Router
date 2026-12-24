package com.audiorouter.world

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.res.ResourcesCompat
import com.audiorouter.R
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil

/** Paints the names on the 3D map with the app's font. [scale]: pixels per dp of the picture. */
internal class AndroidSigns(context: Context) : SignPainter {
    @Volatile
    var scale = context.resources.displayMetrics.density

    private val face: Typeface = runCatching { ResourcesCompat.getFont(context, R.font.plus_jakarta_sans) }.getOrNull() ?: Typeface.DEFAULT_BOLD
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun paint(text: String, style: SignStyle, color: Int): SignPicture = if (style == SignStyle.RIDER) tag(text, color) else name(text, style)

    private fun prepare(sizeDp: Float, weight: Int, spacing: Float = 0f) {
        text.typeface = face
        text.fontVariationSettings = "'wght' $weight"
        text.textSize = sizeDp * scale
        text.letterSpacing = spacing
        text.strokeJoin = Paint.Join.ROUND
    }

    /** White letters with a dark rim: they can be read on any ground. */
    private fun name(name: String, style: SignStyle): SignPicture {
        val sign = SIGNS[style]
        when (style) {
            SignStyle.CITY -> prepare(20f, 800, 0.02f)
            SignStyle.TOWN -> prepare(16.5f, 700, 0.02f)
            SignStyle.VILLAGE -> prepare(14f, 700)
            SignStyle.SUBURB -> prepare(12.5f, 700, 0.03f)
            SignStyle.ROAD -> prepare(11.5f, 700)
            else -> prepare(12.5f, 700)
        }
        val short = TextUtils.ellipsize(name, text, 210 * scale, TextUtils.TruncateAt.END).toString()
        val shown = if (sign != null) "$sign $short" else short
        val rim = 3.2f * scale
        val m = text.fontMetrics
        val w = ceil(text.measureText(shown) + 2 * rim).toInt().coerceIn(1, 1000)
        val h = ceil(m.descent - m.ascent + 2 * rim).toInt().coerceIn(1, 400)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val y = rim - m.ascent
        text.style = Paint.Style.STROKE
        text.strokeWidth = rim
        text.color = Color.argb(165, 8, 14, 22)
        canvas.drawText(shown, rim, y, text)
        text.style = Paint.Style.FILL
        text.color = when (style) {
            SignStyle.ROAD -> Color.rgb(236, 240, 246)
            SignStyle.PEAK -> Color.rgb(226, 214, 190)
            else -> Color.WHITE
        }
        canvas.drawText(shown, rim, y, text)
        return picture(bitmap)
    }

    /** A rider's name on a pill in their colour, with a tip pointing down to the bike. */
    private fun tag(name: String, color: Int): SignPicture {
        prepare(13f, 700)
        val short = TextUtils.ellipsize(name, text, 170 * scale, TextUtils.TruncateAt.END).toString()
        val m = text.fontMetrics
        val side = 11 * scale
        val tip = 7 * scale
        val edge = 1.5f * scale
        val high = m.descent - m.ascent + 8 * scale
        val w = ceil(text.measureText(short) + 2 * side + 2 * edge).toInt().coerceIn(1, 1000)
        val h = ceil(high + tip + 2 * edge).toInt()
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val pill = RectF(edge, edge, w - edge, edge + high)
        val shape = android.graphics.Path().apply {
            addRoundRect(pill, high / 2, high / 2, android.graphics.Path.Direction.CW)
            moveTo(w / 2f - tip * 0.9f, edge + high - 1)
            lineTo(w / 2f, edge + high + tip)
            lineTo(w / 2f + tip * 0.9f, edge + high - 1)
            close()
        }
        shade.style = Paint.Style.FILL
        shade.color = color or (0xFF shl 24)
        canvas.drawPath(shape, shade)
        shade.style = Paint.Style.STROKE
        shade.strokeWidth = edge
        shade.color = Color.argb(235, 255, 255, 255)
        canvas.drawRoundRect(pill, high / 2, high / 2, shade)
        text.style = Paint.Style.FILL
        text.color = if (bright(color)) Color.rgb(20, 24, 32) else Color.WHITE
        canvas.drawText(short, edge + side, edge + 4 * scale - m.ascent, text)
        return picture(bitmap)
    }

    private fun bright(c: Int) = Color.red(c) * 0.30 + Color.green(c) * 0.59 + Color.blue(c) * 0.11 > 175

    private fun picture(bitmap: Bitmap): SignPicture {
        val pixels = ByteBuffer.allocateDirect(bitmap.width * bitmap.height * 4).order(ByteOrder.nativeOrder())
        bitmap.copyPixelsToBuffer(pixels)
        pixels.position(0)
        return SignPicture(bitmap.width, bitmap.height, pixels).also { bitmap.recycle() }
    }

    companion object {
        private val SIGNS = mapOf(
            SignStyle.FUEL to "⛽", SignStyle.HOSPITAL to "🏥", SignStyle.FOOD to "🍽️", SignStyle.STATION to "🚉", SignStyle.SIGHT to "📍", SignStyle.PEAK to "⛰️",
        )
    }
}
