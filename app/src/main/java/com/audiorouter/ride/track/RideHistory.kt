package com.audiorouter.ride.track

import android.util.Log
import com.audiorouter.ride.Place
import com.audiorouter.world.PlaceName
import com.audiorouter.world.PlaceNames
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Everything about one finished ride. */
class RideReport(val ride: RideRecord, val stats: RideStats, val events: List<RideEvent>)

/** Your finished rides, for the list and the reports. */
class RideHistory internal constructor(
    private val store: RideStore,
    private val scope: CoroutineScope,
    private val names: PlaceNames,
    /** The places you saved, "Home" and the like: their names come first. */
    private val saved: () -> List<Place>,
) {
    private val _rides = MutableStateFlow<List<RideRecord>?>(null)
    /** The newest first. Null until loaded ([refresh]). */
    val rides: StateFlow<List<RideRecord>?> = _rides.asStateFlow()

    fun refresh() {
        scope.launch { load() }
    }

    private suspend fun load() {
        _rides.value = withContext(Dispatchers.IO) { runCatching { store.rides() }.getOrElse { _rides.value ?: emptyList() } }
    }

    /** Null: there's no such ride (any more). */
    suspend fun report(id: String): RideReport? = withContext(Dispatchers.IO) {
        val ride = store.ride(id)?.takeIf { it.endedAt != null } ?: return@withContext null
        val points = store.points(id)
        if (points.size < 2) return@withContext null
        RideReport(ride, RideStats.of(points, ride.barometer), store.events(id))
    }

    suspend fun rename(id: String, name: String?) {
        withContext(Dispatchers.IO) { store.rename(id, name) }
        load()
    }

    suspend fun delete(id: String) {
        withContext(Dispatchers.IO) { store.delete(id) }
        load()
    }

    /** Names the places where the ride began and ended, once there's internet. True if that's known now. */
    suspend fun nameEnds(report: RideReport): Boolean {
        val summary = report.ride.summary ?: return false
        if (summary.from != null || summary.to != null) return true
        val first = report.stats.points.first()
        val last = report.stats.points.last()
        val ends = try {
            withContext(Dispatchers.IO) { Ends.of(whereIs(first), whereIs(last), Ground.distanceM(first, last), report.stats.distanceM) }
        } catch (e: IOException) {
            return false
        } ?: return false
        withContext(Dispatchers.IO) { store.setSummary(report.ride.id, summary.copy(from = ends.from, to = ends.to)) }
        load()
        return true
    }

    /** What a place on the ride is called. Null: nothing is known, or there's no internet. */
    suspend fun placeAt(lat: Double, lng: Double): String? = withContext(Dispatchers.IO) {
        try {
            savedAt(lat, lng) ?: names.at(lat, lng)?.short()
        } catch (e: IOException) {
            Log.i("AudioRouter", "No place names: ${e.message}")
            null
        }
    }

    private fun savedAt(lat: Double, lng: Double): String? =
        saved().filter { it.distanceM(lat, lng) <= it.radiusM + 50 }.minByOrNull { it.distanceM(lat, lng) }?.name

    private fun whereIs(p: TrackPoint): PlaceName? = savedAt(p.lat, p.lng)?.let { PlaceName(it, null) } ?: names.at(p.lat, p.lng)
}

/** What the start and the end of a ride are called: [to] is the same as [from] for a round trip, and null if there's only one name for both. */
data class Ends(val from: String, val to: String?) {
    companion object {
        private const val ROUND_TRIP_M = 500.0
        private const val FAR_M = 25_000.0

        /** [apartM]: how far the start and the end are apart. [lengthM]: how long the ride was. */
        fun of(from: PlaceName?, to: PlaceName?, apartM: Double, lengthM: Double): Ends? {
            val one = from ?: to ?: return null
            // (Just around the corner isn't a round trip.)
            if (apartM < ROUND_TRIP_M && apartM < lengthM / 4) return one.short().let { Ends(it, it) }
            if (from == null || to == null) return Ends(one.short(), null)
            // From one city to another their names say more than those of the streets around.
            val far = apartM > FAR_M && from.short(far = true) != to.short(far = true)
            val a = from.short(far)
            val b = to.short(far)
            return if (a != b) Ends(a, b) else Ends(a, null)
        }
    }
}
