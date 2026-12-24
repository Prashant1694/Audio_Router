package com.audiorouter.media

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Real pictures through [Photos.prepare]. (No photo could be sent once: its first check always failed.) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class PhotosTest {
    private val app = RuntimeEnvironment.getApplication()

    /** Red on the left, blue on the right; see-through if there's no [ground]. */
    private fun picture(width: Int, height: Int, format: Bitmap.CompressFormat, ground: Int? = Color.GREEN): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            if (ground != null) drawColor(ground)
            drawRect(0f, 0f, width / 4f, height.toFloat(), Paint().apply { color = Color.RED })
            drawRect(width * 0.75f, 0f, width.toFloat(), height.toFloat(), Paint().apply { color = Color.BLUE })
        }
        return ByteArrayOutputStream().also { bitmap.compress(format, 90, it) }.toByteArray()
    }

    private fun prepare(file: ByteArray): Photos.Prepared? {
        val uri = Uri.parse("content://media/picked/${file.contentHashCode()}")
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(file) }
        return Photos.prepare(app, uri, File(app.cacheDir, "out/photo.jpg"))
    }

    /** The colour in the middle of the [part]th quarter (0 to 3) from the left, or from the top. */
    private fun colour(p: Photos.Prepared, part: Int, down: Boolean = false): Int {
        val made = BitmapFactory.decodeFile(p.file.path)
        assertEquals(p.width, made.width)
        assertEquals(p.height, made.height)
        val along = (part + 0.5f) / 4f
        return if (down) made.getPixel(made.width / 2, (made.height * along).toInt()) else made.getPixel((made.width * along).toInt(), made.height / 2)
    }

    private fun assertClose(expected: Int, actual: Int) {
        val off = listOf(Color.red(expected) - Color.red(actual), Color.green(expected) - Color.green(actual), Color.blue(expected) - Color.blue(actual))
        assertTrue("expected ${Integer.toHexString(expected)}, was ${Integer.toHexString(actual)}", off.all { it in -40..40 })
    }

    @Test
    fun aBigPhotoIsMadeSmaller() {
        val p = prepare(picture(4000, 3000, Bitmap.CompressFormat.JPEG))
        assertNotNull(p)
        assertEquals(1600, p!!.width)
        assertEquals(1200, p.height)
        assertEquals(p.file.length(), p.bytes.toLong())
        assertTrue(p.bytes in 1..Photos.MAX_BYTES)
        assertClose(Color.RED, colour(p, 0))
        assertClose(Color.GREEN, colour(p, 1))
        assertClose(Color.BLUE, colour(p, 3))
    }

    @Test
    fun aSmallOneKeepsItsSize() {
        val p = prepare(picture(320, 200, Bitmap.CompressFormat.PNG))!!
        assertEquals(320, p.width)
        assertEquals(200, p.height)
    }

    @Test
    fun aPhotoTakenSidewaysStandsUpright() {
        val p = prepare(turned(picture(800, 600, Bitmap.CompressFormat.JPEG)))!!
        assertEquals(600, p.width)
        assertEquals(800, p.height)
        // Turned a quarter clockwise, its left side is at the top.
        assertClose(Color.RED, colour(p, 0, down = true))
        assertClose(Color.BLUE, colour(p, 3, down = true))
    }

    @Test
    fun seeThroughPartsBecomeWhite() {
        val p = prepare(picture(400, 300, Bitmap.CompressFormat.PNG, ground = null))!!
        assertClose(Color.WHITE, colour(p, 1))
        assertClose(Color.RED, colour(p, 0))
    }

    @Test
    fun somethingElseIsTurnedDown() {
        assertNull(prepare("not a picture".toByteArray()))
        assertNull(prepare(ByteArray(0)))
        assertFalse(File(app.cacheDir, "out/photo.jpg").exists())
    }

    /** [jpeg] with the note that cameras add when the phone is held upright ("turn it a quarter clockwise"). */
    private fun turned(jpeg: ByteArray): ByteArray {
        val note = "Exif".toByteArray() + byteArrayOf(0, 0) +
            "MM".toByteArray() + byteArrayOf(0, 42, 0, 0, 0, 8) + // what follows starts at byte 8
            byteArrayOf(0, 1) + // one entry:
            byteArrayOf(0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, 6, 0, 0) + // orientation, a number, just one: 6
            byteArrayOf(0, 0, 0, 0)
        val size = note.size + 2
        return jpeg.copyOf(2) + byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (size shr 8).toByte(), size.toByte()) + note + jpeg.copyOfRange(2, jpeg.size)
    }
}
