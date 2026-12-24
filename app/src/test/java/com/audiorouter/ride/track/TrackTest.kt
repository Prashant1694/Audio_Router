package com.audiorouter.ride.track

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The recorded line: storing it in few bytes, and cleaning up what the GPS says. */
class TrackTest {
    @Test
    fun aLineSurvivesStoring() {
        val points = listOf(
            TrackPoint(1_782_000_000_123L, 19.0760123, 72.8777456, 12.34f, 13.337f, 271.4f, 4.4f),
            TrackPoint(1_782_000_001_123L, 19.0760999, 72.8776001, -3.0f, 0f, 0f, 300f),
            TrackPoint(1_782_000_009_000L, -33.8567844, -151.2152967), // nothing else known
            TrackPoint(1_782_000_010_000L, 89.9999, 179.9999, 8848.9f, 99.99f, 359.9f, 1f),
        )
        val back = TrackCodec.decode(TrackCodec.encode(points))
        assertEquals(points.size, back.size)
        for ((a, b) in points.zip(back)) {
            assertTrue(abs(a.t - b.t) <= 100)
            assertEquals(a.lat, b.lat, 1e-6)
            assertEquals(a.lng, b.lng, 1e-6)
            assertEquals(a.alt.isNaN(), b.alt.isNaN())
            if (!a.alt.isNaN()) assertEquals(a.alt, b.alt, 0.051f)
            assertEquals(a.speed.isNaN(), b.speed.isNaN())
            if (!a.speed.isNaN()) assertEquals(a.speed, b.speed, 0.006f)
            if (!a.bearing.isNaN()) assertEquals(a.bearing, b.bearing, 0.51f) else assertTrue(b.bearing.isNaN())
        }
        assertEquals(255f, back[1].acc)
        assertEquals(emptyList<TrackPoint>(), TrackCodec.decode(TrackCodec.encode(emptyList())))
    }

    @Test
    fun aRideTakesFewBytes() {
        val points = TestRide.town().recorded()
        val bytes = TrackCodec.encode(points)
        assertTrue("${bytes.size / points.size} bytes a point", bytes.size < points.size * 12)
    }

    @Test
    fun rubbishIsRefusedNotBelieved() {
        val good = TrackCodec.encode(TestRide().leg(5, 10.0).fixes)
        val bad = listOf(ByteArray(0), byteArrayOf(9, 1, 1), good.copyOf(good.size - 3), byteArrayOf(1, 127), ByteArray(40) { -1 })
        for (bytes in bad) {
            try {
                TrackCodec.decode(bytes)
                fail("Took ${bytes.size} bytes of rubbish for a line")
            } catch (_: TrackCodec.BadTrack) {
                // as it should be
            }
        }
    }

    @Test
    fun directionsAndTurns() {
        assertEquals(0.0, Ground.bearingDeg(48.0, 2.0, 49.0, 2.0), 1e-6)
        assertEquals(90.0, Ground.bearingDeg(0.0, 2.0, 0.0, 3.0), 1e-6)
        assertEquals(20.0, Ground.turnDeg(350.0, 10.0), 1e-9)
        assertEquals(-20.0, Ground.turnDeg(10.0, 350.0), 1e-9)
        assertEquals(111_195.0, Ground.distanceM(0.0, 0.0, 0.0, 1.0), 1.0)
    }

    @Test
    fun theLineIsCloserToTheRoadThanTheFixes() {
        // Straight on at 15 m/s with a GPS that is off by about 6 m.
        val ride = TestRide(noiseM = 6.0).leg(20, 15.0).leg(200, 15.0)
        val real = TestRide().leg(20, 15.0).leg(200, 15.0).fixes.associateBy { it.t }
        fun off(points: List<TrackPoint>) = points.drop(20).map { Ground.distanceM(it, real.getValue(it.t)) }.average()
        val raw = off(ride.fixes)
        val clean = off(ride.recorded())
        assertTrue("raw $raw m, clean $clean m", clean < raw * 0.85)
    }

    @Test
    fun aWrongHeadingDoesntLeadOffTheRoad() {
        // Riding east, but the phone says "north" all the time: some do when they don't know.
        val filter = TrackFilter()
        for (fix in TestRide().leg(20, 17.0).leg(120, 17.0).fixes) {
            val kept = filter.add(fix.copy(bearing = 0f, acc = 5f)) ?: continue
            val off = Ground.distanceM(kept, fix)
            assertTrue("$off m off", off < 5)
        }
    }

