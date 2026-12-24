package com.audiorouter.ui

import com.audiorouter.R
import com.audiorouter.ride.track.RideEvent
import com.audiorouter.ride.track.RideRecord
import com.audiorouter.ride.track.RideReport
import com.audiorouter.ride.track.RideStats
import com.audiorouter.ride.track.RideSummary
import com.audiorouter.ride.track.TestRide
import com.audiorouter.world.Sun
import java.time.Instant
import java.time.ZoneId
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** What the report of a ride says, and the numbers behind its charts. */
class ReportTest {
    private val zone = TimeZone.getDefault()

    @Before
    fun paris() = TimeZone.setDefault(TimeZone.getTimeZone("Europe/Paris"))

    @After
    fun back() = TimeZone.setDefault(zone)

    private val day = 24 * 3600_000L
    private val now = Instant.parse("2026-12-20T17:00:00Z").toEpochMilli()

    private fun ride(id: String, daysAgo: Double, km: Double, climb: Double? = null) = RideRecord(
        id, now - (daysAgo * day).toLong(), now - (daysAgo * day).toLong() + 3600_000, null,
        RideSummary(km * 1000, 3600_000, 3000_000, 20.0, climb), barometer = false, seaLevel = true,
    )

    private fun texts(ride: RideRecord, vararg others: RideRecord) = highlights(ride, others.toList() + ride).map { it.text }

    @Test
    fun highlightsAreTrue() {
        val today = ride("t", 0.0, 42.0, climb = 340.0)
        assertEquals(listOf("Your first recorded ride"), texts(today))
        assertEquals(
            listOf("Your longest ride so far", "Your biggest climb so far", "60.0 km in 7 days"),
            texts(today, ride("a", 3.0, 18.0, 90.0), ride("b", 20.0, 30.0, 200.0)),
        )
        assertEquals("nothing special", emptyList<String>(), texts(today, ride("a", 9.0, 80.0, 500.0), ride("b", 20.0, 90.0, 400.0)))
        // Rides that came later don't count: a report says the same next year.
        assertEquals(
            listOf("Your longest ride so far", "Your biggest climb so far"),
            texts(today, ride("a", 9.0, 8.0, 5.0), ride("b", 20.0, 9.0, 4.0), ride("later", -5.0, 300.0, 900.0)),
        )
        assertTrue("speed is never praised", texts(today, ride("a", 3.0, 80.0), ride("b", 20.0, 90.0)).none { "fast" in it.lowercase() })
    }

    @Test
    fun theStoryIsInOrder() {
        val stats = RideStats.of(TestRide.town().recorded())
        val t = stats.startedAt
        val events = listOf(
            RideEvent(t + 100_000, RideEvent.Kind.MESSAGE, "Asha"),
            RideEvent(t + 130_000, RideEvent.Kind.MESSAGE, "Asha"),
            RideEvent(t + 150_000, RideEvent.Kind.MESSAGE, "Ben"),
            RideEvent(t + 170_000, RideEvent.Kind.REPLY, "Ben"),
            RideEvent(t + 200_000, RideEvent.Kind.CALL, "Asha, 2 min"),
            RideEvent(stats.endedAt + 10 * 60_000, RideEvent.Kind.MESSAGE, "Late"),
        )
        val ride = RideRecord("r", t, stats.endedAt, null, RideSummary.of(stats).copy(from = "Home", to = "Office"), false, true)
        val steps = happenings(RideReport(ride, stats, events), ride, mapOf(stats.stops.last().from to "Vincennes"))
        assertEquals(steps.map { it.at }.sorted(), steps.map { it.at })
        assertEquals("Set off, Home", steps.first().title)
        assertEquals("Arrived, Office", steps.last().title)
        val titles = steps.map { it.title }
        assertTrue("$titles", titles.containsAll(listOf("2 messages from Asha", "Message from Ben", "Replied to Ben", "Call with Asha, 2 min")))
        assertFalse("after the ride", titles.any { "Late" in it })
        val stop = steps.last { it.icon == R.drawable.ic_pause }
        assertTrue("${stop.detail}", stop.detail!!.startsWith("Vincennes, after "))
        assertEquals(1, titles.count { it.startsWith("Fastest") })
    }

    @Test
    fun weeksCountFromToday() {
        val rides = listOf(ride("a", 0.0, 10.0), ride("b", 6.2, 5.0), ride("c", 7.2, 20.0), ride("d", 55.0, 7.0), ride("e", 57.0, 99.0), ride("future", -1.5, 50.0))
        assertEquals(listOf(7.0, 0.0, 0.0, 0.0, 0.0, 0.0, 20.0, 15.0), weekly(rides, now).map { it / 1000 })
    }

    @Test
    fun scalesHaveRoundNumbers() {
        assertEquals(listOf(0f, 25f, 50f, 75f), cleanTicks(0f, 68f))
        assertEquals(listOf(0f, 20f, 40f, 60f), cleanTicks(0f, 59f))
        assertEquals(listOf(300f, 400f, 500f, 600f), cleanTicks(316f, 547f))
        assertEquals(listOf(0f, 10f, 20f), cleanTicks(0f, 20f, 2))
        for ((low, high) in listOf(0f to 0.4f, 0f to 7f, -12f to 3f, 811f to 812f, 0f to 1234f, 5f to 5f)) {
            val ticks = cleanTicks(low, high)
            assertTrue("$low..$high: $ticks", ticks.first() <= low + 1e-3 && ticks.last() >= high - 1e-3 && ticks.size in 2..7)
        }
    }

    @Test
    fun theWholeWayIsSeenByDaylight() {
        val night = RideStats.of(TestRide(startedAt = Instant.parse("2026-12-20T21:00:00Z").toEpochMilli()).leg(600, 14.0).recorded())
        val light = daylightNear(night)
        val p = night.points.first()
        assertTrue(Sun.at(light, p.lat, p.lng).elevation > 17)
        assertTrue("on the same or the next day", kotlin.math.abs(light - night.startedAt) < 15 * 3600_000L)
        val noon = RideStats.of(TestRide(startedAt = Instant.parse("2026-06-21T11:00:00Z").toEpochMilli()).leg(600, 14.0).recorded())
        assertEquals("as it was", noon.startedAt + noon.totalMs / 2, daylightNear(noon))
    }

    @Test
    fun aRideHasANameFromItsHour() {
        val paris = ZoneId.of("Europe/Paris")
        assertEquals("Evening ride", RideSummary.nameFor(now, paris))
        assertEquals("Night ride", RideSummary.nameFor(now + 5 * 3600_000, paris))
    }
}
