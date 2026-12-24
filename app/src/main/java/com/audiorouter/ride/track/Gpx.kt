package com.audiorouter.ride.track

import java.time.Instant
import java.util.Locale

/** A ride as a GPX file, which other map and ride apps can open. */
object Gpx {
    fun write(name: String, app: String, points: List<TrackPoint>, out: Appendable) {
        out.append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        out.append("""<gpx version="1.1" creator="${escape(app)}" xmlns="http://www.topografix.com/GPX/1/1">""").append('\n')
        points.firstOrNull()?.let { out.append("  <metadata><time>${Instant.ofEpochMilli(it.t)}</time></metadata>\n") }
        out.append("  <trk>\n    <name>${escape(name)}</name>\n    <trkseg>\n")
        points.forEachIndexed { i, p ->
            val before = points.getOrNull(i - 1)
            // A new part after a stretch without GPS, so apps don't draw a straight line through it.
            if (before != null && p.t - before.t > GAP_MS && Ground.distanceM(before, p) > GAP_M) out.append("    </trkseg>\n    <trkseg>\n")
            out.append(String.format(Locale.US, "      <trkpt lat=\"%.6f\" lon=\"%.6f\">", p.lat, p.lng))
            if (!p.alt.isNaN()) out.append(String.format(Locale.US, "<ele>%.1f</ele>", p.alt))
            out.append("<time>${Instant.ofEpochMilli(p.t)}</time></trkpt>\n")
        }
        out.append("    </trkseg>\n  </trk>\n</gpx>\n")
    }

    private fun escape(text: String) = buildString {
        for (c in text) when {
            c == '&' -> append("&amp;")
            c == '<' -> append("&lt;")
            c == '>' -> append("&gt;")
            c == '"' -> append("&quot;")
            c < ' ' -> append(' ')
            else -> append(c)
        }
    }

    private const val GAP_MS = 60_000L
    private const val GAP_M = 200.0
}
