package com.audiorouter.world

import java.nio.ByteBuffer
import java.util.Random
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import org.maplibre.earcut4j.Earcut

/**
 * Turns the plain areas and lines of a map tile into a landscape: meadows, woods and water,
 * roads with their real course and a width that fits their kind, houses with walls and a roof.
 * Trees and street lamps are scattered where they'd make sense (the map doesn't know single
 * ones). Runs on a background thread.
 */
internal class TileMesher(private val id: TileId, private val tile: MvtTile) {
    private val closeUp = id.z >= TileId.MAX_Z
    private val latitude = Mercator.lat(id.north + id.size / 2)
    /** Metres of one tile unit. */
    private val unitM = (Mercator.metres(id.north + id.size / 2) * id.size / EXTENT).toFloat()
    private val grid = Grid(GRID, EXTENT)

    fun build(): TileMesh {
        val flat = areas()
        val (lines, parts) = roads()
        val (houses, cells) = buildings()
        val urban = if (closeUp) urban() else ByteArray(URBAN * URBAN)
        val trees = if (closeUp) trees(urban) else NO_INSTANCES
        val lamps = if (closeUp) lamps(urban) else NO_INSTANCES
        return TileMesh(
            id = id,
            flat = flat,
            roads = lines,
            roadParts = parts,
            buildings = houses,
            buildingCells = cells,
            tallest = tallest,
            trees = trees,
            lamps = lamps,
            urban = ByteBuffer.allocateDirect(urban.size).also { it.put(urban).position(0) },
            lines = RoadLines(roadLines, names()),
            labels = labels(),
        )
    }

    // ---------------------------------------------------------------- areas

    private fun areas(): Mesh {
        val vertices = VertexWriter()
        val indices = IntList(1024)
        var count = 0

        fun vertex(x: Int, y: Int, cover: Int) {
            vertices.i16(x)
            vertices.i16(y)
            vertices.i32(cover)
            count++
        }

        fun area(rings: List<IntArray>, cover: Int) {
            val base = count
            for (i in triangles(rings)) indices.add(base + i)
            for (ring in rings) for (i in ring.indices step 2) vertex(ring[i], ring[i + 1], cover)
            if (closeUp) grid.fill(rings, cover)
        }

        // The bare land everything else lies on.
        for ((x, y) in listOf(0 to 0, EXTENT to 0, EXTENT to EXTENT, 0 to EXTENT)) vertex(x, y, Cover.LAND)
        intArrayOf(0, 1, 2, 0, 2, 3).forEach(indices::add)

        fun each(layer: String, cover: (MvtFeature) -> Int?) {
            val l = tile[layer] ?: return
            for (f in l.features) {
                if (f.type != MvtFeature.AREA) continue
                val c = cover(f) ?: continue
                for (rings in f.polygons()) area(rings.map { scaled(it, l.extent) }, c)
            }
        }
        each("landuse") { f -> if (f.text("class") in BUILT_UP) Cover.BUILT else null }
        each("landcover") { f ->
            when (f.text("class")) {
                "wood" -> Cover.WOOD
                "farmland" -> Cover.FARM
                "wetland" -> Cover.WETLAND
                "sand" -> Cover.SAND
                "rock" -> Cover.ROCK
                "ice" -> Cover.ICE
                "grass" -> if (f.text("subclass") in SCRUB) Cover.SCRUB else Cover.GRASS
                else -> null
            }
        }
        each("landuse") { f ->
            when (f.text("class")) {
                "industrial", "railway", "garages", "bus_station", "military" -> Cover.YARD
                "school", "university", "college", "hospital", "kindergarten", "library" -> Cover.BUILT
                "cemetery", "zoo", "theme_park" -> Cover.GRASS
                "pitch" -> Cover.PITCH
                "track", "playground", "stadium" -> Cover.COURT
                "quarry", "dam" -> Cover.ROCK
                else -> null
            }
        }
        each("aeroway") { f -> if (f.text("class") == "aerodrome") null else Cover.APRON }
        each("water") { f -> if (f.text("brunnel") == "tunnel") null else Cover.WATER }
        each("transportation") { f -> if (f.text("class") in setOf("bridge", "pier")) Cover.APRON else Cover.PLAZA }
        return Mesh.of(vertices, FLAT_STRIDE, indices)
    }

    // ---------------------------------------------------------------- roads

    private class Line(
        /** x and y in turns, in [FINE] parts of a tile unit. */
        val points: FloatArray,
        val style: Int,
        val halfM: Float,
        val minPx: Float,
        val lanes: Int,
        val rank: Int,
        /** 0: under everything (tunnels, streams, ferries), 1: on the ground, 2: bridges. */
        val part: Int,
        val unpaved: Boolean = false,
        val oneWay: Int = 0,
        val cars: Boolean = false,
        val layer: Int = 0,
    )

    private val roadLines = ArrayList<RoadLines.Road>()
    /** Streets on the ground, for the lamps and trees along them. */
    private val streets = ArrayList<Line>()

    private fun fine(p: IntArray) = FloatArray(p.size) { p[it] * FINE }

    private fun roads(): Pair<Mesh, IntArray> {
        val lines = ArrayList<Line>()
        tile["waterway"]?.let { l ->
            for (f in l.features) {
                if (f.type != MvtFeature.LINES || f.text("brunnel") == "tunnel") continue
                val half = when (f.text("class")) {
                    "river" -> 6f
                    "canal" -> 4f
                    "stream" -> 1.4f
                    else -> 0.8f
                }
                for (p in f.parts()) lines += Line(fine(scaled(p, l.extent)), RoadStyle.STREAM, half, if (half > 3) 1.6f else 0.8f, 0, 0, 0)
            }
        }
        tile["aeroway"]?.let { l ->
            for (f in l.features) {
                if (f.type != MvtFeature.LINES) continue
                val runway = f.text("class") == "runway"
                for (p in f.parts()) {
                    lines += if (runway) {
                        Line(fine(scaled(p, l.extent)), RoadStyle.RUNWAY, 22f, 3f, 0, 2, 1)
                    } else {
                        Line(fine(scaled(p, l.extent)), RoadStyle.PLAIN, 8f, 1f, 0, 1, 1)
                    }
                }
            }
        }
        tile["transportation"]?.let { l -> for (f in l.features) if (f.type == MvtFeature.LINES) road(f, l.extent, lines) }

        val junctions = junctions(lines)
        lines.sortWith(compareBy<Line> { it.part }.thenBy { it.layer }.thenBy { it.rank })
        val vertices = VertexWriter(1 shl 16)
        val indices = IntList(4096)
        val parts = IntArray(4)
        var part = 0
        for (line in lines) {
            while (part < line.part) parts[++part] = indices.size
            strip(line, junctions, vertices, indices)
        }
        while (part < 3) parts[++part] = indices.size
        return Mesh.of(vertices, ROAD_STRIDE, indices) to parts
    }

