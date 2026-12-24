package com.audiorouter.live

import com.audiorouter.data.E2e
import com.audiorouter.ride.track.TrackCodec
import com.audiorouter.ride.track.TrackPoint

/**
 * What a rider's phone sends to the people who follow, sealed with the ride's own key so that the
 * server only passes on bytes: finished pieces of the line, and where the rider is right now.
 */
internal object LiveCrypt {
    /** Where the rider is now: the [points] since the last finished piece. [battery]: of their phone, in percent. */
    class Now(val points: List<TrackPoint>, val battery: Int?)

    fun sealNow(key: String, live: String, points: List<TrackPoint>, battery: Int?): String {
        val head = byteArrayOf(VERSION, (battery?.coerceIn(0, 100) ?: UNKNOWN).toByte())
        return E2e.sealLive(key, head + TrackCodec.encode(points), "$live now")
    }

    /** Throws [E2e.OpenError] or [TrackCodec.BadTrack] if it isn't what it should be. */
    fun openNow(key: String, live: String, sealed: String): Now {
        val plain = E2e.openLive(key, sealed, "$live now")
        if (plain.size < 2 || plain[0] != VERSION) throw E2e.OpenError("from a newer version")
        val battery = plain[1].toInt() and 0xFF
        return Now(TrackCodec.decode(plain.copyOfRange(2, plain.size)), battery.takeIf { it <= 100 })
    }

    /** Piece number [n]. The number is bound in, so pieces can't be swapped or repeated on the way. */
    fun sealPiece(key: String, live: String, n: Int, points: List<TrackPoint>): String =
        E2e.sealLive(key, TrackCodec.encode(points), "$live piece $n")

    fun openPiece(key: String, live: String, n: Int, sealed: String): List<TrackPoint> =
        TrackCodec.decode(E2e.openLive(key, sealed, "$live piece $n"))

    private const val VERSION: Byte = 1
    private const val UNKNOWN = 255
}
