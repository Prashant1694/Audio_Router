package com.audiorouter.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import com.audiorouter.R
import com.audiorouter.ride.track.Gpx
import com.audiorouter.ride.track.RideRecord
import com.audiorouter.ride.track.RideReport
import com.audiorouter.ride.track.RideText
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/** A ride as a file for others: a picture with its numbers, or its way for other ride apps. Not for the main thread. */
internal object RideShare {
    private const val W = 1080
    private const val MAP_H = 1040
    private const val H = 1500

    /** The ride as a picture. [map]: what the 3D map shows of it, with the way around [middle] (a part of its height); without one, the outline of the way. */
    fun picture(context: Context, report: RideReport, ride: RideRecord, map: Bitmap?, middle: Float = MIDDLE): Uri {
        val picture = draw(context, report, ride, map, middle)
        val file = file(context, "${fileName(ride)}.jpg")
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        picture.recycle()
        return uri(context, file)
    }

    fun gpx(context: Context, report: RideReport, ride: RideRecord): Uri {
        val file = file(context, "${fileName(ride)}.gpx")
        file.bufferedWriter().use { Gpx.write(ride.title, context.getString(R.string.app_name), report.stats.points, it) }
        return uri(context, file)
    }

    fun intent(context: Context, uri: Uri, title: String, gpx: Boolean): Intent {
        val send = Intent(Intent.ACTION_SEND)
            .setType(if (gpx) "application/gpx+xml" else "image/jpeg")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, title)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newUri(context.contentResolver, title, uri)
        return Intent.createChooser(send, if (gpx) "Save or send the GPX file" else "Share the ride")
    }

    /** What was shared before isn't needed any more. */
    private fun file(context: Context, name: String): File {
        val dir = File(context.cacheDir, "shared")
        dir.mkdirs()
        dir.listFiles().orEmpty().filter { System.currentTimeMillis() - it.lastModified() > 24 * 3600_000L }.forEach { it.delete() }
        return File(dir, name)
    }

    private fun uri(context: Context, file: File) = FileProvider.getUriForFile(context, "${context.packageName}.files", file)

    private fun fileName(ride: RideRecord): String {
        val day = Instant.ofEpochMilli(ride.startedAt).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HHmm", Locale.ROOT))
        return "$day ${ride.title}".map { if (it.isLetterOrDigit() || it in " -_") it else '_' }.joinToString("").take(80).trim()
    }

    internal fun draw(context: Context, report: RideReport, ride: RideRecord, map: Bitmap?, middle: Float = MIDDLE): Bitmap {
        val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val face = runCatching { ResourcesCompat.getFont(context, R.font.plus_jakarta_sans) }.getOrNull() ?: Typeface.DEFAULT_BOLD
        fun text(size: Float, weight: Int, color: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = face
            fontVariationSettings = "'wght' $weight"
            textSize = size
            this.color = color
        }
        val night = 0xFF0D1420.toInt()
        c.drawColor(night)

        if (map != null) {
            val tall = min(map.height, (map.width * MAP_H / W.toFloat()).roundToInt())
            val wide = min(map.width, (tall * W / MAP_H.toFloat()).roundToInt())
            val top = ((map.height * middle).roundToInt() - tall / 2).coerceIn(0, map.height - tall)
            val left = (map.width - wide) / 2
            c.drawBitmap(map, Rect(left, top, left + wide, top + tall), Rect(0, 0, W, MAP_H), Paint(Paint.FILTER_BITMAP_FLAG))
        } else {
            c.drawRect(0f, 0f, W.toFloat(), MAP_H.toFloat(), Paint().apply { shader = LinearGradient(0f, 0f, W.toFloat(), MAP_H.toFloat(), 0xFF243B6B.toInt(), 0xFF6C3FA0.toInt(), Shader.TileMode.CLAMP) })
            outline(c, ride.summary?.shape.orEmpty())
        }
        c.drawRect(0f, 0f, W.toFloat(), 240f, Paint().apply { shader = LinearGradient(0f, 0f, 0f, 240f, 0x8C000000.toInt(), 0, Shader.TileMode.CLAMP) })
        c.drawRect(0f, MAP_H - 260f, W.toFloat(), MAP_H.toFloat(), Paint().apply { shader = LinearGradient(0f, MAP_H - 260f, 0f, MAP_H.toFloat(), 0x000D1420, night, Shader.TileMode.CLAMP) })

        // Whose picture it is, and whose map.
        icon(context, c, 56f, 46f, 64f)
        c.drawText(context.getString(R.string.app_name), 138f, 92f, text(40f, 750, 0xFFFFFFFF.toInt()))
        val soft = 0xB3FFFFFF.toInt()
        val day = Instant.ofEpochMilli(ride.startedAt).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.getDefault()))
        text(34f, 500, 0xE6FFFFFF.toInt()).let { p -> c.drawText(day, W - 56f - p.measureText(day), 90f, p) }
        if (map != null) text(22f, 500, soft).let { p -> c.drawText(CREDIT, W - 56f - p.measureText(CREDIT), MAP_H - 18f, p) }

        // The numbers.
        val title = text(62f, 750, 0xFFFFFFFF.toInt())
        // A long name gets smaller before it's cut off.
        while (title.textSize > 42f && title.measureText(ride.title) > W - 112f) title.textSize -= 2f
        c.drawText(TextUtils.ellipsize(ride.title, title, W - 112f, TextUtils.TruncateAt.END).toString(), 56f, MAP_H + 84f, title)
        val s = report.stats
        val far = RideText.distance(s.distanceM)
        val big = text(150f, 750, 0xFFFFFFFF.toInt())
        val value = far.substringBefore(' ')
        c.drawText(value, 50f, MAP_H + 246f, big)
        c.drawText(far.substringAfter(' '), 62f + big.measureText(value), MAP_H + 246f, text(56f, 600, soft))
        val facts = listOfNotNull(
            RideText.duration(s.totalMs) to "on the way",
            RideText.speed(s.avgMovingMps) to "average",
            s.climbM?.let { RideText.metres(it) to "climbed" } ?: (RideText.speed(s.topMps) to "top speed"),
        )
        val column = (W - 112f) / facts.size
        facts.forEachIndexed { i, (what, name) ->
            c.drawText(what, 56f + column * i, MAP_H + 350f, text(48f, 700, 0xFFFFFFFF.toInt()))
            c.drawText(name, 56f + column * i, MAP_H + 398f, text(32f, 500, soft))
        }
        return out
    }

    /** The app's icon with round corners. Its layers are half as big again as what's to be seen of them. */
    private fun icon(context: Context, c: Canvas, x: Float, y: Float, size: Float) {
        c.save()
        c.translate(x, y)
        c.clipPath(Path().apply { addRoundRect(RectF(0f, 0f, size, size), size * 0.3f, size * 0.3f, Path.Direction.CW) })
        for (layer in intArrayOf(R.drawable.ic_launcher_background, R.drawable.ic_launcher_foreground)) {
            val drawable = ContextCompat.getDrawable(context, layer) ?: continue
            drawable.setBounds((-size / 4).roundToInt(), (-size / 4).roundToInt(), (size * 5 / 4).roundToInt(), (size * 5 / 4).roundToInt())
            drawable.draw(c)
        }
        c.restore()
    }

    private fun outline(c: Canvas, shape: List<Int>) {
        if (shape.size < 4) return
        val box = RectF(190f, 190f, W - 190f, MAP_H - 150f)
        val side = min(box.width(), box.height())
        fun x(i: Int) = box.centerX() + side * (shape[i * 2] / 1000f - 0.5f)
        fun y(i: Int) = box.centerY() + side * (shape[i * 2 + 1] / 1000f - 0.5f)
        val path = Path().apply {
            moveTo(x(0), y(0))
            for (i in 1 until shape.size / 2) lineTo(x(i), y(i))
        }
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 14f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = 0xFFFFFFFF.toInt()
        }
        c.drawPath(path, pen)
        pen.style = Paint.Style.FILL
        for (i in listOf(0, shape.size / 2 - 1)) c.drawCircle(x(i), y(i), 20f, pen)
    }

    private const val CREDIT = "OpenFreeMap © OpenMapTiles, data from OpenStreetMap"
    /** Where the way is on a tall screen: in the middle of the part above the report. */
    private const val MIDDLE = 0.27f
}
