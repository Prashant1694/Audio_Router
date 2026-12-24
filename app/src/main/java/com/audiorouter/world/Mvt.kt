package com.audiorouter.world

/**
 * Reads a map tile in Mapbox's vector tile format (protocol buffers): layers of points, lines
 * and areas with a few words about each. Only what's needed is unpacked.
 */
class MvtTile private constructor(private val layers: Map<String, MvtLayer>) {
    operator fun get(name: String): MvtLayer? = layers[name]

    val names: Set<String> get() = layers.keys

    companion object {
        /** Throws [IllegalArgumentException] if [bytes] aren't a tile. An empty array is an empty tile (open sea). */
        fun read(bytes: ByteArray): MvtTile {
            val layers = HashMap<String, MvtLayer>()
            try {
                val r = Proto(bytes, 0, bytes.size)
                while (r.next()) {
                    if (r.field == 3 && r.wire == 2) MvtLayer.read(r.message()).let { layers[it.name] = it } else r.skip()
                }
            } catch (e: IndexOutOfBoundsException) {
                throw IllegalArgumentException("The map tile is cut off", e)
            }
            return MvtTile(layers)
        }
    }
}

class MvtLayer(val name: String, val extent: Int, val features: List<MvtFeature>) {
    companion object {
        internal fun read(r: Proto): MvtLayer {
            var name = ""
            var extent = 4096
            val keys = ArrayList<String>()
            val values = ArrayList<Any?>()
            val raw = ArrayList<Proto>()
            while (r.next()) {
                when (r.field) {
                    1 -> name = r.string()
                    2 -> raw += r.message()
                    3 -> keys += r.string()
                    4 -> values += value(r.message())
                    5 -> extent = r.varint().toInt()
                    else -> r.skip()
                }
            }
            return MvtLayer(name, extent, raw.map { MvtFeature.read(it, keys, values) })
        }

        private fun value(r: Proto): Any? {
            var v: Any? = null
            while (r.next()) {
                v = when (r.field) {
                    1 -> r.string()
                    2 -> Float.fromBits(r.fixed32()).toDouble()
                    3 -> Double.fromBits(r.fixed64())
                    4, 5 -> r.varint().toDouble()
                    6 -> r.varint().let { (it ushr 1) xor -(it and 1) }.toDouble()
                    7 -> r.varint() != 0L
                    else -> {
                        r.skip()
                        v
                    }
                }
            }
            return v
        }
    }
}

