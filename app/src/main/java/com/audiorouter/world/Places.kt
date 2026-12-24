package com.audiorouter.world

import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Where something is: the part of town (or village), and the city around it. */
data class PlaceName(val local: String?, val city: String?) {
    /** "Chaillot, Paris". */
    val full: String get() = listOfNotNull(local, city).distinct().joinToString(", ")

    /** One name for it: the part of town, or from [far] away the city. */
    fun short(far: Boolean = false): String = (if (far) city ?: local else local ?: city).orEmpty()
}

/** Says where a point is in a word or two, from the names on the map. */
internal object Places {
    /** How far from its middle a name still fits, in metres. */
    private val REACH = mapOf(
        MapLabel.Kind.TOWN to 8_000.0,
        MapLabel.Kind.VILLAGE to 4_500.0,
        MapLabel.Kind.SUBURB to 2_600.0,
    )

    /** What's called a town is bigger than a suburb: it may be further away and still be nearer. */
    private const val TOWN_WEIGHT = 0.6

    /** From the middle of a capital to where it ends. */
    private const val CAPITAL_M = 13_900.0
    /** A city's name still fits this many times as far from its middle as it's big. */
    private const val CITY_REACH = 2.0

    /** Roughly how far a city goes from its middle. [rank]: its importance on the map, 1 for a capital. */
    private fun cityM(rank: Int): Double = max(4_500.0, CAPITAL_M - 1_100.0 * (rank - 1))

    /** [knownM]: at least this far around the point, all names are among the [labels]. */
    fun of(labels: List<MapLabel>, x: Double, y: Double, knownM: Double): PlaceName? {
        val metres = Mercator.metres(y)
        var local: String? = null
        var localBest = Double.MAX_VALUE
        var city: String? = null
        var cityBest = Double.MAX_VALUE
        for (l in labels) {
            if (l.kind == MapLabel.Kind.CITY) {
                // The outskirts of a big city lie closer to the middle of the small one next to it.
                val part = hypot(l.x - x, l.y - y) * metres / cityM(l.rank)
                if (part < cityBest) {
                    cityBest = part
                    city = l.text
                }
                continue
            }
            val reach = REACH[l.kind] ?: continue
            val east = abs(l.x - x) * metres
            val north = abs(l.y - y) * metres
            if (east > reach || north > reach) continue
            val d = hypot(east, north)
            if (d > reach) continue
            val weighted = if (l.kind == MapLabel.Kind.TOWN) d * TOWN_WEIGHT else d
            if (weighted < localBest) {
                localBest = weighted
                local = l.text
            }
        }
        // Too far out, or a bigger city could lie beyond what's known here: better none than a wrong one.
        if (cityBest > min(CITY_REACH, knownM / CAPITAL_M)) city = null
        return if (local == null && city == null) null else PlaceName(local, city)
    }

    /** "north", "north-east", … for compass degrees. */
    fun direction(degrees: Float): String = NAMES[Math.floorMod(Math.round(degrees / 45f), 8)]

    private val NAMES = listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")
}

/**
 * Names of places along a ride, from the same map as the 3D one: a single small tile has every
 * village and part of town for 20 km. Not for the main thread.
 */
internal class PlaceNames(private val tiles: TileBytes) {
    private val known = object : LinkedHashMap<TileId, List<MapLabel>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<TileId, List<MapLabel>>) = size > 12
    }

    /** Null: nothing with a name around there. Throws [IOException] without internet. */
    fun at(lat: Double, lng: Double): PlaceName? {
        val x = Mercator.x(lng)
        val y = Mercator.y(lat)
        val id = TileId.at(x, y, ZOOM)
        val labels = synchronized(known) { known[id] } ?: read(id).also { synchronized(known) { known[id] = it } }
        // A tile has the names for its own width beyond its edges, too.
        val edge = minOf(x - id.west, id.west + id.size - x, y - id.north, id.north + id.size - y)
        return Places.of(labels, x, y, (edge + id.size) * Mercator.metres(y))
    }

    private fun read(id: TileId): List<MapLabel> {
        val bytes = tiles.get(id) ?: return emptyList()
        return try {
            TileMesher(id, MvtTile.read(TileStore.unpacked(bytes))).places()
        } catch (_: RuntimeException) {
            emptyList() // a damaged tile
        }
    }

    private companion object {
        const val ZOOM = 11
    }
}

/** The place name for someone on the move. It never waits: names are looked up on a thread of its own. */
internal class Whereabouts(tiles: TileBytes) {
    private val names = PlaceNames(tiles)
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "map-names").apply { isDaemon = true } }
    private val busy = AtomicBoolean()
    private var x = 0.0
    private var y = 0.0
    @Volatile private var found: PlaceName? = null
    @Volatile private var notBefore = 0L

    /** The name that was found last; the one for right here is on its way. */
    fun at(x: Double, y: Double, now: Long): PlaceName? {
        // Someone else, far away: the old name would be wrong.
        if (hypot(x - this.x, y - this.y) * Mercator.metres(y) > FAR_M) found = null
        this.x = x
        this.y = y
        if (now >= notBefore && busy.compareAndSet(false, true)) {
            try {
                worker.execute {
                    try {
                        found = names.at(Mercator.lat(y), Mercator.lng(x))
                    } catch (_: IOException) {
                        notBefore = now + 15_000 // no internet
                    } finally {
                        busy.set(false)
                    }
                }
            } catch (_: RejectedExecutionException) {
                // Closed.
            }
        }
        return found
    }

    fun close() {
        worker.shutdownNow()
    }

    private companion object {
        const val FAR_M = 2_500.0
    }
}
