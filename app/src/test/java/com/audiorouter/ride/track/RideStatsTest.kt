package com.audiorouter.ride.track

import java.time.ZoneId
import kotlin.math.abs
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The numbers in the ride report. */
class RideStatsTest {
    private val town = TestRide.town()
    private val stats = RideStats.of(town.recorded(), barometer = true)

    @Test
    fun distanceAndTimes() {
        val off = abs(stats.distanceM - town.distanceM) / town.distanceM
        assertTrue("${stats.distanceM} m instead of ${town.distanceM}", off < 0.01)
        assertEquals((town.fixes.last().t - town.fixes.first().t).toDouble(), stats.totalMs.toDouble(), 5_000.0)
        // Standing: 35 + 45 + 180 s and the 9 s left of the braking legs, give or take the rolling out.
        val standing = (stats.totalMs - stats.movingMs) / 1000.0
        assertEquals(269.0, standing, 10.0)
        assertTrue(stats.avgMovingMps > stats.avgMps)
    }

    @Test
    fun theTopSpeedIsRealAndHasAPlace() {
        assertEquals(25.0, stats.topMps, 0.6)
        assertEquals(stats.topMps, stats.points[stats.topAt].speed.toDouble(), 0.6)
        // One wrong speed isn't the top speed.
        val wrong = town.recorded().toMutableList()
        wrong[50] = wrong[50].copy(speed = 70f)
        assertEquals(25.0, RideStats.of(wrong).topMps, 0.6)
    }

    @Test
    fun hills() {
        assertEquals(55.0, stats.climbM!!, 5.0)
        assertEquals(30.0, stats.descentM!!, 5.0)
        assertEquals(60.0, stats.lowestM!!, 1.0)
        assertEquals(115.0, stats.highestM!!, 2.0)
        val flat = RideStats.of(town.recorded().map { it.copy(alt = Float.NaN) })
        assertNull(flat.climbM)
        assertNull(flat.highestM)
    }

    @Test
    fun aBreakIsAStopButARedLightIsnt() {
        assertEquals(1, stats.stops.size)
        assertEquals(180.0, stats.stops[0].ms / 1000.0, 10.0)
    }

    @Test
    fun splitsAddUpToTheRide() {
        assertTrue("${stats.splits.size} splits", stats.splits.size in 5..12)
        assertEquals(0.0, stats.splits.first().fromM, 0.0)
        assertEquals(stats.distanceM, stats.splits.last().toM, stats.distanceM * 0.01)
        stats.splits.zipWithNext { a, b -> assertEquals(a.toM, b.fromM, 0.0) }
        assertEquals(stats.movingMs.toDouble(), stats.splits.sumOf { it.ms }.toDouble(), 2_000.0)
        assertEquals(stats.climbM!!, stats.splits.sumOf { it.climbM }, 1.0)
        assertEquals(emptyList<Split>(), RideStats.of(TestRide().leg(60, 12.0).fixes).splits) // under 1.5 km
    }

    @Test
    fun speedZonesAddUpToTheMovingTime() {
        assertEquals(stats.movingMs.toDouble(), stats.zones.sumOf { it.ms }.toDouble(), 20_000.0)
        assertEquals(80, stats.zones.last().fromKmh)
        assertEquals(100, stats.zones.last().toKmh)
        assertEquals(stats.zones.last(), stats.zones.maxBy { it.ms }) // most of it on the fast road, at 90
    }

    @Test
    fun brakingAndLeaning() {
        assertEquals(0, stats.hardBrakes)
        val hard = TestRide().leg(30, 20.0).leg(5, 0.0, accel = 6.0).leg(10, 0.0).leg(20, 20.0, accel = 5.0)
        val h = RideStats.of(hard.fixes)
        assertEquals(1, h.hardBrakes)
        assertEquals(1, h.quickStarts)
        // 80 degrees to the left in 20 s at 25 m/s: atan(25 × 0.0698 / 9.81) ≈ 10°. Right in town: less.
        assertEquals(10.0, stats.leanLeft, 2.5)
        assertTrue(stats.leanRight < 6)
    }

    @Test
    fun theProfileFollowsTheRide() {
        val p = stats.profile(200)
        assertEquals(stats.distanceM / 200, p.stepM, 1e-6)
        assertEquals(25f, p.mps.max(), 1.2f)
        assertEquals(115f, p.alt.max(), 3f)
        assertTrue(p.mps.none { it.isNaN() } && p.alt.none { it.isNaN() })
        assertEquals(0, stats.indexAt(-5.0))
        assertEquals(stats.points.lastIndex, stats.indexAt(1e9))
        val middle = stats.indexAt(stats.distanceM / 2)
        assertTrue(stats.along[middle] <= stats.distanceM / 2 && stats.along[middle + 1] > stats.distanceM / 2)
    }

