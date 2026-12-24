package com.audiorouter.ride.track

/** Which moment of a finished ride was where on its way, for playing it again. */
class RideTime(private val stats: RideStats) {
    private val points = stats.points

    /** Metres from the start at the time [t]. */
    fun metresAt(t: Long): Double {
        val i = indexAt(t)
        if (i >= points.lastIndex) return stats.distanceM
        val a = points[i]
        val b = points[i + 1]
        val part = ((t - a.t).toDouble() / (b.t - a.t)).coerceIn(0.0, 1.0)
        return stats.along[i] + (stats.along[i + 1] - stats.along[i]) * part
    }

    /** When it was [m] metres from the start; at a place where you stood: when you rode on. */
    fun timeAt(m: Double): Long {
        val i = stats.indexAt(m)
        if (i >= points.lastIndex) return stats.endedAt
        val step = stats.along[i + 1] - stats.along[i]
        val part = if (step <= 0) 0.0 else ((m - stats.along[i]) / step).coerceIn(0.0, 1.0)
        return points[i].t + ((points[i + 1].t - points[i].t) * part).toLong()
    }

    /** The last recorded point at or before [t]. */
    fun indexAt(t: Long): Int {
        var low = 0
        var high = points.size - 1
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (points[mid].t <= t) low = mid else high = mid - 1
        }
        return low
    }

    /** The break at the time [t], if there's more left of it than [leaveMs]: nobody wants to watch a parked bike. */
    fun breakAt(t: Long, leaveMs: Long): Stop? = stats.stops.firstOrNull { t >= it.from + leaveMs && t < it.to - leaveMs }

    /** How much faster than life a replay goes at first, so that it takes about a minute. */
    fun usualRate(): Float {
        val riding = stats.totalMs - stats.stops.sumOf { it.ms }
        return RATES.firstOrNull { riding / it <= 80_000 } ?: RATES.last()
    }

    companion object {
        val RATES = listOf(1f, 2f, 5f, 10f, 20f, 50f, 100f)
    }
}
