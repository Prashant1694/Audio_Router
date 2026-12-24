package com.audiorouter.world

import com.audiorouter.ride.track.TestRide
import com.audiorouter.ride.track.TrackPoint
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** How the bike moves between the positions that come in once a second or less. */
class MotionTest {
    private fun path(points: List<TrackPoint>) = RidePath(null).apply { append(points) }

    @Test
    fun theLineFollowsTheRide() {
        val ride = TestRide(2.0).leg(120, 15.0, turnDeg = 90.0).leg(60, 15.0)
        val path = path(ride.recorded())
        assertEquals(ride.distanceM, path.length, ride.distanceM * 0.03)
        assertEquals(ride.fixes.first().t, path.firstTime)
        // Metres and times belong together, forwards and back.
        val t = path.firstTime + 100_000
        val m = path.alongAt(t)
        assertEquals(t.toDouble(), path.timeAt(m).toDouble(), 1500.0)
        assertTrue(path.alongAt(t + 1000) > m)
        assertEquals("before the start", 0.0, path.alongAt(path.firstTime - 5000), 0.0)
        assertEquals("after the end", path.length, path.alongAt(path.lastTime + 5000), 0.0)
    }

    @Test
    fun theLineIsTheSameInPiecesOrAtOnce() {
        val points = TestRide(3.0).leg(200, 14.0, turnDeg = 200.0).recorded()
        val whole = path(points)
        val pieces = RidePath(null)
        points.chunked(3).forEach(pieces::append)
        assertEquals(whole.size, pieces.size)
        for (i in 0 until whole.size) {
            assertEquals(whole.x[i], pieces.x[i], 1e-12)
            assertEquals(whole.y[i], pieces.y[i], 1e-12)
        }
        // Points that came twice change nothing.
        pieces.append(points.takeLast(5))
        assertEquals(whole.size, pieces.size)
    }

    /** The sharpest bend of the drawn line, in degrees: a step back would be one of nearly 180. */
    private fun sharpest(path: RidePath): Double {
        val metres = Mercator.metres(path.y[0])
        var before: Float? = null
        var most = 0.0
        for (i in 1 until path.size) {
            val dx = path.x[i] - path.x[i - 1]
            val dy = path.y[i] - path.y[i - 1]
            if (hypot(dx, dy) * metres < 0.05) continue
            val now = RidePath.heading(dx, dy)
            before?.let { most = maxOf(most, abs(RidePath.turn(it, now)).toDouble()) }
            before = now
        }
        return most
    }

    @Test
    fun aDirectionThatIsntMeasuredIsNotBelieved() {
        // Slowly around corners, southwards and back.
        val ride = TestRide(0.4).leg(20, 9.0, turnDeg = 180.0).leg(10, 4.5).leg(6, 4.5, turnDeg = -90.0).leg(10, 4.5).leg(6, 4.5, turnDeg = 90.0).leg(20, 4.5)
        val right = path(ride.fixes)
        val north = path(ride.fixes.map { it.copy(bearing = 0f) })
        val stuck = path(ride.fixes.map { it.copy(bearing = ride.fixes.first().bearing) })
        for ((what, line) in listOf("measured" to right, "always north" to north, "an old one" to stuck)) {
            assertTrue("$what: ${sharpest(line)}°", sharpest(line) < 70)
            assertEquals(what, right.length, line.length, right.length * 0.03)
        }
    }

    /** Plays a ride with [delay] (ms, for each point) and returns how fast the bike went over the screen, picture by picture. */
    private fun play(points: List<TrackPoint>, delay: (Int) -> Long, wrongClock: Long = 0, from: Int = 20): List<Pair<Double, RiderMotion>> {
        val path = RidePath(null)
        val motion = RiderMotion(path)
        val clock = PlayClock()
        val arrivals = points.mapIndexed { i, p -> p.t - wrongClock + delay(i) to p }.sortedBy { it.first }
        var next = 0
        var now = arrivals.first().first
        val end = arrivals.last().first
        val metres = Mercator.metres(Mercator.y(points[0].lat))
        val out = ArrayList<Pair<Double, RiderMotion>>()
        var x = 0.0
        var y = 0.0
        while (now < end) {
            while (next < arrivals.size && arrivals[next].first <= now) arrivals[next++].let { (at, p) ->
                path.append(listOf(p))
                clock.heard(p.t, at)
            }
            motion.update(clock.at(now), 1 / 30f, live = true)
            if (now - arrivals.first().first > from * 1000) out += hypot(motion.x - x, motion.y - y) * metres * 30 to motion
            x = motion.x
            y = motion.y
            now += 33
        }
        return out.drop(1)
    }

    @Test
    fun theBikeRunsSmoothly() {
        val points = TestRide().leg(90, 15.0).fixes
        val speeds = play(points, { 200 }).map { it.first }
        assertTrue("steady: ${speeds.min()}..${speeds.max()}", speeds.min() > 12 && speeds.max() < 19)
    }

