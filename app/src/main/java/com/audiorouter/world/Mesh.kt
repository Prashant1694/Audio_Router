package com.audiorouter.world

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Vertices being written, in the byte order of phones (little-endian). */
internal class VertexWriter(initial: Int = 4096) {
    var bytes = ByteArray(initial)
        private set
    var size = 0
        private set

    private fun room(n: Int) {
        if (size + n > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, size + n))
    }

    fun i8(v: Int) {
        room(1)
        bytes[size++] = v.toByte()
    }

    fun i16(v: Int) {
        room(2)
        bytes[size++] = v.toByte()
        bytes[size++] = (v shr 8).toByte()
    }

    fun i32(v: Int) {
        i16(v)
        i16(v shr 16)
    }

    fun f32(v: Float) = i32(v.toRawBits())

    fun buffer(): ByteBuffer = ByteBuffer.allocateDirect(size.coerceAtLeast(1)).order(ByteOrder.nativeOrder()).also {
        it.put(bytes, 0, size)
        it.position(0)
    }
}

internal fun IntList.triangle(a: Int, b: Int, c: Int) {
    add(a)
    add(b)
    add(c)
}

/** A growing list of floats without a box around each. */
internal class FloatList(capacity: Int = 16) {
    private var array = FloatArray(capacity.coerceAtLeast(2))
    var size = 0
        private set

    fun add(v: Float) {
        if (size == array.size) array = array.copyOf(size * 2)
        array[size++] = v
    }

    fun add(a: Float, b: Float) {
        add(a)
        add(b)
    }

    fun toArray(): FloatArray = array.copyOf(size)
}

/** Triangles: [vertices] of [stride] bytes each, three [indices] a triangle. */
class Mesh(val vertices: ByteBuffer, val vertexCount: Int, val indices: ByteBuffer, val indexCount: Int) {
    val bytes: Int get() = vertices.capacity() + indices.capacity()

    companion object {
        internal fun of(vertices: VertexWriter, stride: Int, indices: IntList): Mesh {
            val out = ByteBuffer.allocateDirect((indices.size * 4).coerceAtLeast(1)).order(ByteOrder.nativeOrder())
            for (i in 0 until indices.size) out.putInt(indices[i])
            out.position(0)
            return Mesh(vertices.buffer(), vertices.size / stride, out, indices.size)
        }
    }
}

/** Many copies of a few models: where each stands. [cells]: the first of each kind and square of the tile (row by row), and the end. */
class Instances(val data: ByteBuffer, val count: Int, val cells: IntArray)

/** What the ground is covered with. The order is that of the colours in [Palette]. */
object Cover {
    const val LAND = 0
    const val GRASS = 1
    const val WOOD = 2
    const val FARM = 3
    const val SAND = 4
    const val ROCK = 5
    const val ICE = 6
    const val WETLAND = 7
    const val BUILT = 8
    const val WATER = 9
    const val PITCH = 10
    const val PLAZA = 11
    const val APRON = 12
    const val SCRUB = 13
    const val COURT = 14
    const val YARD = 15
    const val COUNT = 16
}

/** How a road looks. */
object RoadStyle {
    /** Asphalt without markings: side streets, driveways. */
    const val PLAIN = 0
    /** One lane each way, a dashed line between them. */
    const val TWO_WAY = 1
    /** One-way with lanes, solid lines at the edges. */
    const val ONE_WAY = 2
    const val PATH = 3
    const val TRACK = 4
    const val RAIL = 5
    const val CYCLE = 6
    const val PAVED = 7
    const val RUNWAY = 8
    const val STEPS = 9
    const val STREAM = 10
    const val FERRY = 11
}

/** A name on the map. */
class MapLabel(
    val text: String,
    val kind: Kind,
    /** On the world map (see [Mercator]). */
    val x: Double,
    val y: Double,
    /** The lower, the more important. */
    val rank: Int,
) {
    enum class Kind { CITY, TOWN, VILLAGE, SUBURB, ROAD, WATER, PEAK, FUEL, HOSPITAL, FOOD, SIGHT, STATION, OTHER }
}

/**
 * The roads of a tile as plain lines, to find the one a rider is on. Points are on the world
 * map: x and y in turns.
 */
class RoadLines(val roads: List<Road>, val names: List<Name>) {
    class Road(val points: DoubleArray, val halfWidthM: Float, val rank: Int, val oneWay: Int, val tunnel: Boolean)

    class Name(val points: DoubleArray, val name: String?, val ref: String?, val rank: Int)
}

/** Everything of one tile, worked out on a background thread, ready for the graphics chip. */
class TileMesh(
    val id: TileId,
    val flat: Mesh,
    val roads: Mesh,
    /** Where the parts of [roads] begin (in indices): tunnels, on the ground, bridges, end. */
    val roadParts: IntArray,
    val buildings: Mesh,
    /** First index of each square of buildings (see [TileMesher.HOUSE_CELLS]), and the end. */
    val buildingCells: IntArray,
    val tallest: Float,
    val trees: Instances,
    val lamps: Instances,
    /** 64 × 64: how built-up it is, 0..255. */
    val urban: ByteBuffer,
    val lines: RoadLines,
    val labels: List<MapLabel>,
) {
    val bytes: Int get() = flat.bytes + roads.bytes + buildings.bytes + trees.data.capacity() + lamps.data.capacity()
}
