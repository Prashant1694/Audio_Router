package com.audiorouter.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/** Shrinks photos before sending (they travel through the free server, so small is good). */
object Photos {
    /** Longest side of a sent photo, in pixels. */
    const val MAX_SIDE = 1600
    /** The server takes files up to 1.5 MB; leave room for encryption. */
    const val MAX_BYTES = 1_400_000

    data class Prepared(val file: File, val width: Int, val height: Int, val bytes: Int)

    /** Reads the picked image, turns it upright, shrinks it and saves it as JPEG into [out]. Null if unreadable. */
    fun prepare(context: Context, uri: Uri, out: File): Prepared? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // Reading only the size always answers null, readable or not; the size is then in [bounds].
        (resolver.openInputStream(uri) ?: return null).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null

        val rotation = runCatching {
            resolver.openInputStream(uri)?.use { stream ->
                when (ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            } ?: 0
        }.getOrDefault(0)

        val scale = minOf(1f, MAX_SIDE.toFloat() / max(decoded.width, decoded.height))
        val matrix = Matrix().apply {
            if (scale < 1f) postScale(scale, scale)
            if (rotation != 0) postRotate(rotation.toFloat())
        }
        val upright = if (scale < 1f || rotation != 0) {
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also { if (it !== decoded) decoded.recycle() }
        } else {
            decoded
        }

        var quality = 82
        var bytes: ByteArray
        var current = onWhite(upright)
        while (true) {
            bytes = ByteArrayOutputStream().use { stream ->
                current.compress(Bitmap.CompressFormat.JPEG, quality, stream)
                stream.toByteArray()
            }
            if (bytes.size <= MAX_BYTES) break
            if (quality > 50) {
                quality -= 12
            } else {
                // Still too big (a huge, detailed photo): make it smaller.
                val smaller = Bitmap.createScaledBitmap(current, (current.width * 0.8f).roundToInt(), (current.height * 0.8f).roundToInt(), true)
                if (smaller !== current) current.recycle()
                current = smaller
            }
        }
        out.parentFile?.mkdirs()
        out.writeBytes(bytes)
        val result = Prepared(out, current.width, current.height, bytes.size)
        current.recycle()
        return result
    }

    /** JPEG has no transparency: see-through parts (of a screenshot or a sticker) would turn black. */
    private fun onWhite(bitmap: Bitmap): Bitmap {
        if (!bitmap.hasAlpha()) return bitmap
        val flat = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        Canvas(flat).apply {
            drawColor(Color.WHITE)
            drawBitmap(bitmap, 0f, 0f, null)
        }
        bitmap.recycle()
        return flat
    }

    /** Decodes [file] at roughly [maxSide] pixels (for a chat bubble). */
    fun thumbnail(file: File, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}
