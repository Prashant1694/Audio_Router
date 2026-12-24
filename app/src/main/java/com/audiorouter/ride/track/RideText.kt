package com.audiorouter.ride.track

import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Distances, times and speeds in words. */
object RideText {
    /** "850 m", "42.3 km", "142 km". */
    fun distance(m: Double): String = when {
        m < 995 -> "${(m / 10).roundToInt() * 10} m"
        m < 99_950 -> String.format(Locale.US, "%.1f km", m / 1000)
        else -> "${(m / 1000).roundToInt()} km"
    }

    /** "50 s", "45 min", "1 h 12 min". */
    fun duration(ms: Long): String {
        val seconds = (ms / 1000.0).roundToLong()
        if (seconds < 60) return "$seconds s"
        val minutes = (seconds / 60.0).roundToLong()
        if (minutes < 60) return "$minutes min"
        return "${minutes / 60} h" + if (minutes % 60 > 0) " ${minutes % 60} min" else ""
    }

    /** "4:05", "1:12:05". */
    fun clock(ms: Long): String {
        val s = ms.coerceAtLeast(0) / 1000
        return if (s < 3600) String.format(Locale.US, "%d:%02d", s / 60, s % 60) else String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    }

    fun kmh(mps: Double): Int = (mps * 3.6).roundToInt()

    fun speed(mps: Double): String = "${kmh(mps)} km/h"

    fun metres(m: Double): String = "${m.roundToInt()} m"

    /** For the earphones: "You rode 42 kilometres in 1 hour 12 minutes." */
    fun spoken(s: RideSummary): String {
        val km = s.distanceM / 1000
        val far = when {
            km < 1 -> "${(s.distanceM / 50).roundToInt() * 50} metres"
            km < 10 -> String.format(Locale.US, "%.1f", km).removeSuffix(".0") + " kilometres"
            else -> "${km.roundToInt()} kilometres"
        }.let { if (it == "1 kilometres") "1 kilometre" else it }
        val minutes = (s.totalMs / 60_000.0).roundToLong().coerceAtLeast(1)
        val hours = minutes / 60
        val time = listOfNotNull(
            if (hours > 0) plural(hours, "hour") else null,
            if (minutes % 60 > 0) plural(minutes % 60, "minute") else null,
        ).joinToString(" ")
        return "You rode $far in $time. Your ride report is on your phone."
    }

    private fun plural(n: Long, word: String) = if (n == 1L) "1 $word" else "$n ${word}s"
}
