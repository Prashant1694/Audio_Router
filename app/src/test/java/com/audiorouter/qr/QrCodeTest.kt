package com.audiorouter.qr

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.ResultMetadataType
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.decoder.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Checks the encoder by reading its symbols back with ZXing, an independent decoder. */
class QrCodeTest {
    private val url = "https://audio-router.example.workers.dev/add/ABCD2345"

    @Test
    fun oneCharacterIsVersionOneBoostedToHigh() {
        val qr = QrCode.encode("A")
        assertEquals(21, qr.size)
        assertEquals("1 byte fits version 1 even at HIGH", Decoded("A", Ecc.HIGH), decode(qr))
    }

    @Test
    fun url() {
        val qr = QrCode.encode(url)
        assertEquals("53 bytes at MEDIUM need version 4", 33, qr.size)
        assertEquals(url, decode(qr).text)
    }

    @Test
    fun json() {
        val json = """{"type":"account-transfer","account":"acc_7f3a9c2e41b84d0f","device":"Pixel",""" +
            """"server":"https://audio-router.example.workers.dev","token":"eyJhbGciOiJFZERTQSJ9.""" +
            """eyJzdWIiOiJhY2NfN2YzYTljMmU0MWI4NGQwZiIsImV4cCI6MTc2NjQ4NDYwMH0.c2lnbmF0dXJlLWJ5dGVzLWdvLWhlcmU",""" +
            """"issued":1766484000,"expires":1766484600,"nonce":"Zm9vYmFyYmF6"}"""
        assertEquals(320, json.length)
        val qr = QrCode.encode(json)
        assertEquals("version 13", 69, qr.size)
        assertEquals(json, decode(qr).text)
    }

    @Test
    fun nonAsciiUtf8() {
        val greeting = "नमस्ते दुनिया 🏍️"
        assertEquals(greeting, decode(QrCode.encode(greeting)).text)

        // Capacity counts UTF-8 bytes: 738 four-byte emoji (2952 bytes) just fit, 739 don't.
        val bikes = "🏍".repeat(738)
        val qr = QrCode.encode(bikes, Ecc.LOW)
        assertEquals(177, qr.size)
        assertEquals(bikes, decode(qr).text)
        assertThrows(IllegalArgumentException::class.java) { QrCode.encode("🏍".repeat(739), Ecc.LOW) }
    }

    @Test
    fun everyEccLevel() {
        for (ecc in Ecc.entries) {
            val decoded = decode(QrCode.encode(url, ecc))
            assertEquals(url, decoded.text)
            assertTrue("asked for $ecc, got ${decoded.level}", decoded.level >= ecc)
        }
    }

    @Test
    fun capacityBoundaries() {
        // Byte-mode capacities from the ISO 18004 table: exactly full, then one byte more.
        // Version 10 is the first with a 16-bit character count.
        val cases = listOf(
            Triple(1, Ecc.LOW, 17), Triple(1, Ecc.MEDIUM, 14), Triple(1, Ecc.QUARTILE, 11), Triple(1, Ecc.HIGH, 7),
            Triple(9, Ecc.LOW, 230), Triple(9, Ecc.MEDIUM, 180), Triple(9, Ecc.QUARTILE, 130), Triple(9, Ecc.HIGH, 98),
            Triple(26, Ecc.LOW, 1367), Triple(26, Ecc.MEDIUM, 1059), Triple(26, Ecc.QUARTILE, 751), Triple(26, Ecc.HIGH, 593),
            Triple(40, Ecc.LOW, 2953), Triple(40, Ecc.MEDIUM, 2331), Triple(40, Ecc.QUARTILE, 1663), Triple(40, Ecc.HIGH, 1273),
        )
        for ((version, ecc, capacity) in cases) {
            val full = sample(capacity)
            val qr = QrCode.encode(full, ecc)
            assertEquals("$capacity bytes at $ecc", 17 + 4 * version, qr.size)
            assertEquals(Decoded(full, ecc), decode(qr))

            val over = sample(capacity + 1)
            if (version == 40) {
                assertThrows(IllegalArgumentException::class.java) { QrCode.encode(over, ecc) }
            } else {
                val next = QrCode.encode(over, ecc)
                assertEquals("${capacity + 1} bytes at $ecc", 17 + 4 * (version + 1), next.size)
                assertEquals(over, decode(next).text)
            }
        }
    }

