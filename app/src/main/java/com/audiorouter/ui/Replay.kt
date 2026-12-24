package com.audiorouter.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.audiorouter.ride.track.RideStats
import com.audiorouter.ride.track.RideTime
import com.audiorouter.ride.track.Stop

/** A finished ride being played: which moment is shown, and how fast time goes. */
@Stable
internal class Replay(private val stats: RideStats) {
    private val time = RideTime(stats)

    /** The moment shown (a time during the ride). */
    var at by mutableLongStateOf(stats.endedAt)
        private set
    var playing by mutableStateOf(false)
        private set
    /** How many times faster than it was ridden. */
    var rate by mutableFloatStateOf(time.usualRate())
        private set
    /** The break that was just skipped. */
    var skipped by mutableStateOf<Stop?>(null)
        private set
    private var rest = 0f

    val metres: Double get() = time.metresAt(at)
    /** How far along the way, 0..1. */
    val part: Float get() = if (stats.distanceM <= 0) 0f else (metres / stats.distanceM).toFloat().coerceIn(0f, 1f)
    val atEnd: Boolean get() = at >= stats.endedAt

    fun toggle() {
        if (!playing && at >= stats.endedAt - 300) at = stats.startedAt
        playing = !playing
    }

    fun play() {
        if (!playing) toggle()
    }

    fun pause() {
        playing = false
    }

    fun seek(part: Float) {
        skipped = null
        at = if (part >= 1f) stats.endedAt else time.timeAt(part.coerceAtLeast(0f) * stats.distanceM)
    }

    fun seekToEnd() {
        pause()
        skipped = null
        at = stats.endedAt
    }

    fun nextRate() {
        rate = RideTime.RATES[(RideTime.RATES.indexOf(rate) + 1) % RideTime.RATES.size]
    }

    /** [seconds] have passed on the screen. */
    fun step(seconds: Float) {
        if (!playing) return
        rest += seconds.coerceAtMost(0.25f) * 1000 * rate
        val ms = rest.toLong()
        rest -= ms
        var next = at + ms
        // Breaks take a second and a half: arriving, and setting off again.
        val leave = (750 * rate).toLong().coerceIn(750, 30_000)
        time.breakAt(next, leave)?.let {
            skipped = it
            next = it.to - leave
        }
        if (skipped?.let { next > it.to + leave * 2 } == true) skipped = null
        if (next >= stats.endedAt) {
            next = stats.endedAt
            playing = false
        }
        at = next
    }
}
