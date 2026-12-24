package com.audiorouter.ui

import com.audiorouter.ride.track.RideStats
import com.audiorouter.ride.track.RideTime
import com.audiorouter.ride.track.TestRide
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Playing a finished ride again. */
class ReplayTest {
    private val stats = RideStats.of(TestRide.town(0.0).recorded())
    private val time = RideTime(stats)

    @Test
    fun momentsAndPlacesBelongTogether() {
        assertEquals(0.0, time.metresAt(stats.startedAt - 10_000), 0.0)
        assertEquals(stats.distanceM, time.metresAt(stats.endedAt + 10_000), 0.0)
        assertEquals(stats.startedAt, time.timeAt(0.0))
        assertEquals(stats.endedAt, time.timeAt(stats.distanceM * 2))
        for (part in listOf(0.1, 0.3, 0.55, 0.8, 0.97)) {
            val m = stats.distanceM * part
            assertEquals(m, time.metresAt(time.timeAt(m)), 1.0)
        }
        // The ride never runs backwards.
        val steps = (stats.startedAt..stats.endedAt step 700).map(time::metresAt)
        assertTrue(steps.zipWithNext().all { (a, b) -> b >= a })
    }

    @Test
    fun itTakesAboutAMinute() {
        val replay = Replay(stats)
        val riding = (stats.totalMs - stats.stops.sumOf { it.ms }) / replay.rate / 1000
        assertTrue("$riding s at ×${replay.rate}", riding in 30f..80f)
    }

    @Test
    fun breaksAreSkipped() {
        val replay = Replay(stats)
        assertTrue(replay.atEnd)
        replay.play()
        assertEquals("from the start", stats.startedAt, replay.at)
        var seconds = 0f
        var told = false
        var before = replay.at
        val slices = ArrayList<Long>()
        while (replay.playing && seconds < 300) {
            replay.step(1 / 30f)
            seconds += 1 / 30f
            told = told || replay.skipped != null
            slices += replay.at - before
            before = replay.at
        }
        assertTrue("the break of 3 minutes was said", told)
        assertTrue("and jumped over once", slices.count { it > 60_000 } == 1)
        assertTrue("$seconds s", seconds in 25f..90f)
        assertTrue(replay.atEnd)
        assertFalse(replay.playing)
        assertEquals(1f, replay.part, 0f)
    }

    @Test
    fun slidingAndSpeeds() {
        val replay = Replay(stats)
        replay.seek(0.5f)
        assertEquals(0.5f, replay.part, 0.001f)
        assertFalse("sliding doesn't start it", replay.playing)
        val rates = (1..RideTime.RATES.size).map { replay.nextRate(); replay.rate }
        assertEquals("every speed once, and round again", RideTime.RATES.toSet(), rates.toSet())
        replay.toggle()
        val at = replay.at
        replay.step(0.1f)
        assertTrue(replay.at > at)
        replay.pause()
        replay.step(5f)
        val paused = replay.at
        replay.step(5f)
        assertEquals(paused, replay.at)
        replay.seekToEnd()
        assertTrue(replay.atEnd)
        replay.toggle()
        assertEquals("again from the start", stats.startedAt, replay.at)
    }

    @Test
    fun aPictureThatTookLongDoesntSkipHalfTheRide() {
        val replay = Replay(stats)
        replay.play()
        replay.step(30f)
        assertTrue((replay.at - stats.startedAt) <= 250 * replay.rate + 1)
    }

    @Test
    fun aParkedBikeIsNoBreakAtItsEdges() {
        val stop = stats.stops.maxBy { it.ms }
        assertNull(time.breakAt(stop.from - 1000, 5000))
        assertNull("arriving is seen", time.breakAt(stop.from + 2000, 5000))
        assertNotNull(time.breakAt(stop.from + stop.ms / 2, 5000))
        assertNull("setting off, too", time.breakAt(stop.to - 2000, 5000))
        assertTrue(abs(time.metresAt(stop.from + stop.ms / 2) - stop.atM) < 30)
    }
}
