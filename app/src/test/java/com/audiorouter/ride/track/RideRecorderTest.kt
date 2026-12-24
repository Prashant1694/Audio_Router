package com.audiorouter.ride.track

import android.app.Application
import com.audiorouter.ride.Locator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Recording a ride, from GPS fixes to the history, also when the app is closed on the way. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RideRecorderTest {
    private val store = RideStore(RuntimeEnvironment.getApplication(), null)
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val ride = TestRide.town()

    private fun recorder() = RideRecorder(store, scope, Dispatchers.Unconfined)

    private fun TrackPoint.toFix() = Locator.Fix(
        lat, lng, acc, speed, bearing.takeIf { !it.isNaN() }, atMs = t, ageMs = 0, elapsedAtMs = t, altM = alt, seaLevel = true,
    )

    @After
    fun close() = store.close()

    @Test
    fun aRideEndsUpInTheHistory() = runBlocking {
        val recorder = recorder()
        val live = ArrayList<TrackPoint>()
        val pieces = ArrayList<Pair<Int, List<TrackPoint>>>()
        recorder.onPoint = { live += it }
        recorder.onPiece = { n, points -> pieces += n to points }
        recorder.begin(ride.startedAt, resume = false)
        ride.fixes.forEach { recorder.onFix(it.toFix()) }
        recorder.note(RideEvent.Kind.CALL, "Ben")
        val id = recorder.end()
        assertNotNull(id)
        assertNull(recorder.current.value)
        val record = store.rides().single()
        assertEquals(id, record.id)
        assertEquals(ride.startedAt, record.startedAt)
        assertEquals(ride.distanceM, record.summary!!.distanceM, ride.distanceM * 0.01)
        assertTrue(record.seaLevel)
        assertEquals("Ben", store.events(id!!).single().detail)
        // What a follower gets is what's kept, and the pieces are numbered without gaps.
        assertEquals(pieces.indices.toList(), pieces.map { it.first })
        assertEquals(live, pieces.flatMap { it.second })
        assertEquals("exactly the same points, so everyone sees the same numbers", live, store.points(id))
        assertEquals(RideLine().apply { append(live) }.totals.value.distanceM, RideStats.of(store.points(id)).distanceM, 1e-6)
        assertTrue(pieces.dropLast(1).all { (_, p) -> p.last().t - p.first().t in 25_000..35_000 })
    }

    @Test
    fun carriesOnAfterAndroidClosedTheApp() = runBlocking {
        val first = recorder()
        first.begin(ride.startedAt, resume = false)
        ride.fixes.take(400).forEach { first.onFix(it.toFix()) }
        val piece = first.current.value!!.piece
        // The app's process is gone here; Android starts ride mode again after 20 s.
        val second = recorder()
        second.begin(ride.startedAt, resume = true)
        assertEquals(first.current.value!!.id, second.current.value!!.id)
        assertEquals(piece, second.current.value!!.piece)
        ride.fixes.drop(420).forEach { second.onFix(it.toFix()) }
        val id = second.end()!!
        assertEquals(1, store.rides().size)
        assertEquals(ride.distanceM, store.ride(id)!!.summary!!.distanceM, ride.distanceM * 0.02)
        val times = store.points(id).map { it.t }
        assertEquals(times.sorted(), times)
        assertEquals(times.distinct(), times)
    }

    @Test
    fun aRideCutOffByAnEmptyBatteryStillGetsItsReport() = runBlocking {
        val lost = recorder()
        lost.begin(ride.startedAt, resume = false)
        ride.fixes.take(500).forEach { lost.onFix(it.toFix()) }
        assertEquals(0, store.rides().size)
        val later = recorder()
        later.begin(ride.startedAt + 86_400_000, resume = false)
        assertNotEquals(lost.current.value!!.id, later.current.value!!.id)
        later.repair(except = ride.startedAt + 86_400_000)
        val found = store.rides().single()
        assertEquals(ride.startedAt, found.startedAt)
        assertTrue(found.endedAt!! >= ride.fixes[500].t - 12_000)
        assertEquals(1, store.unfinished().size)
    }

    @Test
    fun rollingOutOfTheGarageIsNoRide() = runBlocking {
        val recorder = recorder()
        recorder.begin(ride.startedAt, resume = false)
        TestRide(noiseM = 6.0).leg(20, 2.0).leg(200, 0.0).fixes.forEach { recorder.onFix(it.toFix()) }
        assertNull(recorder.end())
        assertEquals(0, store.rides().size + store.unfinished().size)
        assertNull(recorder.end()) // nothing is being recorded any more
    }

    @Test
    fun renameAndDelete() = runBlocking {
        val recorder = recorder()
        recorder.begin(ride.startedAt, resume = false)
        ride.fixes.forEach { recorder.onFix(it.toFix()) }
        val id = recorder.end()!!
        store.rename(id, "  Sunday loop ")
        assertEquals("Sunday loop", store.ride(id)!!.title)
        store.rename(id, " ")
        assertNull(store.ride(id)!!.name)
        store.delete(id)
        assertNull(store.ride(id))
        assertEquals(0, store.points(id).size + store.events(id).size)
    }
}