    @Test
    fun everyVersionAndLevelAgreesWithZxingTables() {
        for (version in 1..40) for (ecc in Ecc.entries) {
            val capacity = zxingCapacity(version, ecc)
            val text = sample(capacity)
            val qr = QrCode.encode(text, ecc)
            assertEquals("version $version $ecc", 17 + 4 * version, qr.size)
            assertEquals("version $version $ecc", Decoded(text, ecc), decode(qr))
            if (version < 40) {
                assertEquals("version $version $ecc, 1 byte over", 21 + 4 * version, QrCode.encode(sample(capacity + 1), ecc).size)
            }
        }
    }

    @Test
    fun tooLongTextThrows() {
        assertThrows(IllegalArgumentException::class.java) { QrCode.encode(sample(2954), Ecc.LOW) }
        assertThrows(IllegalArgumentException::class.java) { QrCode.encode(sample(2332)) }
        assertThrows(IllegalArgumentException::class.java) { QrCode.encode(sample(1274), Ecc.HIGH) }
    }

    @Test
    fun formatAndVersionInformation() {
        for (version in listOf(1, 2, 6, 7, 8, 10, 21, 40)) for (ecc in Ecc.entries) {
            val qr = QrCode.encode(sample(zxingCapacity(version, ecc)), ecc)
            val (first, second) = formatInformation(qr)
            assertEquals("version $version $ecc: the two format copies", first, second)
            assertTrue("version $version $ecc: format $first", first in FORMAT_INFORMATION.getValue(ecc))
            assertTrue("dark module", qr[8, qr.size - 8])
            VERSION_INFORMATION[version]?.let { expected ->
                assertEquals("version $version top right", expected, versionInformation(qr, topRight = true))
                assertEquals("version $version bottom left", expected, versionInformation(qr, topRight = false))
            }
        }
    }

    @Test
    fun finderTimingAndAlignmentPatterns() {
        for (version in 1..40) {
            val qr = QrCode.encode(sample(zxingCapacity(version, Ecc.MEDIUM)), Ecc.MEDIUM)
            val s = qr.size
            for ((cx, cy) in listOf(3 to 3, s - 4 to 3, 3 to s - 4)) {  // finders and their light separators
                for (y in maxOf(0, cy - 4)..minOf(s - 1, cy + 4)) for (x in maxOf(0, cx - 4)..minOf(s - 1, cx + 4)) {
                    val ring = maxOf(abs(x - cx), abs(y - cy))
                    assertEquals("version $version finder at ($x, $y)", ring != 2 && ring != 4, qr[x, y])
                }
            }
            for (i in 8..s - 9) {
                assertEquals("version $version horizontal timing", i % 2 == 0, qr[i, 6])
                assertEquals("version $version vertical timing", i % 2 == 0, qr[6, i])
            }
            val centers = Version.getVersionForNumber(version).alignmentPatternCenters
            for (cy in centers) for (cx in centers) {
                if (cx == 6 && cy == 6 || cx == 6 && cy == s - 7 || cx == s - 7 && cy == 6) continue
                for (y in cy - 2..cy + 2) for (x in cx - 2..cx + 2) {
                    val ring = maxOf(abs(x - cx), abs(y - cy))
                    assertEquals("version $version alignment at ($cx, $cy)", ring != 1, qr[x, y])
                }
            }
        }
    }

    @Test
    fun chosenMaskHasTheLowestPenalty() {
        val symbols = listOf("A", url, "नमस्ते दुनिया 🏍️").map { QrCode.encode(it) } +
            listOf(1, 2, 5, 7, 12, 25, 40).flatMap { v -> Ecc.entries.map { QrCode.encode(sample(zxingCapacity(v, it)), it) } }
        for (qr in symbols) {
            val s = qr.size
            val (format, _) = formatInformation(qr)
            val formats = FORMAT_INFORMATION.values.single { format in it }
            val chosen = formats.indexOf(format)
            val function = functionModules((s - 17) / 4)
            val (first, second) = formatCells(s)
            // Rebuild the symbol as it would look with each mask, then score it independently.
            val penalties = (0..7).map { mask ->
                val grid = Array(s) { y ->
                    BooleanArray(s) { x -> qr[x, y] xor (!function[y][x] && maskFlips(chosen, x, y) != maskFlips(mask, x, y)) }
                }
                for (i in 0 until 15) {
                    val bit = formats[mask][i] == '1'
                    grid[first[i].second][first[i].first] = bit
                    grid[second[i].second][second[i].first] = bit
                }
                penalty(grid)
            }
            assertEquals("size $s, penalties $penalties", penalties.indexOf(penalties.min()), chosen)
        }
    }

