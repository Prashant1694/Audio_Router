package com.audiorouter.world

import java.io.ByteArrayOutputStream
import java.io.IOException

/** Writes map tiles the way the map server sends them. Coordinates are 0..4096, y down, as in a real tile. */
internal class TestTile {
    private class Feature(val type: Int, val parts: List<IntArray>, val tags: Map<String, Any>)

    private val layers = LinkedHashMap<String, ArrayList<Feature>>()

    fun point(layer: String, x: Int, y: Int, vararg tags: Pair<String, Any>) = add(layer, MvtFeature.POINT, listOf(intArrayOf(x, y)), tags)

    fun line(layer: String, points: IntArray, vararg tags: Pair<String, Any>) = add(layer, MvtFeature.LINES, listOf(points), tags)

    /** Rings: the outline clockwise on the screen, its holes the other way round. */
    fun area(layer: String, rings: List<IntArray>, vararg tags: Pair<String, Any>) = add(layer, MvtFeature.AREA, rings, tags)

    private fun add(layer: String, type: Int, parts: List<IntArray>, tags: Array<out Pair<String, Any>>) = apply {
        layers.getOrPut(layer) { ArrayList() } += Feature(type, parts, tags.toMap())
    }

    fun bytes(): ByteArray {
        val out = Writer()
        for ((name, features) in layers) {
            val keys = features.flatMap { it.tags.keys }.distinct()
            val values = features.flatMap { it.tags.values }.distinct()
            val layer = Writer()
            layer.bytes(1, name.toByteArray())
            for (f in features) {
                val w = Writer()
                w.packed(2, f.tags.flatMap { (k, v) -> listOf(keys.indexOf(k), values.indexOf(v)) })
                w.number(3, f.type.toLong())
                w.packed(4, geometry(f))
                layer.bytes(2, w.done())
            }
            keys.forEach { layer.bytes(3, it.toByteArray()) }
            values.forEach { v ->
                val w = Writer()
                when (v) {
                    is String -> w.bytes(1, v.toByteArray())
                    is Double -> w.double(3, v)
                    is Int -> w.number(4, v.toLong())
                    is Boolean -> w.number(7, if (v) 1 else 0)
                    else -> error("$v")
                }
                layer.bytes(4, w.done())
            }
            layer.number(5, 4096)
            layer.number(15, 2)
            out.bytes(3, layer.done())
        }
        return out.done()
    }

    private fun geometry(f: Feature): List<Int> {
        val out = ArrayList<Int>()
        var x = 0
        var y = 0
        fun step(p: IntArray, i: Int) {
            for (d in intArrayOf(p[i] - x, p[i + 1] - y)) out += (d shl 1) xor (d shr 31)
            x = p[i]
            y = p[i + 1]
        }
        for (p in f.parts) {
            out += 1 or (1 shl 3)
            step(p, 0)
            if (p.size > 2) {
                out += 2 or ((p.size / 2 - 1) shl 3)
                for (i in 2 until p.size step 2) step(p, i)
            }
            if (f.type == MvtFeature.AREA) out += 7 or (1 shl 3)
        }
        return out
    }

    private class Writer {
        private val out = ByteArrayOutputStream()

        private fun varint(v: Long) {
            var n = v
            while (n and 0x7F.inv() != 0L) {
                out.write((n.toInt() and 0x7F) or 0x80)
                n = n ushr 7
            }
            out.write(n.toInt())
        }

        fun number(field: Int, v: Long) {
            varint((field shl 3).toLong())
            varint(v)
        }

        fun double(field: Int, v: Double) {
            varint((field shl 3 or 1).toLong())
            val bits = v.toRawBits()
            for (i in 0 until 8) out.write((bits ushr (8 * i)).toInt() and 0xFF)
        }

        fun bytes(field: Int, b: ByteArray) {
            varint((field shl 3 or 2).toLong())
            varint(b.size.toLong())
            out.write(b)
        }

        fun packed(field: Int, v: List<Int>) = bytes(field, Writer().also { w -> v.forEach { w.varint(it.toLong() and 0xFFFFFFFFL) } }.done())

        fun done(): ByteArray = out.toByteArray()
    }
}

/** A map server with only these tiles. */
internal class TestTiles(private val tiles: Map<TileId, ByteArray> = emptyMap()) : TileBytes {
    @Volatile var online = true
    val asked = ArrayList<TileId>()

    @Synchronized
    override fun get(id: TileId): ByteArray? {
        asked += id
        if (!online) throw IOException("no internet")
        return tiles[id]
    }
}
