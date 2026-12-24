package com.audiorouter.live

import android.app.Application
import com.audiorouter.data.E2e
import com.audiorouter.ride.track.Ground
import com.audiorouter.ride.track.TestRide
import com.audiorouter.ride.track.TrackPoint
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A ride on its way from the rider's phone through the server to a friend's. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LiveTest {
    /** Everything runs on one thread, as it does on the phone. */
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(main)
    private val server = FakeLiveServer()
    private val key = E2e.newFileKey()
    private val watched = ArrayList<String>()
    private var gone: LiveSocket.Gone? = null

    /** The ride as its recorder has it: pieces of 20 points. */
    private inner class Rider(private val points: List<TrackPoint>) : LiveShare.Source {
        private val finished = ArrayList<List<TrackPoint>>()
        /** Pieces that can't be read back any more. */
        val lost = HashSet<Int>()
        override val current = ArrayList<TrackPoint>()
        override val battery = 73
        private var next = 0
        val share = LiveShare(FakeLiveServer.LIVE, key, scope, this, { server.connect("asha", 0, it) }, { watched += it.name }, { gone = it }, {})

        override suspend fun pieces(from: Int) = finished.indices.filter { it >= from && it !in lost }.map { it to finished[it] }

        /** Rides on for [n] points. */
        fun ride(n: Int) = repeat(n) {
            current += points[next++]
            share.moved()
            if (current.size == 20) {
                val piece = ArrayList(current)
                current.clear()
                finished += piece
                share.finished(finished.lastIndex, piece)
            }
        }
    }

    private val points = TestRide.town().recorded()

    private fun follower(uid: String, over: (Following.Phase) -> Unit = {}) =
        LiveFollow(LiveOffer(FakeLiveServer.LIVE, key, "asha", "Asha", 1L), scope, { from, l -> server.connect(uid, from, l) }, over, {})

    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking(main) { withTimeout(20_000) { block() } }

    private suspend fun until(what: String, check: () -> Boolean) {
        withTimeoutOrNull(8_000) { while (!check()) delay(5) } ?: fail("Never happened: $what")
    }

    private fun same(expected: List<TrackPoint>, got: List<TrackPoint>) {
        assertEquals(expected.size, got.size)
        for ((a, b) in expected.zip(got)) {
            assertTrue("time ${a.t} ${b.t}", kotlin.math.abs(a.t - b.t) <= 100)
            assertTrue("place", Ground.distanceM(a, b) < 0.3)
        }
    }

    @After
    fun end() {
        scope.cancel()
        main.close()
    }

    @Test
    fun aFriendWhoComesLaterSeesTheWholeRide() = test {
        val rider = Rider(points)
        rider.share.open()
        until("the rider is connected") { rider.share.state.value.online }
        rider.ride(130)
        until("the pieces are there") { server.pieces.size == 6 }
        assertEquals("nobody is watching: no positions", 0, server.count("pos"))

        val friend = follower("vikram")
        friend.open()
        until("the friend has it all") { friend.state.value.caughtUp && friend.line.size == 130 }
        assertEquals(Following.Phase.LIVE, friend.state.value.phase)
        assertTrue(friend.state.value.riderOnline)
        assertEquals(73, friend.state.value.battery)
        assertEquals(listOf("Vikram"), watched)

        // From now on every point comes as it's ridden.
        repeat(45) {
            rider.ride(1)
            until("point ${131 + it}") { friend.line.size == 131 + it }
        }
        same(points.take(175), friend.line.all())
    }

    @Test
    fun afterADropoutNothingIsMissing() = test {
        val rider = Rider(points)
        val friend = follower("meera")
        rider.share.open()
        friend.open()
        until("both are connected") { rider.share.state.value.watching.size == 1 }
        rider.ride(50)
        until("they see it") { friend.line.size == 50 }

        server.down = true
        server.cut("asha")
        until("the friend is told") { !friend.state.value.riderOnline }
        until("the rider's phone knows") { !rider.share.state.value.online }
        rider.ride(75)
        assertEquals(50, friend.line.size)
        server.down = false
        rider.share.reconnect()
        until("the rest arrives") { friend.line.size == 125 }
        assertTrue(friend.state.value.riderOnline)

        // The friend's own connection breaks, too.
        server.cut("meera")
        rider.ride(60)
        until("it's back by itself") { friend.line.size == 185 }
        same(points.take(185), friend.line.all())
        assertEquals("told once, however often they reconnect", 2, watched.size)
    }

    @Test
    fun lookingAwayAndBackLoadsOnlyWhatsNew() = test {
        val rider = Rider(points)
        val friend = follower("vikram")
        rider.share.open()
        friend.open()
        rider.ride(65)
        until("it's here") { friend.line.size == 65 }
        friend.pause()
        until("nobody is watching") { rider.share.state.value.watching.isEmpty() }
        val before = server.count("pos")
        rider.ride(65)
        assertEquals(before, server.count("pos"))
        friend.open()
        until("the rest is here") { friend.line.size == 130 }
        same(points.take(130), friend.line.all())
    }

    @Test
    fun aPieceThatCantBeReadAnyMoreDoesNotStopTheRest() = test {
        val rider = Rider(points)
        rider.ride(100) // not connected yet
        rider.lost += 2
        rider.share.close()
        val again = LiveShare(FakeLiveServer.LIVE, key, scope, rider, { server.connect("asha", 0, it) }, {}, {}, {})
        again.open()
        until("all pieces are there") { server.pieces.size == 5 }
        val friend = follower("vikram")
        friend.open()
        until("caught up") { friend.state.value.caughtUp }
        same(points.take(40) + points.subList(60, 100), friend.line.all())
        again.close()
    }

    @Test
    fun atTheEndItWaitsForTheLastPiece() = test {
        val rider = Rider(points)
        server.silentAboutPieces = true
        rider.share.open()
        until("connected") { rider.share.state.value.online }
        rider.ride(20)
        until("the piece is there") { server.pieces.size == 1 }
        assertNull("not confirmed yet", withTimeoutOrNull(100) { rider.share.delivered() })
        server.silentAboutPieces = false
        rider.share.reconnect()
        assertEquals(Unit, withTimeoutOrNull(5_000) { rider.share.delivered() })
    }

    @Test
    fun theEndIsTheEnd() = test {
        val rider = Rider(points)
        val ends = ArrayList<Following.Phase>()
        val friend = follower("vikram") { ends += it }
        val other = follower("meera") { ends += it }
        rider.share.open()
        friend.open()
        other.open()
        rider.ride(45)
        until("both see it") { friend.line.size == 45 && other.line.size == 45 }
        server.remove("meera")
        until("Meera can't follow any more") { other.state.value.over }
        rider.ride(5)
        until("Vikram still can") { friend.line.size == 50 }
        assertEquals(45, other.line.size)
        server.end()
        until("it's over") { friend.state.value.phase == Following.Phase.ENDED && gone == LiveSocket.Gone.ENDED }
        assertEquals(2, ends.size)
        assertEquals("what was ridden stays on the screen", 50, friend.line.size)
        friend.open()
        assertFalse(server.isConnected("vikram"))
    }

    @Test
    fun strangersGetNothing() = test {
        val rider = Rider(points)
        rider.share.open()
        rider.ride(30)
        val ends = ArrayList<Following.Phase>()
        val stranger = follower("eve") { ends += it }
        stranger.open()
        until("refused") { stranger.state.value.phase == Following.Phase.NOT_INVITED }
        assertEquals(listOf(Following.Phase.NOT_INVITED), ends)
        assertEquals(0, stranger.line.size)
    }

    @Test
    fun theServerCantReadIt() {
        val sealed = LiveCrypt.sealPiece(key, "a", 3, points.take(20))
        same(points.take(20), LiveCrypt.openPiece(key, "a", 3, sealed))
        for ((live, n, k) in listOf(Triple("a", 4, key), Triple("b", 3, key), Triple("a", 3, E2e.newFileKey()))) {
            try {
                LiveCrypt.openPiece(k, live, n, sealed)
                fail("opened with $live $n")
            } catch (_: E2e.OpenError) {
            }
        }
        val now = LiveCrypt.openNow(key, "a", LiveCrypt.sealNow(key, "a", points.take(3), null))
        assertNull(now.battery)
        same(points.take(3), now.points)
        assertTrue("a minute of riding fits into one message", LiveCrypt.sealNow(key, "a", points.take(60), 50).length < 4_000)
    }

    @Test
    fun anotherPhoneTakesOver() = test {
        val rider = Rider(points)
        rider.share.open()
        until("connected") { rider.share.state.value.online }
        // A second phone with the same account that insists.
        repeat(3) {
            until("connected") { rider.share.state.value.online || gone != null }
            server.connect("asha", 0, object : okhttp3.WebSocketListener() {})
            until("pushed out") { !rider.share.state.value.online }
        }
        until("it gives way") { gone == LiveSocket.Gone.REPLACED }
    }
}