    private data class Decoded(val text: String, val level: Ecc)

    /** Draws [qr] with a 4-module quiet zone, 3 pixels per module, and reads it back with ZXing. */
    private fun decode(qr: QrMatrix): Decoded {
        val scale = 3
        val side = (qr.size + 8) * scale
        val pixels = ByteArray(side * side) { 0xFF.toByte() }  // white
        for (y in 0 until qr.size) for (x in 0 until qr.size) {
            if (!qr[x, y]) continue
            for (py in (y + 4) * scale until (y + 5) * scale) {
                pixels.fill(0, py * side + (x + 4) * scale, py * side + (x + 5) * scale)
            }
        }
        val hints = mapOf(DecodeHintType.PURE_BARCODE to true, DecodeHintType.CHARACTER_SET to "UTF-8")
        val result = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(GrayImage(side, side, pixels))), hints)
        // Reed–Solomon would hide small mistakes, so the symbol must read without any correction.
        assertEquals("errors ZXing had to correct", 0, result.resultMetadata[ResultMetadataType.ERRORS_CORRECTED])
        val level = result.resultMetadata[ResultMetadataType.ERROR_CORRECTION_LEVEL] as String
        return Decoded(result.text, Ecc.entries.single { it.name.startsWith(level) })
    }

    /** An 8-bit grayscale image for ZXing, one byte per pixel, row by row. */
    private class GrayImage(width: Int, height: Int, private val pixels: ByteArray) : LuminanceSource(width, height) {
        override fun getRow(y: Int, row: ByteArray?): ByteArray {
            val out = if (row != null && row.size >= width) row else ByteArray(width)
            pixels.copyInto(out, 0, y * width, (y + 1) * width)
            return out
        }

        override fun getMatrix() = pixels
    }

    /** Byte-mode capacity of [version] at [ecc], worked out from ZXing's own tables. */
    private fun zxingCapacity(version: Int, ecc: Ecc): Int {
        val v = Version.getVersionForNumber(version)
        val level = ErrorCorrectionLevel.valueOf(ecc.name.take(1))
        val dataCodewords = v.totalCodewords - v.getECBlocksForLevel(level).totalECCodewords
        return (dataCodewords * 8 - 4 - (if (version < 10) 8 else 16)) / 8
    }

    /** [length] bytes of varied printable ASCII. */
    private fun sample(length: Int) = String(CharArray(length) { '!' + it * 37 % 94 })

    /** (x, y) of the two format information copies, most significant bit first. */
    private fun formatCells(size: Int): Pair<List<Pair<Int, Int>>, List<Pair<Int, Int>>> {
        val first = (0..5).map { it to 8 } + listOf(7 to 8, 8 to 8, 8 to 7) + (5 downTo 0).map { 8 to it }
        val second = (size - 1 downTo size - 7).map { 8 to it } + (size - 8 until size).map { it to 8 }
        return first to second
    }

    /** Both copies of the 15 format bits as binary strings, most significant bit first. */
    private fun formatInformation(qr: QrMatrix): Pair<String, String> {
        val (first, second) = formatCells(qr.size)
        fun read(cells: List<Pair<Int, Int>>) = cells.joinToString("") { (x, y) -> if (qr[x, y]) "1" else "0" }
        return read(first) to read(second)
    }

    /** Function modules of [version], [y][x], laid out like ZXing's Version.buildFunctionPattern. */
    private fun functionModules(version: Int): Array<BooleanArray> {
        val s = 17 + 4 * version
        val grid = Array(s) { BooleanArray(s) }
        fun region(left: Int, top: Int, width: Int, height: Int) {
            for (y in top until top + height) for (x in left until left + width) grid[y][x] = true
        }
        region(0, 0, 9, 9)  // finders with separators and format information
        region(s - 8, 0, 8, 9)
        region(0, s - 8, 9, 8)
        region(6, 9, 1, s - 17)  // timing patterns
        region(9, 6, s - 17, 1)
        val centers = Version.getVersionForNumber(version).alignmentPatternCenters
        for (cy in centers) for (cx in centers) {
            if (!(cx == 6 && cy == 6 || cx == 6 && cy == s - 7 || cx == s - 7 && cy == 6)) region(cx - 2, cy - 2, 5, 5)
        }
        if (version >= 7) {
            region(s - 11, 0, 3, 6)  // version information
            region(0, s - 11, 6, 3)
        }
        return grid
    }

    /** ISO 18004 table 10, with i = row ([y]) and j = column ([x]): does [mask] flip this module? */
    private fun maskFlips(mask: Int, x: Int, y: Int): Boolean {
        val i = y
        val j = x
        return when (mask) {
            0 -> (i + j) % 2 == 0
            1 -> i % 2 == 0
            2 -> j % 3 == 0
            3 -> (i + j) % 3 == 0
            4 -> (i / 2 + j / 3) % 2 == 0
            5 -> i * j % 2 + i * j % 3 == 0
            6 -> (i * j % 2 + i * j % 3) % 2 == 0
            else -> ((i + j) % 2 + i * j % 3) % 2 == 0
        }
    }

    /**
     * ISO 18004 mask penalty worked out from whole runs of modules, separately from the encoder's
     * rolling version. Outside the symbol counts as light.
     */
    private fun penalty(grid: Array<BooleanArray>): Int {
        val s = grid.size
        val lines = List(s) { y -> List(s) { x -> grid[y][x] } } + List(s) { x -> List(s) { y -> grid[y][x] } }
        var score = 0
        for (line in lines) {
            val runs = mutableListOf<Pair<Boolean, Int>>()  // (dark, length)
            for (dark in line) {
                if (runs.lastOrNull()?.first == dark) runs[runs.lastIndex] = dark to runs.last().second + 1 else runs += dark to 1
            }
            score += runs.sumOf { (_, length) -> if (length >= 5) 3 + (length - 5) else 0 }  // N1

            // N3: dark n, light n, dark 3n, light n, dark n, with 4n light on one side (and n on the other).
            val border = 10_000
            val all = runs.toMutableList()
            if (all.first().first) all.add(0, false to border) else all[0] = false to all[0].second + border
            if (all.last().first) all.add(false to border) else all[all.lastIndex] = false to all.last().second + border
            for (k in 1..all.size - 6) {
                val n = all[k].second
                if (!all[k].first || all[k + 1].second != n || all[k + 2].second != 3 * n) continue
                if (all[k + 3].second != n || all[k + 4].second != n) continue
                val before = all[k - 1].second
                val after = all[k + 5].second
                if (before >= 4 * n && after >= n) score += 40
                if (after >= 4 * n && before >= n) score += 40
            }
        }
        for (y in 0 until s - 1) for (x in 0 until s - 1) {  // N2
            val c = grid[y][x]
            if (c == grid[y][x + 1] && c == grid[y + 1][x] && c == grid[y + 1][x + 1]) score += 3
        }
        // N4: 10 points for each full 5 % step the dark share is away from 45..55 %.
        val dark = grid.sumOf { row -> row.count { it } }
        val total = s * s
        var k = 0
        while (dark * 20 < (9 - k) * total || dark * 20 > (11 + k) * total) k++
        return score + 10 * k
    }

    /** The 18 version bits from the top-right block (6 rows of 3) or the bottom-left one, most significant first. */
    private fun versionInformation(qr: QrMatrix, topRight: Boolean): Int {
        var bits = 0
        for (j in 5 downTo 0) for (i in qr.size - 9 downTo qr.size - 11) {
            val dark = if (topRight) qr[i, j] else qr[j, i]
            bits = bits shl 1 or (if (dark) 1 else 0)
        }
        return bits
    }

    private companion object {
        /** ISO 18004 table C.1: format information for each level and mask 0..7, after masking. */
        val FORMAT_INFORMATION = mapOf(
            Ecc.LOW to listOf(
                "111011111000100", "111001011110011", "111110110101010", "111100010011101",
                "110011000101111", "110001100011000", "110110001000001", "110100101110110",
            ),
            Ecc.MEDIUM to listOf(
                "101010000010010", "101000100100101", "101111001111100", "101101101001011",
                "100010111111001", "100000011001110", "100111110010111", "100101010100000",
            ),
            Ecc.QUARTILE to listOf(
                "011010101011111", "011000001101000", "011111100110001", "011101000000110",
                "010010010110100", "010000110000011", "010111011011010", "010101111101101",
            ),
            Ecc.HIGH to listOf(
                "001011010001001", "001001110111110", "001110011100111", "001100111010000",
                "000011101100010", "000001001010101", "000110100001100", "000100000111011",
            ),
        )

        /** ISO 18004 table D.1: version information for a few versions. */
        val VERSION_INFORMATION = mapOf(7 to 0x07C94, 8 to 0x085BC, 10 to 0x0A4D3, 21 to 0x15683, 40 to 0x28C69)
    }
}
