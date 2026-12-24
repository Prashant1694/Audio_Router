package com.audiorouter.ride.track

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A ride's totals so far. */
data class RideTotals(
    val points: Int = 0,
    val distanceM: Double = 0.0,
    val movingMs: Long = 0L,
    val topMps: Double = 0.0,
)

/**
 * The line of a ride while it grows: your own being recorded, or a friend's you follow. It only
 * ever gets longer, so whoever draws it asks for what's new ([from]). Safe from any thread.
 */
class RideLine {
    private val points = ArrayList<TrackPoint>()
    private val _totals = MutableStateFlow(RideTotals())

    /** Changes with every new point. */
    val totals: StateFlow<RideTotals> = _totals.asStateFlow()

    val size: Int get() = synchronized(points) { points.size }
    val first: TrackPoint? get() = synchronized(points) { points.firstOrNull() }
    val last: TrackPoint? get() = synchronized(points) { points.lastOrNull() }

    /** The points from number [index] on. */
    fun from(index: Int): List<TrackPoint> = synchronized(points) {
        if (index >= points.size) emptyList() else ArrayList(points.subList(index.coerceAtLeast(0), points.size))
    }

    fun all(): List<TrackPoint> = from(0)

    fun append(point: TrackPoint) = append(listOf(point))

    /** Adds those of [more] that are newer than what's there (a friend's phone sends some twice). */
    fun append(more: List<TrackPoint>) {
        synchronized(points) {
            var sum = _totals.value
            for (p in more) {
                val before = points.lastOrNull()
                if (before != null) {
                    val ms = p.t - before.t
                    if (ms <= 0) continue
                    val d = RideStats.stepM(before, p)
                    val moving = d / (ms / 1000.0) >= RideStats.MOVING_MPS
                    sum = sum.copy(distanceM = sum.distanceM + d, movingMs = sum.movingMs + if (moving) ms else 0)
                }
                points += p
                // A speed counts once the next point is there, exactly as in the report.
                val speed = if (before == null) 0f else RideStats.speedAt(points, points.size - 2)
                sum = sum.copy(points = points.size, topMps = maxOf(sum.topMps, speed.toDouble()))
            }
            _totals.value = sum
        }
    }
}
