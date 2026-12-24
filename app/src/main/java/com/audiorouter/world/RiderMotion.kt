package com.audiorouter.world

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * How a bike moves along its [path]: smoothly between the positions that come in about once a
 * second, leaning into curves, wheels turning, nose down when it brakes, a foot on the ground
 * when it stands. It plays a moment behind, so there's always a next position to ride to.
 */
internal class RiderMotion(val path: RidePath) {
    /** On the world map. */
    var x = 0.0
        private set
    var y = 0.0
        private set
    /** Compass degrees. */
    var heading = 0f
        private set
    /** Metres per second. */
    var speed = 0f
        private set
    /** Degrees, to the right. */
    var lean = 0f
        private set
    /** Degrees, to the left (as the model turns). */
    var steer = 0f
        private set
    /** Degrees nose up. */
    var pitch = 0f
        private set
    /** Metres rolled, for the wheels. */
    var rolled = 0.0
        private set
    /** Metres from the start of the path to where the bike is shown. */
    var along = 0.0
        private set
    /** 0 riding, 1 standing with a foot down. */
    var stands = 1f
        private set
    var braking = false
        private set
    /** Milliseconds since the newest position, seen from the time that's shown. */
    var late = 0L
        private set
    /** Up and down on an uneven road, in metres. */
    var bounce = 0f
        private set
    var ready = false
        private set

    private val at = DoubleArray(2)
    private val last = DoubleArray(2)
    /** Where the path says it is by now. The bike is shown [behind] metres after that, and catches up. */
    private var target = 0.0
    private var behind = 0.0
    /** The path moved sideways under the bike: what's left of that, in world map units. */
    private var restX = 0.0
    private var restY = 0.0
    private var push = 0f
    private var clock = 0.0

    /**
     * Moves on to the time [t] (as the path's points count it); [dt] seconds have passed on the
     * screen. [live]: ride on a little when no position comes. [rate]: how much faster than it
     * was ridden (in a replay).
     */
    fun update(t: Long, dt: Float, live: Boolean, rate: Float = 1f) {
        if (path.count == 0) return
        val metres = Mercator.metres(path.y[0])
        var m = path.alongAt(t)
        var v = path.paceAt
        late = (t - path.lastTime).coerceAtLeast(0)
        if (live && late > 0) {
            // Nothing newer yet: on in the same direction, slower and slower, for a few seconds at most.
            val s = min(late / 1000f, COAST_S)
            m += path.lastSpeed * (s - s * s / (2 * COAST_S))
            v = path.lastSpeed * (1 - s / COAST_S)
        }
        if (v < 0.4f) v = 0f

        val before = along
        val expected = v * dt * rate
        val jumped = !ready || abs(m - target - expected) > 90 + expected || dt >= 1f
        if (jumped) {
            behind = 0.0
        } else {
            // A position came late or early: catch up gently along the way.
            val surprise = m - target - expected
            if (abs(surprise) > 0.15 + 0.4 * expected) behind -= surprise
            behind *= exp(-dt / 0.45)
        }
        target = m
        along = m + behind
        // It waits rather than rolling backwards.
        if (!jumped && along < before && before - along < 15) along = before
        behind = along - m
        path.at(along, at)
        val moved = if (jumped) 0.0 else along - before

        if (jumped) {
            restX = 0.0
            restY = 0.0
        } else {
            val offX = at[0] - (last[0] + RidePath.east(heading) * moved / metres)
            val offY = at[1] - (last[1] - RidePath.north(heading) * moved / metres)
            if (hypot(offX, offY) * metres > 0.05 + 0.15 * abs(moved)) {
                restX -= offX
                restY -= offY
                if (hypot(restX, restY) * metres > 40) {
                    restX = 0.0
                    restY = 0.0
                }
            }
            val fade = exp(-dt / 0.4)
            restX *= fade
            restY *= fade
        }
        last[0] = at[0]
        last[1] = at[1]
        x = at[0] + restX
        y = at[1] + restY
        rolled += moved.coerceIn(-5.0, 5.0)
        clock += dt * (0.4 + v * 0.12)

        // Which way it points: where the path leads between its two wheels. Standing, it stays.
        val beyond = along > path.length
        val to = if (beyond) path.headingAt(path.length - 0.5, 2.0) else path.headingAt(along, SPAN)
        val previous = heading
        if (jumped) {
            ready = true
            speed = v
            push = 0f
            if (!to.isNaN()) heading = to
            stands = if (v < STAND) 1f else 0f
            lean = 0f
        } else if (!to.isNaN() && (v > 0.6f || abs(moved) > 0.02)) {
            val turn = RidePath.turn(heading, to)
            heading = (heading + turn * soft(dt, if (abs(turn) > 120) 0.5f else 0.14f) + 360) % 360
        }
        if (dt <= 0f) return

        val change = ((v - speed) / max(dt, 0.12f)).coerceIn(-9f, 6f)
        speed += (v - speed) * soft(dt, 0.12f)
        push += (change - push) * soft(dt, 0.35f)
        braking = if (braking) push < -0.5f || v < 0.5f else push < -1.2f
        pitch = (push * 0.38f).coerceIn(-2.6f, 1.4f)

        // How tight the curve is just ahead decides how far it leans.
        val look = (speed * 0.55f).coerceIn(2.5f, 16f).toDouble()
        val h1 = path.headingAt(along - look * 0.15, look)
        val h2 = path.headingAt(along + look * 0.85, look)
        val bend = if (h1.isNaN() || h2.isNaN() || beyond) 0f else Math.toRadians(RidePath.turn(h1, h2).toDouble()).toFloat() / look.toFloat()
        val leanTo = Math.toDegrees(atan((speed * speed * bend / 9.81f).toDouble())).toFloat().coerceIn(-38f, 38f)
        lean += (leanTo - lean) * soft(dt, 0.30f)
        val steerTo = if (speed < 0.4f) steer else -Math.toDegrees(atan(1.44 * bend)).toFloat().coerceIn(-30f, 30f) - RidePath.turn(previous, heading) * 0.2f
        steer += (steerTo - steer) * soft(dt, 0.25f)

        stands = (stands + (if (speed < STAND) dt else -dt) / 0.35f).coerceIn(0f, 1f)
        bounce = (sin(clock * 9.0) * 0.5 + sin(clock * 23.0) * 0.3).toFloat() * 0.0035f * min(speed / 8f, 1.6f)
    }

    private fun soft(dt: Float, seconds: Float) = 1 - exp(-dt / seconds)

    companion object {
        private const val COAST_S = 3f
        private const val STAND = 0.7f
        private const val SPAN = 2.4
    }
}