    @Test
    fun aRedLightIsOnePlaceNotAStar() {
        val ride = TestRide(noiseM = 5.0).leg(30, 12.0).leg(12, 0.0, accel = 2.0).leg(120, 0.0)
        val standing = ride.recorded().filter { it.t > ride.startedAt + 50_000 }
        assertTrue("${standing.size} points for two minutes", standing.size in 15..40)
        val wander = standing.zipWithNext { a, b -> Ground.distanceM(a, b) }.sum()
        assertTrue("wandered $wander m", wander < 12)
        assertEquals(0f, standing.last().speed)
    }

    @Test
    fun roughAndImpossibleFixesAreLeftOut() {
        val filter = TrackFilter()
        val start = TrackPoint(1_000_000, 48.0, 2.0, speed = 10f, bearing = 0f, acc = 5f)
        assertNotNull(filter.add(start))
        assertNull("not exact enough", filter.add(start.copy(t = 1_001_000, acc = 120f)))
        assertNull("5 km in a second", filter.add(start.copy(t = 1_002_000, lat = 48.045)))
        assertNotNull(filter.add(start.copy(t = 1_003_000, lat = 48.0003)))
        // Unless it stays there: then the first one was wrong (e.g. at the start, or after a ferry).
        val there = (4..12).mapNotNull { filter.add(start.copy(t = 1_000_000L + it * 1000, lat = 48.045 + it * 9e-5)) }
        assertTrue(there.isNotEmpty())
        assertEquals(48.046, there.last().lat, 0.0002)
        // The 5 km it was wrong by aren't 5 km you rode.
        val line = RideLine().apply { append(listOf(start, start.copy(t = 1_005_000, lat = 48.045))) }
        assertEquals(0.0, line.totals.value.distanceM, 0.0)
    }

    @Test
    fun hillsFromTheAirPressureAtTheHeightOfTheGps() {
        val filter = HeightFilter()
        var last = Float.NaN
        // 400 s up a 40 m hill: GPS height off by up to ±12 m, and it's 20 hPa low-pressure weather.
        for (s in 0..400) {
            val real = 500 + s * 0.1
            val hPa = (1013.25 * Math.pow(1 - real / 44_330.77, 1 / 0.190263)).toFloat() - 20
            val t = 1_000_000L + s * 1000
            filter.onPressure(hPa, t)
            last = filter.at((real + 12 * Math.sin(s / 25.0)).toFloat(), t)
            if (s == 0) assertEquals(500f, last, 15f)
        }
        assertEquals(540f, last, 8f)
        // Without the sensor: the GPS, evened out; and no height is no height.
        assertTrue(HeightFilter().at(Float.NaN, 1_000).isNaN())
        val plain = HeightFilter()
        plain.at(100f, 1_000)
        assertTrue(plain.at(130f, 2_000) < 110f)
    }

    @Test
    fun theLineOnlyGrows() {
        val points = TestRide().leg(30, 10.0).fixes
        val line = RideLine()
        line.append(points.take(20))
        line.append(points.subList(10, 31)) // a friend's phone sends some twice
        assertEquals(points, line.all())
        assertEquals(31, line.totals.value.points)
        assertEquals(points.drop(29), line.from(29))
        assertEquals(emptyList<TrackPoint>(), line.from(31))
        assertEquals(RideStats.of(points).distanceM, line.totals.value.distanceM, 1e-6)
        assertEquals(10.0, line.totals.value.topMps, 0.01)
    }

    @Test
    fun theLiveNumbersAreThoseOfTheReport() {
        // One wrong speed on the way, and some points without any.
        val points = TestRide().leg(20, 10.0).leg(40, 22.0).leg(20, 0.0).fixes.toMutableList()
        points[30] = points[30].copy(speed = 61f)
        for (i in 50..53) points[i] = points[i].copy(speed = Float.NaN)
        val line = RideLine()
        points.forEach(line::append)
        val report = RideStats.of(points)
        val live = line.totals.value
        assertEquals(report.topMps, live.topMps, 1e-6)
        assertEquals(22.0, live.topMps, 0.7)
        assertEquals(report.movingMs, live.movingMs)
        assertEquals(report.distanceM, live.distanceM, 1e-6)
    }
}
