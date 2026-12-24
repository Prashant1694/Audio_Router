package com.audiorouter.stickers

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream

/**
 * Puts still WebP pictures together into one that moves (Android itself only writes still ones):
 * a RIFF file with one ANMF part per frame, each only as big as what changed since the last.
 */
internal object MovingWebP {
    fun write(frames: List<Bitmap>, frameMs: Int, quality: Int): ByteArray {
        val w = frames[0].width
        val h = frames[0].height
        val body = ByteArrayOutputStream()
        fun ByteArrayOutputStream.little(value: Int, bytes: Int) = repeat(bytes) { write(value ushr (8 * it) and 0xFF) }
        fun ByteArrayOutputStream.chunk(name: String, data: ByteArray) {
            write(name.toByteArray(Charsets.US_ASCII))
            little(data.size, 4)
            write(data)
            if (data.size % 2 == 1) write(0)
        }
        fun part(build: ByteArrayOutputStream.() -> Unit) = ByteArrayOutputStream().apply(build).toByteArray()
        body.write("WEBP".toByteArray(Charsets.US_ASCII))
        body.chunk("VP8X", part { write(0x12); little(0, 3); little(w - 1, 3); little(h - 1, 3) })
        body.chunk("ANIM", part { little(0, 4); little(0, 2) })
        frames.forEachIndexed { i, frame ->
            val area = if (i == 0) intArrayOf(0, 0, w, h) else changed(frames[i - 1], frame) ?: intArrayOf(0, 0, 2, 2)
            val (l, t, r, b) = area
            val still = ByteArrayOutputStream().also { Bitmap.createBitmap(frame, l, t, r - l, b - t).compress(Bitmap.CompressFormat.WEBP_LOSSY, quality, it) }.toByteArray()
            val picture = WebP.chunks(still).filter { it.name in setOf("ALPH", "VP8 ", "VP8L") }
            body.chunk(
                "ANMF",
                part {
                    little(l / 2, 3); little(t / 2, 3)
                    little(r - l - 1, 3); little(b - t - 1, 3)
                    little(frameMs, 3)
                    write(2) // It replaces what's there.
                    for (p in picture) chunk(p.name, still.copyOfRange(p.at, p.at + p.size))
                },
            )
        }
        val all = body.toByteArray()
        return part { write("RIFF".toByteArray(Charsets.US_ASCII)); little(all.size, 4); write(all) }
    }

    /** The rectangle (on even pixels) in which [b] differs from [a]. */
    private fun changed(a: Bitmap, b: Bitmap): IntArray? {
        val w = a.width
        val h = a.height
        val pa = IntArray(w * h).also { a.getPixels(it, 0, w, 0, 0, w, h) }
        val pb = IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
        var l = w; var t = h; var r = 0; var bottom = 0
        for (y in 0 until h) for (x in 0 until w) if (pa[y * w + x] != pb[y * w + x]) {
            if (x < l) l = x
            if (x >= r) r = x + 1
            if (y < t) t = y
            if (y >= bottom) bottom = y + 1
        }
        if (r <= l) return null
        l = (l - 2).coerceAtLeast(0) and 1.inv()
        t = (t - 2).coerceAtLeast(0) and 1.inv()
        return intArrayOf(l, t, (r + 2).coerceAtMost(w), (bottom + 2).coerceAtMost(h))
    }
}
