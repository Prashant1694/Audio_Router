package com.audiorouter.qr

import kotlin.math.abs

/** Error correction level: the code still reads with about 7 % (LOW), 15 %, 25 % or 30 % (HIGH) of it damaged. */
enum class Ecc { LOW, MEDIUM, QUARTILE, HIGH }

/**
 * A finished QR symbol: size x size modules, true = dark. It has no quiet zone, so leave at least
 * 4 light modules around it when drawing it.
 */
class QrMatrix(val size: Int, private val modules: BooleanArray) {
    init {
        require(modules.size == size * size) { "A ${size}x$size symbol has ${size * size} modules, not ${modules.size}" }
    }

    /** The module in column [x] and row [y], counting from the top-left corner. */
    operator fun get(x: Int, y: Int): Boolean {
        if (x !in 0 until size || y !in 0 until size) {
            throw IndexOutOfBoundsException("($x, $y) is outside the ${size}x$size symbol")
        }
        return modules[y * size + x]
    }
}

/**
 * QR code encoder (ISO/IEC 18004, model 2) for text in byte mode. Its structure follows Project
 * Nayuki's QR Code generator (nayuki.io/page/qr-code-generator-library).
 */
object QrCode {
    /** Encodes [text] (UTF-8, byte mode) in the smallest version 1..40 that fits at [ecc].
     *  If the data also fits the same version at a higher ECC level, use the higher level (boostEcc).
     *  Picks the mask (0..7) with the lowest penalty score (all four ISO 18004 penalty rules).
     *  Throws IllegalArgumentException if it doesn't fit version 40. */
    fun encode(text: String, ecc: Ecc = Ecc.MEDIUM): QrMatrix {
        val data = text.encodeToByteArray()
        val version = requireNotNull((1..40).firstOrNull { data.size <= byteCapacity(it, ecc) }) {
            "${data.size} bytes don't fit in a QR code at $ecc error correction (at most ${byteCapacity(40, ecc)})"
        }
        val level = Ecc.entries.last { it >= ecc && data.size <= byteCapacity(version, it) }
        val symbol = Symbol(version, level)
        symbol.drawCodewords(addEccAndInterleave(dataCodewords(data, version, level), version, level))
        symbol.applyBestMask()
        return symbol.toMatrix()
    }

    /** Bits in the byte-mode character count field. */
    private fun countBits(version: Int) = if (version < 10) 8 else 16

    /** Text bytes that fit in [version] at [ecc], after the 4-bit mode indicator and the count. */
    private fun byteCapacity(version: Int, ecc: Ecc) =
        (numDataCodewords(version, ecc) * 8 - 4 - countBits(version)) / 8

    /** Data codewords in [version] at [ecc]: all codewords minus the error correction ones. */
    private fun numDataCodewords(version: Int, ecc: Ecc) =
        numRawCodewords(version) - ECC_CODEWORDS_PER_BLOCK[ecc.ordinal][version] * NUM_BLOCKS[ecc.ordinal][version]

    /** Codewords (data plus error correction) in [version]. The 0 to 7 modules left over are remainder bits. */
    private fun numRawCodewords(version: Int): Int {
        // All modules minus the finders with separators, the timing patterns and the format areas...
        var modules = (16 * version + 128) * version + 64
        if (version >= 2) {
            val align = version / 7 + 2  // alignment patterns per row and per column
            modules -= (25 * align - 10) * align - 55  // ...minus the alignment patterns...
            if (version >= 7) modules -= 36  // ...and the two version information blocks.
        }
        return modules / 8
    }

    /** Mode, count and text bytes, then the terminator, 0 bits up to a byte, and 0xEC/0x11 pad bytes. */
    private fun dataCodewords(data: ByteArray, version: Int, ecc: Ecc): IntArray {
        val out = IntArray(numDataCodewords(version, ecc))
        var bitLength = 0
        fun append(value: Int, bits: Int) {
            for (i in bits - 1 downTo 0) {
                if ((value ushr i) and 1 != 0) out[bitLength / 8] = out[bitLength / 8] or (0x80 ushr (bitLength % 8))
                bitLength++
            }
        }
        append(0b0100, 4)  // byte mode
        append(data.size, countBits(version))
        for (b in data) append(b.toInt() and 0xFF, 8)
        // The terminator (up to four 0 bits) and the 0 bits up to the next byte are already there.
        val padStart = (minOf(bitLength + 4, out.size * 8) + 7) / 8
        for (i in padStart until out.size) out[i] = if ((i - padStart) % 2 == 0) 0xEC else 0x11
        return out
    }