    /** Half the width in metres, the least width on the screen, lanes (one-way roads), rank. */
    private class Kind(val half: Float, val halfOneWay: Float, val px: Float, val lanes: Int, val rank: Int, val style: Int?, val cars: Boolean = true)

    private fun kind(c: String, sub: String?, service: String?): Kind? = when (c) {
        "motorway" -> Kind(5.6f, 5.6f, 3.2f, 3, 12, null)
        "trunk" -> Kind(5f, 4.4f, 2.8f, 2, 11, null)
        "primary" -> Kind(4.6f, 4.2f, 2.4f, 2, 10, null)
        "secondary" -> Kind(4.2f, 3.8f, 2f, 2, 9, null)
        "tertiary" -> Kind(3.7f, 3.2f, 1.6f, 1, 8, null)
        "minor" -> Kind(3f, 2.5f, 1.1f, 1, 7, RoadStyle.PLAIN)
        "busway" -> Kind(3.5f, 3.5f, 1.2f, 1, 7, null, cars = false)
        "raceway" -> Kind(5.5f, 5.5f, 1.4f, 1, 6, RoadStyle.PLAIN)
        "service" -> (if (service == "parking_aisle") 2.4f else 1.9f).let { Kind(it, it, 0.7f, 1, 5, RoadStyle.PLAIN) }
        "track" -> Kind(1.4f, 1.4f, 0.7f, 1, 4, RoadStyle.TRACK)
        "path" -> when (sub) {
            "pedestrian" -> Kind(2.6f, 2.6f, 0.9f, 0, 4, RoadStyle.PAVED, cars = false)
            "cycleway" -> Kind(1.1f, 1.1f, 0.7f, 0, 3, RoadStyle.CYCLE, cars = false)
            "steps" -> Kind(1.2f, 1.2f, 0.7f, 0, 3, RoadStyle.STEPS, cars = false)
            "footway", "corridor", "platform" -> Kind(0.9f, 0.9f, 0.6f, 0, 2, RoadStyle.PAVED, cars = false)
            else -> Kind(0.6f, 0.6f, 0.6f, 0, 1, RoadStyle.PATH, cars = false)
        }
        "rail", "transit" -> Kind(1.7f, 1.7f, 0.9f, 0, 6, RoadStyle.RAIL, cars = false)
        "ferry" -> Kind(1.5f, 1.5f, 1f, 0, 0, RoadStyle.FERRY, cars = false)
        else -> null
    }

    private fun road(f: MvtFeature, extent: Int, out: MutableList<Line>) {
        val c = f.text("class") ?: return
        val underWay = c.endsWith("_construction")
        val k = kind(c.removeSuffix("_construction"), f.text("subclass"), f.text("service")) ?: return
        val oneWay = f.number("oneway")?.toInt() ?: 0
        val ramp = f.flag("ramp") && k.cars
        val tunnel = f.text("brunnel") == "tunnel"
        if (tunnel && !k.cars) return
        val unpaved = k.cars && (f.text("surface") == "unpaved" || underWay || k.style == RoadStyle.TRACK)
        val style = if (unpaved) RoadStyle.TRACK else k.style ?: if (oneWay != 0) RoadStyle.ONE_WAY else RoadStyle.TWO_WAY
        for (p in f.parts()) {
            if (p.size < 4) continue
            out += Line(
                points = fine(scaled(p, extent)),
                style = style,
                halfM = if (ramp) 2.9f else if (oneWay != 0) k.halfOneWay else k.half,
                minPx = k.px,
                lanes = if (ramp) 1 else k.lanes,
                rank = k.rank,
                part = if (tunnel || style == RoadStyle.FERRY) 0 else if (f.text("brunnel") == "bridge") 2 else 1,
                unpaved = unpaved,
                oneWay = oneWay,
                cars = k.cars && !underWay,
                layer = f.number("layer")?.toInt() ?: 0,
            )
        }
    }

    /** Points where three or more ways for cars meet: no lane markings run through those. */
    private fun junctions(lines: List<Line>): Set<Long> {
        if (!closeUp) return emptySet()
        val ways = HashMap<Long, Int>()
        for (line in lines) {
            if (!line.cars || line.rank < 7) continue
            val p = line.points
            for (i in p.indices step 2) ways.merge(key(p[i], p[i + 1]), if (i == 0 || i == p.size - 2) 1 else 2, Int::plus)
        }
        return ways.filterValues { it >= 3 }.keys
    }

    private fun key(x: Float, y: Float) = (x.roundToInt().toLong() shl 32) xor (y.roundToInt().toLong() and 0xFFFFFFFFL)

