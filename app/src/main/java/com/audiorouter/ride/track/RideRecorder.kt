package com.audiorouter.ride.track

import android.util.Log
import com.audiorouter.ride.Locator
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The ride being recorded. */
class Recording(val id: String, val startedAt: Long) {
    val line = RideLine()

    /** The number of the piece being filled: 0, 1, … */
    var piece = 0
        internal set
    internal val filling = ArrayList<TrackPoint>()

    /** The points since the last finished piece. */
    val current: List<TrackPoint> get() = ArrayList(filling)
}

/**
 * Records a ride: the GPS and air pressure of [com.audiorouter.ride.RideSensors] become a clean
 * line in the [RideStore], from which the report is made. Someone who shares the ride live gets
 * the same points through [onPoint] and [onPiece]. Main thread only (writing happens elsewhere).
 */
class RideRecorder(
    private val store: RideStore,
    private val scope: CoroutineScope,
    /** One thing at a time, so pieces are written in order. */
    private val io: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
) {
    private val _current = MutableStateFlow<Recording?>(null)
    val current: StateFlow<Recording?> = _current.asStateFlow()

    /** A new point of the ride. */
    var onPoint: ((TrackPoint) -> Unit)? = null

    /** Piece [n] is finished: it won't change any more. */
    var onPiece: ((n: Int, points: List<TrackPoint>) -> Unit)? = null

    private var filter = TrackFilter()
    private var heights = HeightFilter()
    private var barometer = false
    private var seaLevel = false
    private var savedAt = 0L

    /** Starts recording. [resume]: carry on with the ride that was being recorded when the app was closed. */
    fun begin(startedAt: Long, resume: Boolean) {
        if (_current.value != null) return
        filter = TrackFilter()
        heights = HeightFilter()
        barometer = false
        seaLevel = false
        savedAt = 0L
        val old = if (resume) runCatching { store.unfinished().firstOrNull { it.startedAt == startedAt } }.getOrNull() else null
        val recording = Recording(old?.id ?: newId(), startedAt)
        if (old != null) {
            barometer = old.barometer
            seaLevel = old.seaLevel
            for (piece in runCatching { store.pieces(old.id) }.getOrDefault(emptyList())) {
                recording.line.append(piece.points)
                if (piece.done) {
                    recording.piece = piece.n + 1
                } else {
                    recording.piece = piece.n
                    recording.filling += piece.points
                }
            }
            recording.line.last?.let { filter.resumeAt(it) }
        } else {
            write { store.begin(recording.id, startedAt) }
        }
        _current.value = recording
    }

    fun onPressure(hPa: Float, t: Long) {
        if (_current.value == null) return
        if (!barometer) {
            barometer = true
            saveHeightsKind()
        }
        heights.onPressure(hPa, t)
    }

    fun onFix(fix: Locator.Fix) {
        val recording = _current.value ?: return
        val raw = TrackPoint(
            t = fix.atMs,
            lat = fix.lat,
            lng = fix.lng,
            speed = fix.speedMps ?: Float.NaN,
            bearing = fix.bearing ?: Float.NaN,
            acc = fix.accuracyM ?: Float.NaN,
        )
        val point = filter.add(raw)?.copy(alt = heights.at(fix.altM ?: Float.NaN, fix.atMs))?.let(TrackCodec::rounded) ?: return
        if (fix.seaLevel && !seaLevel) {
            seaLevel = true
            saveHeightsKind()
        }
        recording.line.append(point)
        recording.filling += point
        onPoint?.invoke(point)
        val from = recording.filling.first().t
        if (point.t - from >= PIECE_MS || recording.filling.size >= PIECE_POINTS) {
            finishPiece(recording)
        } else if (point.t - savedAt >= SAVE_MS) {
            savedAt = point.t
            val n = recording.piece
            val points = recording.current
            write { store.savePiece(recording.id, n, points, done = false) }
        }
    }

    /** Something for the ride's report. */
    fun note(kind: RideEvent.Kind, detail: String?) {
        val ride = _current.value?.id ?: return
        val event = RideEvent(System.currentTimeMillis(), kind, detail)
        write { store.addEvent(ride, event) }
    }

    /**
     * Ends the recording. The ride's id once its report is ready, or null if it was too short to
     * be a ride (it's forgotten then).
     */
    suspend fun end(): String? {
        val recording = _current.value ?: return null
        if (recording.filling.isNotEmpty()) finishPiece(recording)
        _current.value = null
        return withContext(io) { close(recording.id, recording.line.all(), barometer) }
    }

    /** Gives rides that were cut off (an empty battery, an update of the app) their end. Skips the one at [except]. */
    suspend fun repair(except: Long?) = withContext(io) {
        runCatching {
            for (ride in store.unfinished()) {
                if (ride.startedAt == except || ride.id == _current.value?.id) continue
                close(ride.id, store.points(ride.id), ride.barometer)
            }
        }.onFailure { Log.w(TAG, "Couldn't repair cut-off rides", it) }
        Unit
    }

    /** Forgets the ride being recorded without a report (signing out). */
    fun drop() {
        _current.value = null
    }

    /** Works out the summary and marks the ride as finished. Null: too short, so it's deleted. */
    private fun close(id: String, points: List<TrackPoint>, barometer: Boolean): String? {
        val stats = RideStats.of(points, barometer)
        if (stats.distanceM < MIN_RIDE_M) {
            store.delete(id)
            return null
        }
        store.finish(id, stats.endedAt, RideSummary.of(stats))
        return id
    }

    private fun finishPiece(recording: Recording) {
        val n = recording.piece
        val points = recording.current
        recording.filling.clear()
        recording.piece = n + 1
        savedAt = points.last().t
        write { store.savePiece(recording.id, n, points, done = true) }
        onPiece?.invoke(n, points)
    }

    private fun saveHeightsKind() {
        val ride = _current.value?.id ?: return
        val pressure = barometer
        val sea = seaLevel
        write { store.setHeights(ride, pressure, sea) }
    }

    private fun write(block: () -> Unit) {
        scope.launch(io) { runCatching(block).onFailure { Log.w(TAG, "Couldn't save the ride", it) } }
    }

    companion object {
        private const val TAG = "AudioRouter"
        private const val PIECE_MS = 30_000L
        private const val PIECE_POINTS = 60
        private const val SAVE_MS = 8_000L
        /** Shorter than this wasn't a ride: no report. */
        const val MIN_RIDE_M = 150.0

        fun newId(): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) })
    }
}