    @Test
    fun theChartSaysTheSameAsTheNumbers() {
        // The positions of a phone in a pocket jump about and come at odd times; its speeds are right.
        val steady = TestRide().leg(200, 12.0).leg(30, 20.0).leg(200, 12.0).fixes
        val rough = steady.mapIndexed { i, p -> p.copy(t = p.t + if (i % 2 == 0) 0 else 350, lat = p.lat + if (i % 3 == 0) 0.00003 else 0.0) }
        for (size in listOf(40, 160)) {
            val s = RideStats.of(rough)
            val p = s.profile(size)
            assertEquals(s.topMps, p.mps.max().toDouble(), 1e-3)
            assertEquals(s.topMps, p.mps[p.topAt].toDouble(), 1e-3)
            assertEquals(s.along[s.topAt], (p.topAt + 0.5) * p.stepM, p.stepM * 0.51)
            // No jumps where the speed was the same all the way.
            val even = p.mps.slice(size / 10..size / 3)
            assertTrue("$even", even.all { abs(it - 12f) < 0.5f })
        }
        assertEquals(-1, RideStats.of(emptyList()).profile(10).topAt)
    }

    @Test
    fun ridingInTheDark() {
        assertEquals(0L, stats.darkMs) // a June morning
        val night = town.recorded().map { it.copy(t = it.t + 16 * 3_600_000L) }
        assertEquals(stats.totalMs, RideStats.of(night).darkMs)
    }

    @Test
    fun nothingToMeasure() {
        for (points in listOf(emptyList(), town.recorded().take(1), town.recorded().take(2))) {
            val s = RideStats.of(points)
            assertTrue(s.distanceM < 5)
            assertEquals(0, s.stops.size)
            s.profile(10)
            RideSummary.of(s)
        }
    }

    @Test
    fun theSummaryAndItsLittleMap() {
        val summary = RideSummary.of(stats).copy(from = "Home", to = null)
        val back = RideSummary.fromJson(JSONObject(summary.toJson().toString()))
        assertEquals(summary.shape, back.shape)
        assertEquals(summary.movingMs, back.movingMs)
        assertEquals(summary.distanceM, back.distanceM, 0.5)
        assertEquals("Home", back.from)
        assertNull(back.to)
        assertTrue("${summary.shape.size / 2} points", summary.shape.size in 8..180)
        assertTrue(summary.shape.all { it in 0..1000 })
        val x = summary.shape.filterIndexed { i, _ -> i % 2 == 0 }
        val y = summary.shape.filterIndexed { i, _ -> i % 2 == 1 }
        assertEquals(1000, maxOf(x.max() - x.min(), y.max() - y.min()))
        assertEquals(emptyList<Int>(), Shape.of(town.recorded().take(1)))
    }

    @Test
    fun names() {
        val paris = ZoneId.of("Europe/Paris")
        assertEquals("Morning ride", RideSummary.nameFor(town.startedAt, paris))
        assertEquals("Evening ride", RideSummary.nameFor(town.startedAt + 11 * 3_600_000, paris))
        assertEquals("Night ride", RideSummary.nameFor(town.startedAt - 6 * 3_600_000, paris))
        val record = RideRecord("a", 0, 1, null, RideSummary.of(stats).copy(from = "Home", to = "Work"), true, true)
        assertEquals("Home to Work", record.title)
        assertEquals("Round trip from Home", record.copy(summary = record.summary!!.copy(to = "Home")).title)
        assertEquals("Sunday loop", record.copy(name = "Sunday loop").title)
    }

    @Test
    fun words() {
        assertEquals("850 m", RideText.distance(853.0))
        assertEquals("1.0 km", RideText.distance(998.0))
        assertEquals("42.3 km", RideText.distance(42_300.0))
        assertEquals("142 km", RideText.distance(142_300.0))
        assertEquals("1 h 12 min", RideText.duration(72 * 60_000L))
        assertEquals("2 h", RideText.duration(120 * 60_000L))
        assertEquals("1:12:05", RideText.clock(4_325_000))
        assertEquals("4:05", RideText.clock(245_000))
        assertEquals(
            "You rode 42 kilometres in 1 hour 12 minutes. Your ride report is on your phone.",
            RideText.spoken(RideSummary(42_300.0, 72 * 60_000L, 0, 0.0)),
        )
        assertEquals("You rode 1 kilometre in 1 minute. Your ride report is on your phone.", RideText.spoken(RideSummary(1_010.0, 40_000L, 0, 0.0)))
    }

    @Test
    fun gpxOpensElsewhere() {
        val points = town.recorded().take(5) + town.recorded().last().let { it.copy(t = it.t + 600_000) }
        val gpx = buildString { Gpx.write("Home & <away>", "App", points, this) }
        val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(gpx.byteInputStream())
        assertEquals("Home & <away>", doc.getElementsByTagName("name").item(0).textContent)
        assertEquals(6, doc.getElementsByTagName("trkpt").length)
        assertEquals("a gap starts a new part", 2, doc.getElementsByTagName("trkseg").length)
        assertFalse(gpx.contains("NaN"))
    }
}