    /** Splits the data into blocks, adds each block's Reed–Solomon codewords and interleaves them all. */
    private fun addEccAndInterleave(data: IntArray, version: Int, ecc: Ecc): IntArray {
        val numBlocks = NUM_BLOCKS[ecc.ordinal][version]
        val eccLength = ECC_CODEWORDS_PER_BLOCK[ecc.ordinal][version]
        val shortLength = data.size / numBlocks  // data codewords in a group 1 block; group 2 blocks hold one more
        val numShort = numBlocks - data.size % numBlocks
        val blocks = List(numBlocks) { i ->
            val start = i * shortLength + maxOf(0, i - numShort)
            data.copyOfRange(start, start + shortLength + (if (i < numShort) 0 else 1))
        }
        val divisor = reedSolomonDivisor(eccLength)
        val eccBlocks = blocks.map { reedSolomonRemainder(it, divisor) }

        // First the i-th data codeword of every block, for each i, then the same for the ECC codewords.
        val out = IntArray(numRawCodewords(version))
        var k = 0
        for (i in 0..shortLength) for (block in blocks) if (i < block.size) out[k++] = block[i]
        for (i in 0 until eccLength) for (block in eccBlocks) out[k++] = block[i]
        return out
    }

    /** Product of two elements of GF(256), modulo x^8 + x^4 + x^3 + x^2 + 1 (0x11D). */
    private fun gfMultiply(x: Int, y: Int): Int {
        var z = 0
        for (i in 7 downTo 0) {
            z = (z shl 1) xor ((z ushr 7) * 0x11D)
            z = z xor (((y ushr i) and 1) * x)
        }
        return z
    }

    /** Generator polynomial (x - 2^0)(x - 2^1)...(x - 2^(degree-1)), highest power first, leading 1 left out. */
    private fun reedSolomonDivisor(degree: Int): IntArray {
        val result = IntArray(degree)
        result[degree - 1] = 1  // start from the polynomial 1
        var root = 1
        repeat(degree) {
            for (j in 0 until degree) {  // multiply by (x - root)
                result[j] = gfMultiply(result[j], root) xor (if (j + 1 < degree) result[j + 1] else 0)
            }
            root = gfMultiply(root, 2)
        }
        return result
    }

    /** Error correction codewords for [data]: the remainder of data(x) * x^n divided by the generator. */
    private fun reedSolomonRemainder(data: IntArray, divisor: IntArray): IntArray {
        val result = IntArray(divisor.size)
        for (b in data) {
            val factor = b xor result[0]
            result.copyInto(result, 0, 1)
            result[result.size - 1] = 0
            for (i in result.indices) result[i] = result[i] xor gfMultiply(divisor[i], factor)
        }
        return result
    }

    /** The 2-bit code of each level in the format information. */
    private val Ecc.formatBits
        get() = when (this) {
            Ecc.LOW -> 1
            Ecc.MEDIUM -> 0
            Ecc.QUARTILE -> 3
            Ecc.HIGH -> 2
        }

    // Mask penalty weights from the standard.
    private const val N1 = 3
    private const val N2 = 3
    private const val N3 = 40
    private const val N4 = 10

    // ISO 18004 table 9, indexed [level][version] (index 0 is unused).
    private val ECC_CODEWORDS_PER_BLOCK = arrayOf(
        intArrayOf(-1, 7, 10, 15, 20, 26, 18, 20, 24, 30, 18, 20, 24, 26, 30, 22, 24, 28, 30, 28, 28, 28, 28, 30, 30, 26, 28, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30),
        intArrayOf(-1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24, 28, 28, 26, 26, 26, 26, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28),
        intArrayOf(-1, 13, 22, 18, 26, 18, 24, 18, 22, 20, 24, 28, 26, 24, 20, 30, 24, 28, 28, 26, 30, 28, 30, 30, 30, 30, 28, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30),
        intArrayOf(-1, 17, 28, 22, 16, 22, 28, 26, 26, 24, 28, 24, 28, 22, 24, 24, 30, 28, 28, 26, 28, 30, 24, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30),
    )
    private val NUM_BLOCKS = arrayOf(
        intArrayOf(-1, 1, 1, 1, 1, 1, 2, 2, 2, 2, 4, 4, 4, 4, 4, 6, 6, 6, 6, 7, 8, 8, 9, 9, 10, 12, 12, 12, 13, 14, 15, 16, 17, 18, 19, 19, 20, 21, 22, 24, 25),
        intArrayOf(-1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10, 10, 11, 13, 14, 16, 17, 17, 18, 20, 21, 23, 25, 26, 28, 29, 31, 33, 35, 37, 38, 40, 43, 45, 47, 49),
        intArrayOf(-1, 1, 1, 2, 2, 4, 4, 6, 6, 8, 8, 8, 10, 12, 16, 12, 17, 16, 18, 21, 20, 23, 23, 25, 27, 29, 34, 34, 35, 38, 40, 43, 45, 48, 51, 53, 56, 59, 62, 65, 68),
        intArrayOf(-1, 1, 1, 2, 4, 4, 4, 5, 6, 8, 8, 11, 11, 16, 16, 18, 16, 19, 21, 25, 25, 25, 34, 30, 32, 35, 37, 40, 42, 45, 48, 51, 54, 57, 60, 63, 66, 70, 74, 77, 81),
    )