    /** Rounds off the corners between the map's points, the way a road curves. */
    private fun smooth(line: Line, junctions: Set<Long>): FloatArray {
        val p = line.points
        if (!closeUp || p.size < 6 || line.rank < 2) return p
        val out = FloatList(p.size * 2)
        out.add(p[0], p[1])
        for (i in 2 until p.size - 2 step 2) {
            val ax = p[i] - p[i - 2]
            val ay = p[i + 1] - p[i - 1]
            val bx = p[i + 2] - p[i]
            val by = p[i + 3] - p[i + 1]
            val la = hypot(ax, ay)
            val lb = hypot(bx, by)
            val turn = if (la > 0 && lb > 0) (ax * bx + ay * by) / (la * lb) else 1f
            if (turn !in 0.35f..0.9985f || key(p[i], p[i + 1]) in junctions) {
                out.add(p[i], p[i + 1])
                continue
            }
            val cut = min(min(la, lb) * 0.45f, CORNER_M / unitM * FINE)
            val sx = p[i] - ax / la * cut
            val sy = p[i + 1] - ay / la * cut
            val ex = p[i] + bx / lb * cut
            val ey = p[i + 1] + by / lb * cut
            val steps = if (turn > 0.97f) 2 else 4
            for (k in 0..steps) {
                val t = k.toFloat() / steps
                val u = 1 - t
                out.add(u * u * sx + 2 * u * t * p[i] + t * t * ex, u * u * sy + 2 * u * t * p[i + 1] + t * t * ey)
            }
        }
        out.add(p[p.size - 2], p[p.size - 1])
        return out.toArray()
    }

    private fun strip(line: Line, junctions: Set<Long>, vertices: VertexWriter, indices: IntList) {
        val p = smooth(line, junctions)
        val n = p.size / 2
        val metre = unitM / FINE
        if (closeUp && line.cars) {
            roadLines += RoadLines.Road(world(p), line.halfM, line.rank, line.oneWay, line.part == 0)
            if (line.part == 1 && line.rank >= 7) streets += line
        }
        if (closeUp && line.part > 0) grid.line(IntArray(p.size) { (p[it] / FINE).roundToInt() }, line.halfM / unitM + 1.2f, ROAD)

        val flags = line.lanes or (if (line.unpaved) 8 else 0) or (if (line.part == 2) 16 else 0) or (if (line.part == 0) 32 else 0)
        fun vertex(x: Float, y: Float, nx: Float, ny: Float, side: Int, along: Float, clear: Float) {
            vertices.i16(x.roundToInt())
            vertices.i16(y.roundToInt())
            vertices.i8((nx * 63).roundToInt().coerceIn(-127, 127))
            vertices.i8((ny * 63).roundToInt().coerceIn(-127, 127))
            vertices.i8(side)
            vertices.i8(line.style)
            vertices.f32(along)
            vertices.i8((line.halfM * 4).roundToInt().coerceIn(0, 255))
            vertices.i8((clear * 8).roundToInt().coerceIn(0, 255))
            vertices.i8((line.minPx * 20).roundToInt().coerceIn(0, 255))
            vertices.i8(flags)
        }

        /** A half circle at the end of the line, so ways that meet at an angle have no gap. */
        fun cap(x: Float, y: Float, dx: Float, dy: Float, along: Float) {
            val base = vertices.size / ROAD_STRIDE
            vertex(x, y, 0f, 0f, 0, along, 0f)
            val from = atan2(dx, -dy) // the normal's angle
            for (k in 0..CAP_STEPS) {
                val a = from + Math.PI.toFloat() * k / CAP_STEPS
                vertex(x, y, cos(a), sin(a), 127, along, 0f)
            }
            for (k in 1..CAP_STEPS) indices.triangle(base, base + k, base + k + 1)
        }

        // Lengths, and how far each point is from the nearest junction.
        val along = FloatArray(n)
        for (i in 1 until n) along[i] = along[i - 1] + hypot(p[2 * i] - p[2 * i - 2], p[2 * i + 1] - p[2 * i - 1]) * metre
        if (along[n - 1] < 0.05f) return
        val stops = ArrayList<Float>()
        if (line.cars && line.rank >= 7) for (i in 0 until n) if (key(p[2 * i], p[2 * i + 1]) in junctions) stops += along[i]

        fun clear(at: Float): Float {
            var best = CLEAR_M
            for (s in stops) best = min(best, abs(at - s))
            return best
        }

        // Where the distance to a junction has a corner, the strip needs a point of its own.
        val cuts = ArrayList<Float>()
        for (i in stops.indices) {
            cuts += stops[i] - CLEAR_M
            cuts += stops[i] + CLEAR_M
            if (i > 0) cuts += (stops[i] + stops[i - 1]) / 2
        }
        cuts.sort()

        val round = line.rank >= 2
        fun direction(i: Int): FloatArray { // of the piece from point i to i + 1
            val dx = p[2 * i + 2] - p[2 * i]
            val dy = p[2 * i + 3] - p[2 * i + 1]
            val l = hypot(dx, dy)
            return if (l < 1e-3f) floatArrayOf(1f, 0f) else floatArrayOf(dx / l, dy / l)
        }

        var previous = -1
        fun pair(x: Float, y: Float, nx: Float, ny: Float, at: Float) {
            val base = vertices.size / ROAD_STRIDE
            val free = clear(at)
            vertex(x, y, -nx, -ny, -127, at, free)
            vertex(x, y, nx, ny, 127, at, free)
            if (previous >= 0) {
                indices.triangle(previous, previous + 1, base)
                indices.triangle(previous + 1, base + 1, base)
            }
            previous = base
        }

        var d = direction(0)
        if (round) cap(p[0], p[1], d[0], d[1], 0f)
        pair(p[0], p[1], -d[1], d[0], 0f)
        var cut = 0
        for (i in 1 until n) {
            while (cut < cuts.size && cuts[cut] <= along[i - 1] + 0.3f) cut++
            while (cut < cuts.size && cuts[cut] < along[i] - 0.3f) {
                val t = (cuts[cut] - along[i - 1]) / (along[i] - along[i - 1])
                pair(p[2 * i - 2] + (p[2 * i] - p[2 * i - 2]) * t, p[2 * i - 1] + (p[2 * i + 1] - p[2 * i - 1]) * t, -d[1], d[0], cuts[cut])
                cut++
            }
            if (i == n - 1) {
                pair(p[2 * i], p[2 * i + 1], -d[1], d[0], along[i])
                if (round) cap(p[2 * i], p[2 * i + 1], -d[0], -d[1], along[i])
                break
            }
            val next = direction(i)
            if (d[0] * next[0] + d[1] * next[1] < 0.35f) {
                // A hairpin: two strips with a round corner.
                pair(p[2 * i], p[2 * i + 1], -d[1], d[0], along[i])
                cap(p[2 * i], p[2 * i + 1], -d[0], -d[1], along[i])
                cap(p[2 * i], p[2 * i + 1], next[0], next[1], along[i])
                previous = -1
                pair(p[2 * i], p[2 * i + 1], -next[1], next[0], along[i])
            } else {
                val mx = -d[1] - next[1]
                val my = d[0] + next[0]
                val l = hypot(mx, my)
                // The corner's normal is longer, so the strip keeps its width.
                val stretch = 1 / max((mx * -d[1] + my * d[0]) / l, 0.5f)
                pair(p[2 * i], p[2 * i + 1], mx / l * stretch, my / l * stretch, along[i])
            }
            d = next
        }
    }

