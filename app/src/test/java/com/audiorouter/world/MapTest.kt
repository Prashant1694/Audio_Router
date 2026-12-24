package com.audiorouter.world

import java.io.IOException
import java.time.Instant
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The map: its squares, its tiles, and what places are called. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class MapTest {
    // ---------------------------------------------------------------- squares

    @Test
    fun placesGoToTheFlatMapAndBack() {
        for ((lat, lng) in listOf(0.0 to 0.0, 48.8738 to 2.2950, 26.9239 to 75.8267, -33.86 to 151.21, 64.1 to -21.9)) {
            assertEquals(lat, Mercator.lat(Mercator.y(lat)), 1e-9)
            assertEquals(lng, Mercator.lng(Mercator.x(lng)), 1e-9)
        }
        // One degree north is 111 km everywhere, one degree east less and less.
        val y = Mercator.y(48.0)
        assertEquals(111_300.0, (y - Mercator.y(49.0)) * Mercator.metres(Mercator.y(48.5)), 300.0)
        assertEquals(74_490.0, (Mercator.x(3.0) - Mercator.x(2.0)) * Mercator.metres(y), 100.0)
    }

    @Test
    fun squaresHaveParentsAndChildren() {
        val id = TileId.at(Mercator.x(2.2950), Mercator.y(48.8738), 14)
        assertEquals(TileId(14, 8296, 5635), id)
        assertTrue(id.parent!!.contains(id))
        assertTrue(id in id.parent!!.children())
        assertFalse(TileId(14, 8297, 5635).contains(id))
        assertNull(TileId(0, 0, 0).parent)
    }

    // ---------------------------------------------------------------- the sun

    @Test
    fun theSunIsWhereItShouldBe() {
        // Paris at midsummer: noon is at about 13:51 summer time, 64.6° high, in the south.
        val noon = Sun.at(Instant.parse("2026-06-21T11:52:00Z").toEpochMilli(), 48.8738, 2.2950)
        assertEquals(64.6, noon.elevation, 0.4)
        assertEquals(180.0, noon.azimuth, 2.0)
        // Sunset there at 21:58 in the north-west.
        val evening = Sun.at(Instant.parse("2026-06-21T19:58:00Z").toEpochMilli(), 48.8738, 2.2950)
        assertEquals(-0.8, evening.elevation, 0.5)
        assertEquals(308.0, evening.azimuth, 2.0)
        // Jaipur in December: morning sun in the south-east.
        val morning = Sun.at(Instant.parse("2026-12-20T03:30:00Z").toEpochMilli(), 26.9239, 75.8267)
        assertTrue("$morning", morning.elevation in 15.0..25.0 && morning.azimuth in 120.0..135.0)
    }

    @Test
    fun lampsAreOnAtNightOnly() {
        val lat = 48.8738
        val lng = 2.2950
        assertEquals(0f, Light.at(Instant.parse("2026-06-21T12:00:00Z").toEpochMilli(), lat, lng).night, 0f)
        val night = Light.at(Instant.parse("2026-06-21T23:30:00Z").toEpochMilli(), lat, lng)
        assertEquals(1f, night.night, 0f)
        assertTrue("the camera opens wider at night", night.exposure > 1.2f)
    }

    // ---------------------------------------------------------------- tiles

    private fun town() = TestTile()
        .line("transportation", intArrayOf(0, 2048, 2048, 2048, 4096, 2048), "class" to "primary")
        .line("transportation", intArrayOf(2048, 0, 2048, 4096), "class" to "minor", "oneway" to 1)
        .line("transportation_name", intArrayOf(0, 2048, 4096, 2048), "class" to "primary", "name" to "Long Street", "ref" to "D 7")
        .area("building", listOf(intArrayOf(2200, 2200, 2300, 2200, 2300, 2300, 2200, 2300)), "render_height" to 12)
        .area("landcover", listOf(intArrayOf(0, 0, 1000, 0, 1000, 1000, 0, 1000), intArrayOf(400, 400, 400, 600, 600, 600, 600, 400)), "class" to "wood", "subclass" to "forest")
        .area("water", listOf(intArrayOf(3000, 3000, 3600, 3000, 3600, 3600, 3000, 3600)), "class" to "lake")
        .bytes()

    @Test
    fun aTileIsRead() {
        val tile = MvtTile.read(town())
        assertEquals(setOf("transportation", "transportation_name", "building", "landcover", "water"), tile.names)
        val roads = tile["transportation"]!!
        assertEquals(4096, roads.extent)
        assertEquals("primary", roads.features[0].text("class"))
        assertNull(roads.features[0].text("oneway"))
        assertTrue(roads.features[1].flag("oneway"))
        assertEquals(listOf(0, 2048, 2048, 2048, 4096, 2048), roads.features[0].parts().single().toList())
        val wood = tile["landcover"]!!.features.single().polygons().single()
        assertEquals("the outline and its clearing", 2, wood.size)
        assertEquals(12.0, tile["building"]!!.features.single().number("render_height")!!, 0.0)
    }

    @Test
    fun aDamagedTileIsRefusedNotGuessed() {
        val good = town()
        assertThrows(IllegalArgumentException::class.java) { MvtTile.read(good.copyOf(good.size - 7)) }
        assertThrows(IllegalArgumentException::class.java) { MvtTile.read("<html>Sign in to the Wi-Fi</html>".toByteArray()) }
        assertEquals("the open sea", emptySet<String>(), MvtTile.read(ByteArray(0)).names)
    }

    @Test
    fun aTileBecomesALandscape() {
        val id = TileId(14, 8296, 5635)
        val ready = TileStore.make(id, town())
        val mesh = ready.mesh
        assertTrue("ground", mesh.flat.indexCount > 0)
        assertTrue("roads", mesh.roads.indexCount > 0)
        assertTrue("a house", mesh.buildings.indexCount > 0)
        assertTrue("trees in the wood", mesh.trees.count > 20)
        assertTrue("12 m or a little more with its roof: ${mesh.tallest}", mesh.tallest in 11f..18f)
        // The roads as lines, on the world map.
        val road = mesh.lines.roads.first { it.rank == 10 }
        assertEquals(id.west, road.points[0], 1e-9)
        assertEquals(id.north + id.size / 2, road.points[1], 1e-9)
        assertEquals(1, mesh.lines.roads.first { it.rank == 7 }.oneWay)
        assertEquals("Long Street", mesh.lines.names.single().name)
        // Also from far away, where it's a small square among many.
        assertTrue(TileStore.make(TileId(9, 259, 176), town()).mesh.flat.indexCount > 0)
    }

    @Test
    fun whatWasThrownAwayComesAgain() {
        val id = TileId(14, 8296, 5635)
        val store = TileStore(TestTiles(mapOf(id to town())))
        fun next(): TileId? {
            val until = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < until) store.take()?.let { return it.mesh.id } ?: Thread.sleep(5)
            return null
        }
        try {
            store.want(listOf(id))
            assertEquals(id, next())
            Thread.sleep(100)
            // The graphics chip has lost everything: the same view needs it anew.
            store.forget(id)
            store.want(listOf(id))
            assertEquals(id, next())
        } finally {
            store.close()
        }
    }

    // ---------------------------------------------------------------- what places are called

    private val at = TileId.at(Mercator.x(75.8267), Mercator.y(26.9239), 11)

    /** A tile around a public square: a city, two of its parts and a town next to it. */
    private fun names() = TestTile()
        .point("place", 2000, 2000, "class" to "city", "name" to "Jaipur", "rank" to 4)
        .point("place", 2200, 1900, "class" to "suburb", "name" to "Ramganj", "rank" to 12)
        .point("place", 1700, 2100, "class" to "suburb", "name" to "Bani Park", "rank" to 12)
        .point("place", 3500, 700, "class" to "town", "name" to "Amer", "rank" to 9)
        .bytes()

    private fun lat(y: Int) = Mercator.lat(at.north + y / 4096.0 * at.size)
    private fun lng(x: Int) = Mercator.lng(at.west + x / 4096.0 * at.size)

    @Test
    fun theNearestNameWins() {
        val names = PlaceNames(TestTiles(mapOf(at to names())))
        assertEquals(PlaceName("Ramganj", "Jaipur"), names.at(lat(1920), lng(2180)))
        assertEquals("Bani Park, Jaipur", names.at(lat(2100), lng(1720))!!.full)
        assertEquals("Amer", names.at(lat(720), lng(3480))!!.local)
        val far = names.at(lat(1920), lng(2180))!!
        assertEquals("Ramganj", far.short())
        assertEquals("Jaipur", far.short(far = true))
    }

    /** The city around a public square, of [cities]: their names, importance and how far east of it they are, in metres. */
    private fun cityOf(knownM: Double, vararg cities: Triple<String, Int, Double>): String? {
        val x = Mercator.x(75.8267)
        val y = Mercator.y(26.9239)
        return Places.of(cities.map { (name, rank, east) -> MapLabel(name, MapLabel.Kind.CITY, x + east / Mercator.metres(y), y, rank) }, x, y, knownM)?.city
    }

    @Test
    fun aBigCityReachesFurtherThanASmallOne() {
        assertEquals("the outskirts belong to it", "Big", cityOf(30_000.0, Triple("Big", 1, 8_000.0), Triple("Small", 11, -4_000.0)))
        assertEquals("Small", cityOf(30_000.0, Triple("Big", 1, 13_000.0), Triple("Small", 11, -1_500.0)))
        assertNull("in the country", cityOf(60_000.0, Triple("Small", 11, 15_000.0)))
    }

    @Test
    fun noCityIsBetterThanAWrongOne() {
        // A bigger one could be just beyond what's known around here.
        assertNull(cityOf(9_000.0, Triple("Small", 11, 4_000.0)))
        assertEquals("Small", cityOf(9_000.0, Triple("Small", 11, 1_000.0)))
    }

    @Test
    fun aTileIsAskedForOnce() {
        val tiles = TestTiles(mapOf(at to names()))
        val names = PlaceNames(tiles)
        repeat(5) { names.at(lat(1900 + it * 20), lng(2100)) }
        assertEquals(listOf(at), tiles.asked)
        tiles.online = false
        assertEquals("known already", "Ramganj", names.at(lat(1920), lng(2180))!!.local)
        assertThrows(IOException::class.java) { names.at(48.8738, 2.2950) }
        tiles.online = true
        assertNull("nothing there", names.at(48.8738, 2.2950))
    }

    @Test
    fun directionsHaveNames() {
        assertEquals("north", Places.direction(0f))
        assertEquals("north", Places.direction(359f))
        assertEquals("north-east", Places.direction(40f))
        assertEquals("west", Places.direction(270f))
    }

    // ---------------------------------------------------------------- roads

    /** Metres from the road's middle, positive to the right of the way ridden. */
    private fun side(lat: Double, x: Int, off: Double, heading: Float): Float? {
        val id = TileId.at(Mercator.x(2.2950), Mercator.y(lat), 14)
        val roads = Roads()
        roads.add(id, RoadGrid(id, TileStore.make(id, town()).mesh.lines))
        val px = id.west + x / 4096.0 * id.size
        val py = id.north + 0.5 * id.size
        val metres = Mercator.metres(py)
        val found = RoadFinder.Found()
        // [off] metres to the north of a road that runs east and west.
        if (!roads.onto(px, py - off / metres, heading, found)) return null
        assertEquals("the road is where it is", -off, found.north.toDouble(), 0.05)
        return found.side
    }

    @Test
    fun aRiderIsPutOnTheRoad() {
        assertEquals("north of it, going west: on the right", 3f, side(48.8738, 3000, 3.0, 270f)!!, 0.05f)
        assertEquals("the same place going east: on the left", -3f, side(48.8738, 3000, 3.0, 90f)!!, 0.05f)
        assertNull("too far away", side(48.8738, 3000, 40.0, 90f))
        assertNull("across it, on no road", side(48.8738, 3000, 12.0, 0f))
    }

    @Test
    fun theyRideOnTheirSideOfTheRoad() {
        assertTrue("India", Roads.isLeftHand(26.92, 75.83))
        assertTrue("Britain", Roads.isLeftHand(51.5, -0.12))
        assertTrue("Australia", Roads.isLeftHand(-33.86, 151.21))
        assertFalse("France", Roads.isLeftHand(48.87, 2.29))
        assertFalse("USA", Roads.isLeftHand(40.7, -74.0))
        assertFalse("China", Roads.isLeftHand(39.9, 116.4))
    }

    @Test
    fun roadsHaveNames() {
        val id = TileId(14, 8296, 5635)
        val roads = Roads()
        roads.add(id, RoadGrid(id, TileStore.make(id, town()).mesh.lines))
        val y = id.north + 0.5 * id.size
        assertEquals("Long Street", roads.nameAt(id.west + 0.7 * id.size, y, 90f))
        assertNull("in the fields", roads.nameAt(id.west + 0.7 * id.size, id.north + 0.3 * id.size, 90f))
        roads.remove(id)
        assertNull(roads.nameAt(id.west + 0.7 * id.size, y, 90f))
    }

    @Test
    fun speedColoursGetLighterAndLighter() {
        fun light(rgb: Int) = Palette.linear(rgb).let { (r, g, b) -> 0.2126 * r + 0.7152 * g + 0.0722 * b }
        val steps = SpeedRamp.COLORS.map(::light)
        assertEquals(steps.sorted(), steps)
        assertTrue(steps.zipWithNext().all { (a, b) -> abs(b - a) > 0.02 && hypot(a, b) > 0 })
    }
}