    /** A symbol being built: module colours, and which modules are function patterns (never masked). */
    private class Symbol(private val version: Int, private val ecc: Ecc) {
        private val size = version * 4 + 17
        private val dark = BooleanArray(size * size)
        private val isFunction = BooleanArray(size * size)

        init {
            for (i in 0 until size) {  // timing patterns along row 6 and column 6
                setFunction(6, i, i % 2 == 0)
                setFunction(i, 6, i % 2 == 0)
            }
            drawFinder(3, 3)  // the finders cover the ends of the timing patterns
            drawFinder(size - 4, 3)
            drawFinder(3, size - 4)
            val centers = alignmentCenters()
            val last = centers.lastIndex
            for (i in centers.indices) for (j in centers.indices) {
                if (i == 0 && j == 0 || i == 0 && j == last || i == last && j == 0) continue  // finder corners
                drawAlignment(centers[i], centers[j])
            }
            drawFormatBits(0)  // reserves the format areas; redrawn once the mask is chosen
            drawVersion()
        }

        fun toMatrix() = QrMatrix(size, dark)

        /** Places the codeword bits in the zigzag of two-column strips, skipping function modules. */
        fun drawCodewords(codewords: IntArray) {
            var bit = 0
            var right = size - 1  // right-hand column of the current strip
            while (right >= 1) {
                if (right == 6) right = 5  // no strip uses the vertical timing pattern's column
                val upward = ((right + 1) and 2) == 0
                for (step in 0 until size) {
                    val y = if (upward) size - 1 - step else step
                    for (x in right downTo right - 1) {
                        val i = y * size + x
                        if (isFunction[i] || bit >= codewords.size * 8) continue
                        dark[i] = (codewords[bit / 8] ushr (7 - bit % 8)) and 1 != 0
                        bit++
                    }
                }
                right -= 2
            }
            // The modules left over are the remainder bits, which stay light until masking.
        }

        /** Tries all eight masks and keeps the one with the lowest penalty (the lowest number on a tie). */
        fun applyBestMask() {
            val best = (0..7).minBy { mask ->
                applyMask(mask)
                drawFormatBits(mask)
                penalty().also { applyMask(mask) }  // masking twice undoes it
            }
            applyMask(best)
            drawFormatBits(best)
        }

        private operator fun get(x: Int, y: Int) = dark[y * size + x]

        private fun setFunction(x: Int, y: Int, isDark: Boolean) {
            dark[y * size + x] = isDark
            isFunction[y * size + x] = true
        }

        /** A 7x7 finder pattern centred on ([cx], [cy]) with its light separator, clipped to the symbol. */
        private fun drawFinder(cx: Int, cy: Int) {
            for (dy in -4..4) for (dx in -4..4) {
                val x = cx + dx
                val y = cy + dy
                val ring = maxOf(abs(dx), abs(dy))
                if (x in 0 until size && y in 0 until size) setFunction(x, y, ring != 2 && ring != 4)
            }
        }

        /** A 5x5 alignment pattern centred on ([cx], [cy]). */
        private fun drawAlignment(cx: Int, cy: Int) {
            for (dy in -2..2) for (dx in -2..2) setFunction(cx + dx, cy + dy, maxOf(abs(dx), abs(dy)) != 1)
        }

        /** Rows (and columns) of the alignment pattern centres; none in version 1. */
        private fun alignmentCenters(): IntArray {
            if (version == 1) return IntArray(0)
            val count = version / 7 + 2
            val step = (version * 8 + count * 3 + 5) / (count * 4 - 4) * 2
            return IntArray(count) { i -> if (i == 0) 6 else size - 7 - (count - 1 - i) * step }
        }