    private fun world(p: FloatArray): DoubleArray {
        val scale = id.size / EXTENT / FINE
        return DoubleArray(p.size) { if (it % 2 == 0) id.west + p[it] * scale else id.north + p[it] * scale }
    }

    // ---------------------------------------------------------------- buildings

    private var tallest = 0f

    private class House(val rings: List<IntArray>, val base: Float, val top: Float, val color: Int, val seed: Int, val cell: Int)

    private val houseVertices = VertexWriter(if (closeUp) 1 shl 18 else 16)
    private val houseIndices = IntList(if (closeUp) 1 shl 15 else 16)

    private fun buildings(): Pair<Mesh, IntArray> {
        val cells = IntArray(HOUSE_CELLS * HOUSE_CELLS + 1)
        val layer = tile["building"]
        if (layer != null && closeUp) {
            var cell = 0
            for (h in houses(layer).sortedBy { it.cell }) {
                while (cell < h.cell) cells[++cell] = houseIndices.size
                house(h)
            }
            while (cell < HOUSE_CELLS * HOUSE_CELLS) cells[++cell] = houseIndices.size
        }
        return Mesh.of(houseVertices, HOUSE_STRIDE, houseIndices) to cells
    }

    private fun houses(layer: MvtLayer): List<House> {
        val houses = ArrayList<House>()
        for (f in layer.features) {
            if (f.type != MvtFeature.AREA || f.flag("hide_3d")) continue
            val height = f.number("render_height")?.toFloat() ?: UNKNOWN_HEIGHT
            val base = f.number("render_min_height")?.toFloat() ?: 0f
            val color = color(f.text("colour"))
            for (rings in f.polygons()) {
                val inside = rings.map { clip(scaled(it, layer.extent)) }.filter { it.size >= 6 }
                if (inside.isEmpty()) continue
                val outline = inside[0]
                val x = outline.filterIndexed { i, _ -> i % 2 == 0 }.average().toInt()
                val y = outline.filterIndexed { i, _ -> i % 2 == 1 }.average().toInt()
                val m2 = abs(MvtFeature.area(outline)) / 2f * unitM * unitM
                if (m2 < 4) continue
                val seed = hash(x, y)
                // The map's 5 m means "not known".
                val top = if (height == UNKNOWN_HEIGHT) unknownHeight(m2, seed) else height
                grid.fill(inside, HOUSE)
                tallest = max(tallest, top)
                val cell = (y * HOUSE_CELLS / EXTENT).coerceIn(0, HOUSE_CELLS - 1) * HOUSE_CELLS + (x * HOUSE_CELLS / EXTENT).coerceIn(0, HOUSE_CELLS - 1)
                houses += House(inside, base, max(top, base + 0.5f), color, seed, cell)
            }
        }
        return houses
    }

    /** Most houses have two or three floors, sheds and garages one. */
    private fun unknownHeight(m2: Float, seed: Int): Float {
        val r = (seed and 0xFF) / 255f
        return when {
            m2 < 25 -> 2.6f
            m2 < 60 -> 3.2f + r * 1.5f
            m2 < 400 -> if (r < 0.35f) 4f else if (r < 0.8f) 7f else 10f
            else -> 5f + r * 5f
        }
    }

    /** One corner of house [h]. [u] metres along a wall that is [length] metres long (0: a wall without windows). */
    private fun corner(h: House, x: Float, y: Float, z: Float, nx: Float, ny: Float, nz: Float, u: Float = 0f, length: Float = 0f) {
        val v = houseVertices
        v.i16((x * FINE).roundToInt())
        v.i16((y * FINE).roundToInt())
        v.i16((z * 10).roundToInt().coerceIn(0, 65535))
        v.i16(((h.top - h.base) * 10).roundToInt().coerceIn(0, 65535))
        v.i8((nx * 127).roundToInt())
        v.i8((ny * 127).roundToInt())
        v.i8((nz * 127).roundToInt())
        v.i8(h.seed ushr 8)
        v.i16((u * 10).roundToInt().coerceIn(0, 65535))
        v.i16((length * 10).roundToInt().coerceIn(0, 65535))
        v.i32(h.color)
    }