class MvtFeature private constructor(
    val type: Int,
    private val tags: IntArray,
    private val keys: List<String>,
    private val values: List<Any?>,
    private val geometry: IntArray,
) {
    private fun value(key: String): Any? {
        for (i in 0 until tags.size - 1 step 2) if (keys.getOrNull(tags[i]) == key) return values.getOrNull(tags[i + 1])
        return null
    }

    fun text(key: String): String? = value(key) as? String

    fun number(key: String): Double? = when (val v = value(key)) {
        is Double -> v
        is Boolean -> if (v) 1.0 else 0.0
        else -> null
    }

    fun flag(key: String): Boolean = (number(key) ?: 0.0) != 0.0

    /** Its points, lines or rings: x and y in turns, in the layer's units. Rings aren't closed. */
    fun parts(): List<IntArray> {
        val parts = ArrayList<IntArray>()
        var points = IntList()
        var x = 0
        var y = 0
        var i = 0
        while (i < geometry.size) {
            val command = geometry[i] and 7
            val count = geometry[i] ushr 3
            i++
            when (command) {
                MOVE, LINE -> repeat(count) {
                    if (i + 1 >= geometry.size) return parts
                    if (command == MOVE && type != POINT) {
                        if (points.size > 0) parts += points.toArray()
                        points = IntList()
                    }
                    x += zigzag(geometry[i])
                    y += zigzag(geometry[i + 1])
                    i += 2
                    points.add(x)
                    points.add(y)
                }
                CLOSE -> Unit
                else -> return parts
            }
        }
        if (points.size > 0) parts += points.toArray()
        return parts
    }

    /** Areas: each one's outline first, then its holes. */
    fun polygons(): List<List<IntArray>> {
        val areas = ArrayList<MutableList<IntArray>>()
        for (ring in parts()) {
            if (ring.size < 6) continue
            val size = area(ring)
            if (size == 0L) continue
            if (size > 0 || areas.isEmpty()) areas += mutableListOf(ring) else areas.last() += ring
        }
        return areas
    }

    companion object {
        const val POINT = 1
        const val LINES = 2
        const val AREA = 3
        private const val MOVE = 1
        private const val LINE = 2
        private const val CLOSE = 7

        private fun zigzag(n: Int) = (n ushr 1) xor -(n and 1)

        /** Twice the area; positive for outlines (clockwise on the screen, y down), negative for holes. */
        fun area(ring: IntArray): Long {
            var sum = 0L
            var j = ring.size - 2
            for (i in ring.indices step 2) {
                sum += ring[j].toLong() * ring[i + 1] - ring[i].toLong() * ring[j + 1]
                j = i
            }
            return sum
        }

        internal fun read(r: Proto, keys: List<String>, values: List<Any?>): MvtFeature {
            var type = 0
            var tags = IntArray(0)
            var geometry = IntArray(0)
            while (r.next()) {
                when (r.field) {
                    2 -> tags = r.packed()
                    3 -> type = r.varint().toInt()
                    4 -> geometry = r.packed()
                    else -> r.skip()
                }
            }
            return MvtFeature(type, tags, keys, values, geometry)
        }
    }
}

/** Just enough of protocol buffers. */
internal class Proto(private val bytes: ByteArray, private var at: Int, private val end: Int) {
    var field = 0
        private set
    var wire = 0
        private set

    fun next(): Boolean {
        if (at >= end) return false
        val tag = varint().toInt()
        field = tag ushr 3
        wire = tag and 7
        return true
    }

    fun varint(): Long {
        var value = 0L
        var shift = 0
        while (true) {
            if (at >= end || shift > 63) throw IndexOutOfBoundsException()
            val b = bytes[at++].toInt()
            value = value or ((b and 0x7F).toLong() shl shift)
            if (b >= 0) return value
            shift += 7
        }
    }

    fun fixed32(): Int {
        var v = 0
        for (i in 0 until 4) v = v or ((bytes[at++].toInt() and 0xFF) shl (8 * i))
        return v
    }

    fun fixed64(): Long = (fixed32().toLong() and 0xFFFFFFFFL) or (fixed32().toLong() shl 32)

    private fun length(): Int {
        val n = varint()
        if (n < 0 || n > end - at) throw IndexOutOfBoundsException()
        return n.toInt()
    }

    fun string(): String {
        val n = length()
        return String(bytes, at, n, Charsets.UTF_8).also { at += n }
    }

    fun message(): Proto {
        val n = length()
        return Proto(bytes, at, at + n).also { at += n }
    }

    fun packed(): IntArray {
        val inner = message()
        val out = IntList(64)
        while (inner.at < inner.end) out.add(inner.varint().toInt())
        return out.toArray()
    }

    fun skip() {
        when (wire) {
            0 -> varint()
            1 -> at += 8
            2 -> message()
            5 -> at += 4
            else -> throw IllegalArgumentException("Not a map tile")
        }
    }
}

/** A growing list of ints without a box around each. */
internal class IntList(capacity: Int = 16) {
    private var array = IntArray(capacity)
    var size = 0
        private set

    fun add(v: Int) {
        if (size == array.size) array = array.copyOf(size * 2)
        array[size++] = v
    }

    operator fun get(i: Int): Int = array[i]

    fun toArray(): IntArray = array.copyOf(size)

    fun clear() {
        size = 0
    }

    /** Keeps the first [n]. */
    fun cut(n: Int) {
        if (n < size) size = n
    }
}