    @Test
    fun aShakyConnectionDoesntMakeItJump() {
        val points = TestRide().leg(120, 15.0).fixes
        // Between 0.1 and 2.4 seconds late, each differently.
        val speeds = play(points, { i -> 100L + (i * 7919 % 2300) }, wrongClock = 3_600_000L).map { it.first }
        assertTrue("never back, never a leap: ${speeds.min()}..${speeds.max()}", speeds.min() >= 0 && speeds.max() < 32)
        assertEquals("on the whole as fast as it was ridden", 15.0, speeds.average(), 1.0)
    }

    @Test
    fun aTunnelOnlyStopsIt() {
        val points = TestRide().leg(60, 15.0).leg(40, 15.0).leg(40, 15.0).fixes.filterIndexed { i, _ -> i !in 60..99 }
        val speeds = play(points, { 150 }).map { it.first }
        assertTrue("it waits in between", speeds.any { it < 0.5 })
        assertTrue("and doesn't fly to the exit in one go", speeds.count { it > 200 } <= 2)
    }

    @Test
    fun itLeansIntoTheCurve() {
        val points = TestRide().leg(30, 14.0).leg(12, 14.0, turnDeg = 90.0).leg(20, 14.0).fixes
        val path = path(points)
        val motion = RiderMotion(path)
        var most = 0f
        var least = 0f
        var t = path.firstTime
        while (t < path.lastTime) {
            motion.update(t, 0.033f, live = false)
            if (t > path.firstTime + 10_000) {
                most = maxOf(most, motion.lean)
                least = minOf(least, motion.lean)
            }
            t += 33
        }
        // 14 m/s round a 90° curve in 12 seconds: about 10° to the right.
        assertTrue("$most to the right, $least to the left", most in 7f..16f && least > -4f)
    }

    @Test
    fun itPutsAFootDownWhenItStands() {
        val points = TestRide().leg(30, 12.0).leg(12, 0.0, accel = 2.0).leg(20, 0.0).fixes
        val path = path(points)
        val motion = RiderMotion(path)
        var braked = false
        var t = path.firstTime
        while (t < path.lastTime) {
            motion.update(t, 0.033f, live = false)
            braked = braked || motion.braking && motion.speed > 3
            t += 33
        }
        assertTrue("the brake light was on", braked)
        assertEquals(1f, motion.stands, 0f)
        assertEquals(0f, motion.speed, 0.1f)
    }

    @Test
    fun aReplayCanGoFastAndStandStill() {
        val path = path(TestRide.town(0.0).recorded())
        val motion = RiderMotion(path)
        var t = path.firstTime
        repeat(300) {
            motion.update(t, 1 / 30f, live = false, rate = 20f)
            t += 667
        }
        val at = motion.along
        assertEquals(path.alongAt(t - 667), at, 60.0)
        repeat(60) { motion.update(t - 667, 1 / 30f, live = false, rate = 0f) }
        assertEquals("paused means paused", path.alongAt(t - 667), motion.along, 1.0)
        val before = motion.along
        repeat(30) { motion.update(t - 667, 1 / 30f, live = false, rate = 0f) }
        assertEquals(before, motion.along, 0.2)
    }

    @Test
    fun theLineLiesInItsLane() {
        // A road that runs east through the middle of a tile, in France and in India.
        for ((lat, lng, side) in listOf(Triple(48.8738, 2.2950, 1), Triple(26.9239, 75.8267, -1))) {
            val id = TileId.at(Mercator.x(lng), Mercator.y(lat), 14)
            val tile = TestTile().line("transportation", intArrayOf(0, 2048, 4096, 2048), "class" to "primary").bytes()
            val roads = Roads()
            roads.add(id, RoadGrid(id, TileStore.make(id, tile).mesh.lines))
            val y = id.north + id.size / 2
            val metres = Mercator.metres(y)
            // The GPS says 7 m beside the road.
            val points = (0 until 60).map { i ->
                TrackPoint(i * 1000L, Mercator.lat(y - 7 / metres), Mercator.lng(id.west + id.size * 0.2 + i * 12 / metres), 0f, 12f, 90f, 5f)
            }
            val path = RidePath(roads).apply { append(points) }
            val end = DoubleArray(2)
            path.at(path.length - 20, end)
            val south = (end[1] - y) * metres
            assertTrue("$south m south of the middle", if (side > 0) south in 1.0..3.6 else south in -3.6..-1.0)
            // The map came later than the ride: the line moves onto the road then.
            val late = Roads()
            val moved = RidePath(late).apply { append(points) }
            moved.at(moved.length - 20, end)
            assertEquals("no map yet: where the GPS says", -7.0, (end[1] - y) * metres, 0.5)
            late.add(id, RoadGrid(id, TileStore.make(id, tile).mesh.lines))
            moved.roadsChanged(id.west, id.north, id.size)
            moved.at(moved.length - 20, end)
            assertEquals(south, (end[1] - y) * metres, 0.1)
        }
    }

    @Test
    fun aCityOfPointsIsQuick() {
        val points = TestRide(3.0).leg(20_000, 14.0, turnDeg = 4000.0).fixes
        val began = System.nanoTime()
        val path = path(points)
        assertTrue(path.length > 200_000)
        assertTrue("took ${(System.nanoTime() - began) / 1_000_000} ms", System.nanoTime() - began < 3_000_000_000L)
        assertTrue(abs(path.lastTime - points.last().t) == 0L)
    }
}