    private fun house(h: House) {
        for (ring in h.rings) {
            var j = ring.size - 2
            for (i in ring.indices step 2) {
                val ax = ring[j]
                val ay = ring[j + 1]
                val bx = ring[i]
                val by = ring[i + 1]
                j = i
                // Where the tile ends the house goes on: no wall there.
                if ((ax == bx && (ax == 0 || ax == EXTENT)) || (ay == by && (ay == 0 || ay == EXTENT))) continue
                val l = hypot((bx - ax).toFloat(), (by - ay).toFloat())
                if (l < 0.01f) continue
                // Outlines run clockwise as seen on the map (y down), so outside is to their left.
                val nx = (by - ay) / l
                val ny = -(bx - ax) / l
                val length = l * unitM
                val base = houseVertices.size / HOUSE_STRIDE
                corner(h, ax.toFloat(), ay.toFloat(), h.base, nx, ny, 0f, 0f, length)
                corner(h, bx.toFloat(), by.toFloat(), h.base, nx, ny, 0f, length, length)
                corner(h, bx.toFloat(), by.toFloat(), h.top, nx, ny, 0f, length, length)
                corner(h, ax.toFloat(), ay.toFloat(), h.top, nx, ny, 0f, 0f, length)
                houseIndices.triangle(base, base + 1, base + 2)
                houseIndices.triangle(base, base + 2, base + 3)
            }
        }
        val corners = pitched(h)
        if (corners != null) {
            pitchedRoof(h, corners)
            return
        }
        val base = houseVertices.size / HOUSE_STRIDE
        for (i in triangles(h.rings)) houseIndices.add(base + i)
        for (ring in h.rings) for (i in ring.indices step 2) corner(h, ring[i].toFloat(), ring[i + 1].toFloat(), h.top, 0f, 0f, 1f)
    }

    /** The corners of a small house with four of them, where pitched roofs are usual. Null: a flat roof. */
    private fun pitched(h: House): IntArray? {
        if (abs(latitude) < PITCHED_FROM || h.rings.size > 1 || h.top - h.base > 13 || h.base > 0) return null
        val c = corners(h.rings[0]) ?: return null
        val m2 = abs(MvtFeature.area(c)) / 2f * unitM * unitM
        return c.takeIf { m2 in 30f..420f && c.all { v -> v > 0 && v < EXTENT } }
    }

    /** The four corners of an outline that is about a rectangle, else null. */
    private fun corners(ring: IntArray): IntArray? {
        val out = IntList(8)
        val n = ring.size / 2
        for (i in 0 until n) {
            val before = (i + n - 1) % n
            val after = (i + 1) % n
            val ax = (ring[2 * i] - ring[2 * before]).toFloat()
            val ay = (ring[2 * i + 1] - ring[2 * before + 1]).toFloat()
            val bx = (ring[2 * after] - ring[2 * i]).toFloat()
            val by = (ring[2 * after + 1] - ring[2 * i + 1]).toFloat()
            val cross = abs(ax * by - ay * bx) / (hypot(ax, ay) * hypot(bx, by)).coerceAtLeast(1e-3f)
            if (cross < 0.25f) continue // straight on
            if (cross < 0.9f) return null
            out.add(ring[2 * i])
            out.add(ring[2 * i + 1])
        }
        return if (out.size == 8) out.toArray() else null
    }

    /** A ridge along the longer side; the ends upright (a gable) or sloping too (a hip). */
    private fun pitchedRoof(h: House, c: IntArray) {
        val first = hypot((c[2] - c[0]).toFloat(), (c[3] - c[1]).toFloat())
        val second = hypot((c[4] - c[2]).toFloat(), (c[5] - c[3]).toFloat())
        val turned = if (first >= second) 0 else 2
        val x = FloatArray(4) { c[(turned + 2 * it) % 8].toFloat() }
        val y = FloatArray(4) { c[(turned + 2 * it + 1) % 8].toFloat() }
        val short = min(first, second)
        val top = h.top + (short * unitM * 0.36f).coerceIn(1.2f, 4.5f)
        val hip = if (h.seed and 0x30000 == 0) 0.32f * short / max(first, second) else 0f
        // The ridge goes from between corners 1 and 2 to between corners 3 and 0.
        val ex = (x[1] + x[2]) / 2
        val ey = (y[1] + y[2]) / 2
        val fx = (x[3] + x[0]) / 2
        val fy = (y[3] + y[0]) / 2
        val ridge = floatArrayOf(ex + (fx - ex) * hip, ey + (fy - ey) * hip, fx - (fx - ex) * hip, fy - (fy - ey) * hip)
        slope(h, floatArrayOf(x[0], y[0], h.top, x[1], y[1], h.top, ridge[0], ridge[1], top, ridge[2], ridge[3], top))
        slope(h, floatArrayOf(x[2], y[2], h.top, x[3], y[3], h.top, ridge[2], ridge[3], top, ridge[0], ridge[1], top))
        slope(h, floatArrayOf(x[1], y[1], h.top, x[2], y[2], h.top, ridge[0], ridge[1], top))
        slope(h, floatArrayOf(x[3], y[3], h.top, x[0], y[0], h.top, ridge[2], ridge[3], top))
    }

