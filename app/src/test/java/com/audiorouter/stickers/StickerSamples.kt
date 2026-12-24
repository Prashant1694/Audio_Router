package com.audiorouter.stickers

import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import org.json.JSONArray
import org.json.JSONObject

/** Stickers like the ones in WhatsApp's folder. */
internal object StickerSamples {
    /** A round face in the colour [hue], 512 pixels like the real ones. */
    fun face(hue: Float, turn: Int = 0): Bitmap = cutOut(512) {
        val colour = Color.HSVToColor(floatArrayOf(hue, 0.55f, 1f))
        at(256f, 256f, 1.6f, turn * 7f) {
            oval(Ink.LINE, 0f, 0f, 118f)
            oval(colour, 0f, 0f, 110f)
            for (s in listOf(-1f, 1f)) oval(Ink.LINE, s * 40f, -18f, 13f, if (turn % 3 == 1) 4f else 20f)
            if (turn % 2 == 0) line(Ink.LINE, 10f) { moveTo(-42f, 34f); quadTo(0f, 78f, 42f, 34f) } else line(Ink.LINE, 10f) { moveTo(-36f, 58f); quadTo(0f, 20f, 36f, 58f) }
        }
    }

    fun webp(picture: Bitmap): ByteArray = ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.WEBP_LOSSY, 70, it) }.toByteArray()

    /** [still] with WhatsApp's note about its pack added at the end of the file. */
    fun tagged(still: ByteArray, pack: String?, by: String?, vararg emojis: String): ByteArray {
        val json = JSONObject().put("sticker-pack-id", "id of $pack").put("android-app-store-link", "https://example.org").put("emojis", JSONArray(emojis.toList()))
        if (pack != null) json.put("sticker-pack-name", pack)
        if (by != null) json.put("sticker-pack-publisher", by)
        val text = json.toString().toByteArray()
        fun little(value: Int, bytes: Int) = ByteArray(bytes) { (value ushr (8 * it)).toByte() }
        val note = byteArrayOf(0x49, 0x49, 0x2A, 0, 8, 0, 0, 0, 1, 0, 0x41, 0x57, 7, 0) + little(text.size, 4) + byteArrayOf(0x16, 0, 0, 0) + text
        val about = StickerFile.read(still)!!
        fun chunk(name: String, data: ByteArray) = name.toByteArray() + little(data.size, 4) + data + ByteArray(data.size and 1)
        val parts = WebP.chunks(still).filter { it.name != "VP8X" }.map { chunk(it.name, still.copyOfRange(it.at, it.at + it.size)) }
        val head = chunk("VP8X", byteArrayOf(0x18, 0, 0, 0) + little(about.width - 1, 3) + little(about.height - 1, 3))
        val body = "WEBP".toByteArray() + head + parts.fold(ByteArray(0)) { a, b -> a + b } + chunk("EXIF", note)
        return "RIFF".toByteArray() + little(body.size, 4) + body
    }
}