        /** Both copies of the format information (level and mask, BCH(15,5) coded), and the dark module. */
        private fun drawFormatBits(mask: Int) {
            val data = ecc.formatBits shl 3 or mask
            var rem = data
            repeat(10) { rem = (rem shl 1) xor ((rem ushr 9) * 0x537) }
            val bits = (data shl 10 or rem) xor 0x5412
            fun bit(i: Int) = (bits ushr i) and 1 != 0

            for (i in 0..5) setFunction(8, i, bit(i))  // first copy, around the top-left finder
            setFunction(8, 7, bit(6))
            setFunction(8, 8, bit(7))
            setFunction(7, 8, bit(8))
            for (i in 9..14) setFunction(14 - i, 8, bit(i))

            for (i in 0..7) setFunction(size - 1 - i, 8, bit(i))  // second copy, top-right and bottom-left
            for (i in 8..14) setFunction(8, size - 15 + i, bit(i))
            setFunction(8, size - 8, true)  // the dark module
        }

        /** Both copies of the version information (BCH(18,6) coded); only versions 7 and up have it. */
        private fun drawVersion() {
            if (version < 7) return
            var rem = version
            repeat(12) { rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25) }
            val bits = version shl 12 or rem
            for (i in 0 until 18) {
                val bit = (bits ushr i) and 1 != 0
                val a = size - 11 + i % 3
                val b = i / 3
                setFunction(a, b, bit)  // top right
                setFunction(b, a, bit)  // bottom left
            }
        }

        /** XORs every non-function module with mask pattern [mask] (0..7). */
        private fun applyMask(mask: Int) {
            for (y in 0 until size) for (x in 0 until size) {
                val flip = when (mask) {
                    0 -> (x + y) % 2 == 0
                    1 -> y % 2 == 0
                    2 -> x % 3 == 0
                    3 -> (x + y) % 3 == 0
                    4 -> (x / 3 + y / 2) % 2 == 0
                    5 -> x * y % 2 + x * y % 3 == 0
                    6 -> (x * y % 2 + x * y % 3) % 2 == 0
                    else -> ((x + y) % 2 + x * y % 3) % 2 == 0
                }
                val i = y * size + x
                if (flip && !isFunction[i]) dark[i] = !dark[i]
            }
        }

        /** Runs of 5+ same-colour modules (N1), 2x2 blocks (N2), finder-like patterns (N3), imbalance (N4). */
        private fun penalty(): Int {
            var result = 0
            for (a in 0 until size) {
                result += linePenalty { b -> this[b, a] }  // row a
                result += linePenalty { b -> this[a, b] }  // column a
            }
            for (y in 0 until size - 1) for (x in 0 until size - 1) {
                val c = this[x, y]
                if (c == this[x + 1, y] && c == this[x, y + 1] && c == this[x + 1, y + 1]) result += N2
            }
            // The smallest k for which the dark share lies within (45 - 5k) % .. (55 + 5k) %.
            val total = size * size
            val k = (abs(dark.count { it } * 20 - total * 10) + total - 1) / total - 1
            return result + k * N4
        }

        /** N1 and N3 penalties of one row or column, where [isDark] gives the module at each position. */
        private inline fun linePenalty(isDark: (Int) -> Boolean): Int {
            var result = 0
            var runColor = false  // the line starts after the light quiet zone
            var runLength = 0
            val history = IntArray(7)  // lengths of the latest runs, newest first
            for (i in 0 until size) {
                val color = isDark(i)
                if (color == runColor) {
                    runLength++
                    if (runLength == 5) result += N1 else if (runLength > 5) result++
                } else {
                    pushRun(runLength, history)
                    if (!runColor) result += finderLikePatterns(history) * N3
                    runColor = color
                    runLength = 1
                }
            }
            if (runColor) {  // end a dark run, then count the light quiet zone after the line
                pushRun(runLength, history)
                runLength = 0
            }
            pushRun(runLength + size, history)
            return result + finderLikePatterns(history) * N3
        }

        /** Records a finished run; the first run of a line also gets the quiet zone before it. */
        private fun pushRun(length: Int, history: IntArray) {
            val withBorder = if (history[0] == 0) length + size else length
            history.copyInto(history, 1, 0, history.size - 1)
            history[0] = withBorder
        }

        /**
         * Finder-like patterns (dark 1 : light 1 : dark 3 : light 1 : dark 1, with 4 light on one
         * side) ending at the newest light run in [h]: 0, 1 or 2.
         */
        private fun finderLikePatterns(h: IntArray): Int {
            val n = h[1]
            val core = n > 0 && h[2] == n && h[3] == n * 3 && h[4] == n && h[5] == n
            return (if (core && h[0] >= n * 4 && h[6] >= n) 1 else 0) +
                (if (core && h[6] >= n * 4 && h[0] >= n) 1 else 0)
        }
    }
}