    /** One face of a roof: x, y, z of its corners. An upright one is a piece of wall. */
    private fun slope(h: House, p: FloatArray) {
        // The normal, in metres with y to the south like the map.
        val ux = (p[3] - p[0]) * unitM
        val uy = (p[4] - p[1]) * unitM
        val uz = p[5] - p[2]
        val vx = (p[6] - p[0]) * unitM
        val vy = (p[7] - p[1]) * unitM
        val vz = p[8] - p[2]
        val nx = uy * vz - uz * vy
        val ny = uz * vx - ux * vz
        val nz = ux * vy - uy * vx
        val l = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-6f)
        val upright = abs(nz) / l < 0.1f
        // Outwards: up for a slope; for a gable, away from the house like the wall under it.
        val out = if (upright) (if (nx * (p[4] - p[1]) - ny * (p[3] - p[0]) < 0) -1 else 1) else if (nz < 0) -1 else 1
        val base = houseVertices.size / HOUSE_STRIDE
        for (i in p.indices step 3) {
            corner(h, p[i], p[i + 1], p[i + 2], nx * out / l, ny * out / l, if (upright) 0f else abs(nz) / l)
        }
        for (k in 2 until p.size / 3) houseIndices.triangle(base, base + k - 1, base + k)
    }

    // ---------------------------------------------------------------- how built-up it is

    private fun urban(): ByteArray {
        val block = GRID / URBAN
        val houses = FloatArray(URBAN * URBAN)
        val ways = FloatArray(URBAN * URBAN)
        for (row in 0 until URBAN) for (col in 0 until URBAN) {
            var built = 0
            var road = 0
            for (y in row * block until (row + 1) * block) for (x in col * block until (col + 1) * block) {
                when (grid.cells[y * GRID + x].toInt()) {
                    HOUSE, Cover.BUILT, Cover.YARD, Cover.PLAZA, Cover.APRON -> built++
                    ROAD -> road++
                }
            }
            houses[row * URBAN + col] = built.toFloat() / (block * block)
            ways[row * URBAN + col] = road.toFloat() / (block * block)
        }
        // Many streets close together are a town, also where nobody has drawn its houses yet.
        val near = blur(ways, 3)
        val soft = blur(FloatArray(houses.size) { max(houses[it] * 1.8f, step(0.17f, 0.32f, near[it])).coerceAtMost(1f) }, 1)
        return ByteArray(soft.size) { (soft[it] * 255).roundToInt().coerceIn(0, 255).toByte() }
    }

    private fun blur(from: FloatArray, r: Int): FloatArray = FloatArray(from.size) { i ->
        var sum = 0f
        var count = 0
        for (y in max(0, i / URBAN - r)..min(URBAN - 1, i / URBAN + r)) for (x in max(0, i % URBAN - r)..min(URBAN - 1, i % URBAN + r)) {
            sum += from[y * URBAN + x]
            count++
        }
        sum / count
    }

    private fun step(from: Float, to: Float, v: Float): Float = ((v - from) / (to - from)).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

    private fun urbanAt(urban: ByteArray, x: Float, y: Float): Float {
        val col = (x * URBAN / EXTENT).toInt().coerceIn(0, URBAN - 1)
        val row = (y * URBAN / EXTENT).toInt().coerceIn(0, URBAN - 1)
        return (urban[row * URBAN + col].toInt() and 0xFF) / 255f
    }

    // ---------------------------------------------------------------- trees and lamps

    /** Places for copies of a model; [build] sorts them by kind and square, so only those near the camera are drawn. */
    private class Spots(private val kinds: Int) {
        private val x = IntList(1024)
        private val y = IntList(1024)
        private val rest = IntList(1024)

        /** [packed]: the kind in its lowest byte, then size, turn and tint. */
        fun add(px: Float, py: Float, packed: Int) {
            x.add((px * FINE).roundToInt())
            y.add((py * FINE).roundToInt())
            rest.add(packed)
        }

        fun build(): Instances {
            val place = IntArray(x.size) { (rest[it] and 0xFF) * TREE_CELLS * TREE_CELLS + square(it) }
            val order = (0 until x.size).sortedBy { place[it] }
            val starts = IntArray(kinds * TREE_CELLS * TREE_CELLS + 1)
            val out = VertexWriter(x.size * TREE_STRIDE + 1)
            var at = 0
            order.forEachIndexed { k, i ->
                while (at < place[i]) starts[++at] = k
                out.i16(x[i])
                out.i16(y[i])
                out.i32(rest[i])
            }
            while (at < starts.size - 1) starts[++at] = order.size
            return Instances(out.buffer(), order.size, starts)
        }

        private fun square(i: Int): Int {
            val side = (EXTENT * FINE).toInt()
            return (y[i] * TREE_CELLS / side).coerceIn(0, TREE_CELLS - 1) * TREE_CELLS + (x[i] * TREE_CELLS / side).coerceIn(0, TREE_CELLS - 1)
        }
    }

    private fun trees(urban: ByteArray): Instances {
        val spots = Spots(KINDS)
        val random = Random(id.x * 73_856_093L xor id.y * 19_349_663L)
        val warm = abs(latitude) < 26
        val cold = abs(latitude) > 52

        fun plant(x: Float, y: Float, cover: Int) {
            val r = random.nextInt(100)
            val kind = when {
                cover == Cover.SCRUB || cover == Cover.WETLAND -> BUSH
                cover == Cover.LAND && r < 45 -> BUSH
                warm && r > 82 && cover != Cover.WOOD -> PALM
                (cold && r < 60) || (cover == Cover.WOOD && !warm && r < 30) -> CONIFER
                else -> LEAFY
            }
            val size = 120 + random.nextInt(110)
            spots.add(x, y, kind or (size shl 8) or (random.nextInt(256) shl 16) or (random.nextInt(256) shl 24))
        }

        // Along the streets of towns.
        for (street in streets) {
            if (street.rank > 11) continue
            var next = 6f + random.nextInt(10)
            var side = 1f
            var walked = 0f
            alongside(street) { x, y, nx, ny, from, length ->
                while (next < walked + length) {
                    val t = (next - walked) / length
                    next += 7f + random.nextInt(9)
                    side = -side
                    val off = (street.halfM + 2.6f) / unitM * side
                    val px = x(t) + nx * off
                    val py = y(t) + ny * off
                    val here = grid.at(px, py, HOUSE)
                    val town = urbanAt(urban, px, py)
                    if (here < ROAD && here != Cover.WATER && random.nextFloat() < 0.16f + town * 0.3f) {
                        plant(px, py, if (town > 0.4f) Cover.BUILT else Cover.LAND)
                    }
                }
                walked = from + length
            }
        }

        // In woods, parks and fields: on a loose grid, wherever there's room.
        val step = STEP_M / unitM
        val rows = (EXTENT / step).toInt()
        val woods = grid.cells.count { it.toInt() == Cover.WOOD }.toFloat() / grid.cells.size
        val dense = min(1f, MAX_WOOD / (woods * rows * rows + 1))
        for (row in 0 until rows) for (col in 0 until rows) {
            val x = (col + random.nextFloat()) * step
            val y = (row + random.nextFloat()) * step
            val roll = random.nextFloat()
            val cover = grid.at(x, y, HOUSE)
            val chance = when (cover) {
                Cover.WOOD -> 0.85f * dense
                Cover.GRASS -> 0.13f
                Cover.SCRUB -> 0.3f
                Cover.WETLAND -> 0.12f
                Cover.FARM -> 0.012f
                Cover.BUILT -> 0.09f
                Cover.LAND -> 0.05f - 0.02f * urbanAt(urban, x, y)
                else -> 0f
            }
            if (roll < chance) plant(x, y, cover)
        }
        return spots.build()
    }

    /** Calls [piece] for every straight piece of a street: its points (0..1), its normal, metres walked before, its length. */
    private inline fun alongside(
        street: Line,
        piece: (x: (Float) -> Float, y: (Float) -> Float, nx: Float, ny: Float, from: Float, length: Float) -> Unit,
    ) {
        val p = street.points
        var walked = 0f
        for (i in 2 until p.size step 2) {
            val ax = p[i - 2] / FINE
            val ay = p[i - 1] / FINE
            val dx = p[i] / FINE - ax
            val dy = p[i + 1] / FINE - ay
            val l = hypot(dx, dy)
            if (l < 1e-3f) continue
            piece({ ax + dx * it }, { ay + dy * it }, -dy / l, dx / l, walked, l * unitM)
            walked += l * unitM
        }
    }

    private fun lamps(urban: ByteArray): Instances {
        val spots = Spots(1)
        for (street in streets) {
            if (street.rank < 8) continue
            var next = LAMP_EVERY_M / 2
            alongside(street) { x, y, nx, ny, from, length ->
                while (next < from + length) {
                    val t = (next - from) / length
                    next += LAMP_EVERY_M
                    val off = (street.halfM + 0.7f) / unitM
                    val px = x(t) + nx * off
                    val py = y(t) + ny * off
                    if (px < 0 || py < 0 || px >= EXTENT || py >= EXTENT || grid.at(px, py, HOUSE) == HOUSE || urbanAt(urban, px, py) < 0.3f) continue
                    // Which way its arm points (over the road), clockwise from east as seen on the map.
                    val angle = ((atan2(-ny, -nx) / (2 * Math.PI) + 1) % 1 * 256).roundToInt() and 0xFF
                    spots.add(px, py, angle shl 16)
                }
            }
        }
        return spots.build()
    }

    // ---------------------------------------------------------------- names

    private fun names(): List<RoadLines.Name> {
        if (!closeUp) return emptyList()
        val layer = tile["transportation_name"] ?: return emptyList()
        val out = ArrayList<RoadLines.Name>()
        for (f in layer.features) {
            if (f.type != MvtFeature.LINES) continue
            val rank = NAME_RANK[f.text("class")] ?: continue
            val name = name(f)
            val ref = f.text("ref")
            if (name == null && ref == null) continue
            for (p in f.parts()) if (p.size >= 4) out += RoadLines.Name(world(fine(scaled(p, layer.extent))), name, ref, rank)
        }
        return out
    }

    private fun name(f: MvtFeature): String? =
        (f.text("name:en") ?: f.text("name_en") ?: f.text("name:latin") ?: f.text("name"))?.trim()?.ifEmpty { null }

    /** The cities, towns, villages and parts of town, also some way beyond the tile's edges. */
    fun places(): List<MapLabel> {
        val layer = tile["place"] ?: return emptyList()
        val out = ArrayList<MapLabel>()
        for (f in layer.features) {
            val kind = when (f.text("class")) {
                "city" -> MapLabel.Kind.CITY
                "town" -> MapLabel.Kind.TOWN
                "village", "hamlet" -> MapLabel.Kind.VILLAGE
                "suburb", "quarter", "neighbourhood" -> MapLabel.Kind.SUBURB
                else -> continue
            }
            val p = f.parts().firstOrNull() ?: continue
            val text = name(f) ?: continue
            out += MapLabel(text, kind, id.west + p[0].toDouble() / layer.extent * id.size, id.north + p[1].toDouble() / layer.extent * id.size, f.number("rank")?.toInt() ?: 20)
        }
        return out
    }

    private fun labels(): List<MapLabel> {
        val out = ArrayList<MapLabel>()
        fun put(layer: MvtLayer, f: MvtFeature, kind: MapLabel.Kind, rank: Int, text: String?) {
            val p = f.parts().firstOrNull() ?: return
            val x = p[0].toDouble() / layer.extent
            val y = p[1].toDouble() / layer.extent
            if (text == null || x < 0 || y < 0 || x >= 1 || y >= 1) return
            out += MapLabel(text, kind, id.west + x * id.size, id.north + y * id.size, rank)
        }
        // (The ones beyond the edge are in the neighbours, too.)
        places().filterTo(out) { it.x >= id.west && it.y >= id.north && it.x < id.west + id.size && it.y < id.north + id.size }
        tile["mountain_peak"]?.let { l ->
            for (f in l.features) put(l, f, MapLabel.Kind.PEAK, 30, name(f)?.let { n -> f.number("ele")?.let { "$n ${it.roundToInt()} m" } ?: n })
        }
        if (!closeUp) return out
        tile["poi"]?.let { l ->
            for (f in l.features) {
                val sub = f.text("subclass")
                val (kind, most) = when (f.text("class")) {
                    "fuel" -> if (sub == "fuel") MapLabel.Kind.FUEL to 400 else continue
                    "hospital" -> if (sub == "hospital") MapLabel.Kind.HOSPITAL to 200 else continue
                    "railway" -> if (sub == "station") MapLabel.Kind.STATION to 200 else continue
                    "restaurant", "cafe", "fast_food" -> MapLabel.Kind.FOOD to 6
                    "attraction", "museum", "castle", "monument", "stadium", "zoo", "aquarium", "town_hall", "theatre" -> MapLabel.Kind.SIGHT to 12
                    "place_of_worship", "lodging", "college", "police", "shop", "mall" -> MapLabel.Kind.OTHER to 5
                    else -> continue
                }
                val rank = f.number("rank")?.toInt() ?: 99
                if (rank <= most) put(l, f, kind, 40 + rank, name(f) ?: if (kind == MapLabel.Kind.FUEL) "Fuel" else null)
            }
        }
        tile["transportation_name"]?.let { l ->
            val longest = HashMap<String, Pair<IntArray, Int>>() // the longest stretch of each name
            for (f in l.features) {
                if (f.type != MvtFeature.LINES) continue
                val rank = NAME_RANK[f.text("class")] ?: continue
                val text = name(f) ?: f.text("ref") ?: continue
                for (p in f.parts()) if (length(p) > (longest[text]?.first?.let(::length) ?: 0f)) longest[text] = p to rank
            }
            for ((text, found) in longest) {
                val (p, rank) = found
                if (length(p) * unitM < 70) continue
                val (x, y) = middle(p)
                if (x < 0 || y < 0 || x >= l.extent || y >= l.extent) continue
                out += MapLabel(text, MapLabel.Kind.ROAD, id.west + x / l.extent * id.size, id.north + y / l.extent * id.size, 60 - rank)
            }
        }
        return out
    }

    private fun length(p: IntArray): Float {
        var sum = 0f
        for (i in 2 until p.size step 2) sum += hypot((p[i] - p[i - 2]).toFloat(), (p[i + 1] - p[i - 1]).toFloat())
        return sum
    }

    private fun middle(p: IntArray): Pair<Double, Double> {
        var left = length(p) / 2
        for (i in 2 until p.size step 2) {
            val l = hypot((p[i] - p[i - 2]).toFloat(), (p[i + 1] - p[i - 1]).toFloat())
            if (l >= left && l > 0) {
                val t = left / l
                return (p[i - 2] + (p[i] - p[i - 2]) * t).toDouble() to (p[i - 1] + (p[i + 1] - p[i - 1]) * t).toDouble()
            }
            left -= l
        }
        return p[0].toDouble() to p[1].toDouble()
    }

    // ---------------------------------------------------------------- helpers

    private fun scaled(p: IntArray, extent: Int): IntArray =
        if (extent == EXTENT) p else IntArray(p.size) { (p[it].toLong() * EXTENT / extent).toInt() }

    private fun triangles(rings: List<IntArray>): List<Int> {
        val data = DoubleArray(rings.sumOf { it.size })
        val holes = IntArray(rings.size - 1)
        var at = 0
        rings.forEachIndexed { k, ring ->
            if (k > 0) holes[k - 1] = at / 2
            for (v in ring) data[at++] = v.toDouble()
        }
        return Earcut.earcut(data, if (holes.isEmpty()) null else holes, 2)
    }

    /** The part of an outline that's in the tile (its neighbours have the rest). */
    private fun clip(ring: IntArray): IntArray {
        if (ring.all { it in 0..EXTENT }) return ring
        var p = ring
        for (side in 0 until 4) {
            val axis = side and 1
            val low = side < 2
            val limit = if (low) 0 else EXTENT
            val out = IntList(p.size + 8)
            var j = p.size - 2
            for (i in p.indices step 2) {
                val a = p[j + axis]
                val b = p[i + axis]
                val aIn = if (low) a >= 0 else a <= EXTENT
                val bIn = if (low) b >= 0 else b <= EXTENT
                if (aIn != bIn) {
                    val t = (limit - a).toDouble() / (b - a)
                    val other = (p[j + 1 - axis] + (p[i + 1 - axis] - p[j + 1 - axis]) * t).roundToInt()
                    out.add(if (axis == 0) limit else other)
                    out.add(if (axis == 0) other else limit)
                }
                if (bIn) {
                    out.add(p[i])
                    out.add(p[i + 1])
                }
                j = i
            }
            p = out.toArray()
            if (p.size < 6) return IntArray(0)
        }
        return p
    }

    /** "#a1b2c3" with red in the lowest byte (the order the vertices need), 0 for none. */
    private fun color(text: String?): Int {
        val rgb = text?.removePrefix("#")?.takeIf { it.length == 6 }?.toIntOrNull(16) ?: return 0
        return (0xFF shl 24) or ((rgb and 0xFF) shl 16) or (rgb and 0xFF00) or (rgb ushr 16)
    }

    private fun hash(x: Int, y: Int): Int {
        var h = (id.x * 4096 + x) * 374_761_393 + (id.y * 4096 + y) * 668_265_263
        h = (h xor (h ushr 13)) * 1_274_126_177
        return h xor (h ushr 16)
    }

    companion object {
        const val EXTENT = 4096
        /** Roads and houses are placed to a seventh of a tile unit (about 9 cm). */
        const val FINE = 7f
        const val FLAT_STRIDE = 8
        const val ROAD_STRIDE = 16
        const val HOUSE_STRIDE = 20
        const val TREE_STRIDE = 8
        /** Trees and lamps are sorted into 16 × 16 squares, houses into 4 × 4. */
        const val TREE_CELLS = 16
        const val HOUSE_CELLS = 4
        const val URBAN = 64
        const val LAMP_EVERY_M = 32f
        const val LEAFY = 0
        const val CONIFER = 1
        const val PALM = 2
        const val BUSH = 3
        const val KINDS = 4

        /** Beyond this distance from a junction the lane markings are complete. */
        private const val CLEAR_M = 24f
        private const val CORNER_M = 14f
        private const val CAP_STEPS = 7
        private const val GRID = 512
        private const val ROAD = 40
        private const val HOUSE = 41
        private const val STEP_M = 9f
        private const val MAX_WOOD = 9_000f
        private const val UNKNOWN_HEIGHT = 5f
        /** Closer to the equator most roofs are flat. */
        private const val PITCHED_FROM = 36.0

        private val BUILT_UP = setOf("residential", "suburb", "quarter", "neighbourhood", "commercial", "retail")
        private val SCRUB = setOf("scrub", "heath", "shrubbery", "fell", "tundra")
        private val NAME_RANK = mapOf(
            "motorway" to 12, "trunk" to 11, "primary" to 10, "secondary" to 9, "tertiary" to 8, "minor" to 7, "busway" to 6, "service" to 5, "track" to 4,
        )
        private val NO_INSTANCES = Instances(ByteBuffer.allocateDirect(1), 0, IntArray(KINDS * TREE_CELLS * TREE_CELLS + 1))
    }
}
