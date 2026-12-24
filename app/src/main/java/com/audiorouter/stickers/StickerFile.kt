package com.audiorouter.stickers

import java.security.MessageDigest
import org.json.JSONObject

/** What a sticker's file says about itself: its kind, size and, if it moves, how long one round takes. */
data class StickerFile(
    val format: Format,
    val width: Int,
    val height: Int,
    /** 0: a still picture. */
    val loopMs: Int,
    /** The pack it belongs to, as WhatsApp and sticker makers note it in the file. */
    val tag: PackTag?,
) {
    enum class Format(val extension: String) { WEBP("webp"), GIF("gif"), PNG("png"), JPEG("jpg") }

    val moving: Boolean get() = loopMs > 0

    companion object {
        /** Reads the start (and, for WebP, the parts) of [bytes]. Null if it isn't a picture that can be a sticker. */
        fun read(bytes: ByteArray): StickerFile? = when {
            bytes.startsWith("RIFF") && bytes.text(8, 4) == "WEBP" -> WebP.read(bytes)
            bytes.startsWith("GIF8") -> Gif.read(bytes)
            bytes.size > 26 && bytes[0] == 0x89.toByte() && bytes.text(1, 3) == "PNG" ->
                sized(Format.PNG, bytes.bigInt(16), bytes.bigInt(20))
            bytes.size > 4 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> StickerFile(Format.JPEG, 0, 0, 0, null)
            else -> null
        }

        internal fun sized(format: Format, width: Int, height: Int, loopMs: Int = 0, tag: PackTag? = null): StickerFile? =
            if (width in 1..MAX_SIDE && height in 1..MAX_SIDE) StickerFile(format, width, height, loopMs, tag) else null

        /** Names a sticker by what's in its file, so the same one is kept only once. */
        fun hash(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).take(16).joinToString("") { "%02x".format(it) }

        private const val MAX_SIDE = 8192
    }
}

/** The pack a sticker belongs to, from the note in its file. */
data class PackTag(val id: String?, val name: String?, val by: String?, val emojis: List<String>) {
    companion object {
        fun from(json: JSONObject): PackTag? {
            fun text(key: String) = json.optString(key).trim().replace(Regex("\\s+"), " ").take(80).ifEmpty { null }
            val emojis = json.optJSONArray("emojis")?.let { list ->
                (0 until list.length()).mapNotNull { i -> list.optString(i).trim().takeIf { it.isNotEmpty() && it.length <= 16 } }
            }.orEmpty().take(5)
            val tag = PackTag(text("sticker-pack-id"), text("sticker-pack-name"), text("sticker-pack-publisher"), emojis)
            return tag.takeIf { it.id != null || it.name != null || it.emojis.isNotEmpty() }
        }
    }
}

/** The parts of a WebP file (a RIFF container): enough to know its size, its frames and its note. */
internal object WebP {
    class Chunk(val name: String, val at: Int, val size: Int)

    fun chunks(b: ByteArray, from: Int = 12, until: Int = b.size): List<Chunk> = buildList {
        var at = from
        while (at + 8 <= until && size < MAX_CHUNKS) {
            val size = b.littleInt(at + 4)
            if (size < 0 || size > until - at - 8) break
            add(Chunk(b.text(at, 4), at + 8, size))
            at += 8 + size + (size and 1)
        }
    }

    fun read(b: ByteArray): StickerFile? {
        val chunks = chunks(b)
        val picture = chunks.firstOrNull() ?: return null
        var width = 0
        var height = 0
        when {
            picture.name == "VP8X" && picture.size >= 10 -> {
                width = 1 + b.little24(picture.at + 4)
                height = 1 + b.little24(picture.at + 7)
            }
            picture.name == "VP8 " && picture.size >= 10 -> {
                width = b.little16(picture.at + 6) and 0x3FFF
                height = b.little16(picture.at + 8) and 0x3FFF
            }
            picture.name == "VP8L" && picture.size >= 5 -> {
                val bits = b.littleInt(picture.at + 1)
                width = 1 + (bits and 0x3FFF)
                height = 1 + ((bits ushr 14) and 0x3FFF)
            }
        }
        val frames = chunks.filter { it.name == "ANMF" && it.size >= 16 }
        val loop = if (frames.size < 2) 0 else frames.sumOf { frameMs(b.little24(it.at + 12)) }
        return StickerFile.sized(StickerFile.Format.WEBP, width, height, loop, chunks.firstOrNull { it.name == "EXIF" }?.let { note(b, it) })
    }

    /** Players show frames meant to take no time at all for a tenth of a second. */
    private fun frameMs(ms: Int) = if (ms <= 10) 100 else ms

    /**
     * WhatsApp's note about the pack: JSON in one field of the file's EXIF part. Sticker makers
     * write that part rather freely, so this looks for the JSON itself.
     */
    private fun note(b: ByteArray, exif: Chunk): PackTag? {
        val text = String(b, exif.at, exif.size.coerceAtMost(MAX_NOTE), Charsets.UTF_8)
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching { JSONObject(text.substring(start, end + 1)) }.getOrNull()?.let(PackTag::from)
    }

    private const val MAX_CHUNKS = 2000
    private const val MAX_NOTE = 64 * 1024
}

/** A GIF's size and how long one round of it takes. */
internal object Gif {
    fun read(b: ByteArray): StickerFile? {
        if (b.size < 14) return null
        val width = b.little16(6)
        val height = b.little16(8)
        var at = 13 + tableSize(b[10].toInt())
        var frames = 0
        var ms = 0
        try {
            while (at < b.size) {
                when (b[at].toInt() and 0xFF) {
                    0x21 -> { // An extension. The one before a frame has how long it stays.
                        if (b[at + 1] == 0xF9.toByte()) {
                            val hundredths = b.little16(at + 4)
                            ms += if (hundredths <= 1) 100 else hundredths * 10
                        }
                        at = skipBlocks(b, at + 2)
                    }
                    0x2C -> {
                        frames++
                        at = skipBlocks(b, at + 10 + tableSize(b[at + 9].toInt()) + 1)
                    }
                    else -> break
                }
            }
        } catch (_: IndexOutOfBoundsException) {
            // Cut off: what's there still counts.
        }
        return StickerFile.sized(StickerFile.Format.GIF, width, height, if (frames > 1) ms.coerceAtLeast(1) else 0)
    }

    private fun tableSize(flags: Int) = if (flags and 0x80 != 0) 3 shl ((flags and 7) + 1) else 0

    private fun skipBlocks(b: ByteArray, from: Int): Int {
        var at = from
        while (b[at].toInt() != 0) at += 1 + (b[at].toInt() and 0xFF)
        return at + 1
    }
}

internal fun ByteArray.startsWith(text: String): Boolean = size >= text.length && text(0, text.length) == text

internal fun ByteArray.text(at: Int, count: Int): String = if (at + count <= size) String(this, at, count, Charsets.ISO_8859_1) else ""

private fun ByteArray.byte(at: Int) = this[at].toInt() and 0xFF

internal fun ByteArray.little16(at: Int): Int = byte(at) or (byte(at + 1) shl 8)

internal fun ByteArray.little24(at: Int): Int = little16(at) or (byte(at + 2) shl 16)

internal fun ByteArray.littleInt(at: Int): Int = little16(at) or (little16(at + 2) shl 16)

private fun ByteArray.bigInt(at: Int): Int = (byte(at) shl 24) or (byte(at + 1) shl 16) or (byte(at + 2) shl 8) or byte(at + 3)
