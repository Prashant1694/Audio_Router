package com.audiorouter.ride.track

import android.app.Application
import com.audiorouter.ride.Place
import com.audiorouter.world.Mercator
import com.audiorouter.world.PlaceName
import com.audiorouter.world.PlaceNames
import com.audiorouter.world.TestTile
import com.audiorouter.world.TestTiles
import com.audiorouter.world.TileId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Finished rides: their reports, their names, and forgetting them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RideHistoryTest {
    private val store = RideStore(RuntimeEnvironment.getApplication(), null)
    private val town = TestRide.town()
    private val points = town.recorded()
    private val saved = ArrayList<Place>()

    // The ride starts in Chaillot and ends some kilometres further south-east.
    private val start = points.first()
    private val end = points.last()

    private class Named(val near: TrackPoint, val metresEast: Double, val kind: String, val name: String)

    /** A map with these names on it, on whatever tiles they are. */
    private fun mapWith(vararg names: Named): Map<TileId, ByteArray> {
        fun x(n: Named) = Mercator.x(n.near.lng) + n.metresEast / Mercator.metres(Mercator.y(n.near.lat))
        fun y(n: Named) = Mercator.y(n.near.lat)
        return names.groupBy { TileId.at(x(it), y(it), 11) }.mapValues { (id, here) ->
            val tile = TestTile()
            for (n in here) {
                tile.point("place", ((x(n) - id.west) / id.size * 4096).toInt(), ((y(n) - id.north) / id.size * 4096).toInt(), "class" to n.kind, "name" to n.name)
            }
            tile.bytes()
        }
    }

    private val tiles = TestTiles(
        mapWith(Named(start, 200.0, "suburb", "Chaillot"), Named(start, 900.0, "city", "Paris"), Named(end, -150.0, "town", "Vincennes")),
    )
    private val history = RideHistory(store, CoroutineScope(Dispatchers.Unconfined), PlaceNames(tiles)) { saved }

    @After
    fun close() = store.close()

    private fun ride(id: String, points: List<TrackPoint> = this.points, startedAt: Long = points.first().t) {
        store.begin(id, startedAt)
        points.chunked(30).forEachIndexed { i, piece -> store.savePiece(id, i, piece, done = true) }
        store.finish(id, points.last().t, RideSummary.of(RideStats.of(points)))
    }

    @Test
    fun theNewestRideComesFirst() = runBlocking {
        ride("old", startedAt = 1000)
        ride("new", startedAt = 2000)
        history.refresh()
        assertEquals(listOf("new", "old"), history.rides.filterNotNull().first().map { it.id })
    }

    @Test
    fun aReportHasEverything() = runBlocking {
        ride("a")
        store.addEvent("a", RideEvent(start.t + 5000, RideEvent.Kind.CALL, "Ben, 2 min"))
        val report = history.report("a")!!
        assertEquals(town.distanceM, report.stats.distanceM, town.distanceM * 0.01)
        assertEquals("Ben, 2 min", report.events.single().detail)
        assertNull("no such ride", history.report("b"))
        store.begin("on the way", 5000)
        assertNull("not over yet", history.report("on the way"))
    }

    @Test
    fun aRideIsCalledAfterItsPlaces() = runBlocking {
        ride("a")
        assertEquals("Morning ride", RideSummary.nameFor(1_782_021_600_000L, java.time.ZoneId.of("Europe/Paris")))
        val report = history.report("a")!!
        assertTrue(history.nameEnds(report))
        assertEquals("Chaillot to Vincennes", store.ride("a")!!.title)
        assertEquals("Chaillot to Vincennes", history.rides.value!!.single().title)
        // Your own name for it stays, and can be taken back.
        history.rename("a", "  To the lake ")
        assertEquals("To the lake", store.ride("a")!!.title)
        history.rename("a", " ")
        assertEquals("Chaillot to Vincennes", store.ride("a")!!.title)
        assertEquals("the numbers are still there", town.distanceM, store.ride("a")!!.summary!!.distanceM, town.distanceM * 0.01)
    }

    @Test
    fun yourOwnPlacesComeFirst() = runBlocking {
        ride("a")
        saved += Place("Home", start.lat, start.lng)
        history.nameEnds(history.report("a")!!)
        assertEquals("Home to Vincennes", store.ride("a")!!.title)
        assertEquals("Home", history.placeAt(start.lat, start.lng))
        assertEquals("Vincennes", history.placeAt(end.lat, end.lng))
    }

    @Test
    fun withoutInternetItsNamedLater() = runBlocking {
        ride("a")
        tiles.online = false
        assertFalse(history.nameEnds(history.report("a")!!))
        assertNull(history.placeAt(end.lat, end.lng))
        assertNull(store.ride("a")!!.summary!!.from)
        tiles.online = true
        assertTrue(history.nameEnds(history.report("a")!!))
        assertEquals("Chaillot to Vincennes", store.ride("a")!!.title)
    }

    @Test
    fun aDeletedRideIsGone() = runBlocking {
        ride("a")
        ride("b", startedAt = 2000)
        history.refresh()
        history.delete("a")
        assertEquals(listOf("b"), history.rides.value!!.map { it.id })
        assertNull(history.report("a"))
        assertTrue(store.points("a").isEmpty())
        assertNotNull(history.report("b"))
    }

    @Test
    fun endsOfARide() {
        val chaillot = PlaceName("Chaillot", "Paris")
        val lyon = PlaceName("Bellecour", "Lyon")
        assertEquals("round trip", Ends("Chaillot", "Chaillot"), Ends.of(chaillot, chaillot, 80.0, 12_000.0))
        assertEquals("just down the street", Ends("Chaillot", null), Ends.of(chaillot, chaillot, 310.0, 340.0))
        assertEquals("a few streets away", Ends("Chaillot", null), Ends.of(chaillot, chaillot, 900.0, 12_000.0))
        assertEquals("city to city", Ends("Paris", "Lyon"), Ends.of(chaillot, lyon, 390_000.0, 470_000.0))
        assertEquals("far, but in one city", Ends("Chaillot", "Auteuil"), Ends.of(chaillot, PlaceName("Auteuil", "Paris"), 26_000.0, 40_000.0))
        assertEquals("one end unknown", Ends("Chaillot", null), Ends.of(null, chaillot, 5000.0, 7000.0))
        assertNull(Ends.of(null, null, 5000.0, 7000.0))
    }
}
