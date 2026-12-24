package com.audiorouter.world

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan

/** The camera for one picture. Everything is measured from the point it looks at, on the ground: x east, y north, z up, in metres. */
internal class Camera(
    /** That point, on the world map. */
    val x: Double,
    val y: Double,
    val eye: V,
    /** What it looks at (above the ground point). */
    val at: V,
    val distance: Float,
    /** Degrees below the horizon, and the compass direction it looks in. */
    val pitch: Float,
    val yaw: Float,
    fovY: Float,
    val width: Int,
    val height: Int,
    /** The point looked at is this much above the middle of the picture (half heights). */
    shift: Float,
    /** And this much to the right of it (half widths). */
    aside: Float = 0f,
) {
    /** Metres of one world map unit here. */
    val metres = Mercator.metres(y)
    /** Metres a pixel covers one metre away. */
    val pixel = 2 * tan(Math.toRadians(fovY / 2.0)).toFloat() / height
    private val near = min(max(eye.z * 0.12f, 0.2f), max(0.3f, distance * 0.05f))
    val far = max(25_000f, eye.z * 25)

    private val projection = Mat4.perspective(fovY, width.toFloat() / height, near, far).also {
        it[8] = -aside
        it[9] = -shift
    }
    /** Also right when it looks straight down: then up is where the camera is turned to. */
    private val up = V(RidePath.east(yaw), RidePath.north(yaw), 1f)
    val view: FloatArray = Mat4.mul(projection, Mat4.look(eye, at, up))
    /** From the screen to directions. */
    val back: FloatArray = Mat4.invert(Mat4.mul(projection, Mat4.look(V(0f, 0f, 0f), at - eye, up)))
    /** Where the horizon is, from -1 (bottom of the picture) to 1; beyond that if it isn't in the picture. */
    val horizon = (tan(Math.toRadians(pitch.toDouble().coerceAtMost(89.0))) / tan(Math.toRadians(fovY / 2.0))).toFloat() + shift

    /** Where ground this far ahead is in the picture, from -1 (bottom) to 1. */
    fun heightOf(metresAhead: Float): Float {
        val below = Math.toDegrees(atan(eye.z / metresAhead.toDouble()))
        val steep = min(pitch.toDouble(), 89.0)
        return horizon - ((tan(Math.toRadians(steep)) - tan(Math.toRadians(steep - below))) / (pixel * height / 2)).toFloat()
    }

    /** The six sides of what's in the picture: a, b, c, d with a·x + b·y + c·z + d ≥ 0 inside. */
    private val planes = Array(5) { k ->
        val row = k / 2
        val sign = if (k % 2 == 0) 1f else -1f
        FloatArray(4) { c -> view[c * 4 + 3] + sign * view[c * 4 + row] }
    }

    /** Whether any of a box on the ground, up to [top] high, can be in the picture. */
    fun sees(x0: Float, y0: Float, x1: Float, y1: Float, top: Float): Boolean {
        for (p in planes) {
            val best = p[0] * (if (p[0] > 0) x1 else x0) + p[1] * (if (p[1] > 0) y1 else y0) + p[2] * (if (p[2] > 0) top else 0f) + p[3]
            if (best < 0) return false
        }
        return true
    }

    /** Metres from the eye to the nearest point of a rectangle on the ground. */
    fun distanceTo(x0: Float, y0: Float, x1: Float, y1: Float): Float {
        val dx = max(max(x0 - eye.x, eye.x - x1), 0f)
        val dy = max(max(y0 - eye.y, eye.y - y1), 0f)
        return Mat4.length(dx, dy, eye.z)
    }

    /** Metres east and north of the camera's point. */
    fun east(worldX: Double) = ((worldX - x) * metres).toFloat()
    fun north(worldY: Double) = ((y - worldY) * metres).toFloat()
}

/** Something that follows softly. */
internal class Spring(var value: Double) {
    var velocity = 0.0

    /** [speed]: how quickly it follows (per second). Never overshoots. */
    fun to(target: Double, speed: Double, dt: Double) {
        val d = value - target
        val e = exp(-speed * dt)
        val n = (velocity + speed * d) * dt
        velocity = (velocity - speed * n) * e
        value = target + (d + n) * e
    }

    fun set(v: Double) {
        value = v
        velocity = 0.0
    }
}

/** Moves the camera: behind the bike, over the map, or over the whole route, always softly, and as the fingers want. */
internal class CameraRig {
    enum class Mode { RIDE, MAP, ROUTE }

    var mode = Mode.RIDE
        private set
    /** Turns slowly around by itself (over a finished route). */
    var turntable = false
    /** How many times faster than life the rider goes: the camera keeps more distance then. */
    var pace = 1f

    private var x = 0.5
    private var y = 0.5
    /** The rest of a move from where the camera was before, in world map units. */
    private var restX = 0.0
    private var restY = 0.0
    private val yaw = Spring(0.0)
    private val pitch = Spring(14.0)
    /** Logarithm of the distance: zooming feels even that way. */
    private val far = Spring(ln(9.0))
    private var userYaw = 0.0
    private var userPitch = 0.0
    private var zoom = 0.0
    private var idle = 100f
    private var held = false
    private var spin = 0.0
    private var flingX = 0f
    private var flingY = 0f
    /** The map was pushed away from the rider. */
    var free = false
        private set
    private var freeX = 0.0
    private var freeY = 0.0
    private var ready = false
    private var wide = 0f
    /** The tangent of half the picture's height, as it was drawn last. */
    private var viewTan = 0.7

    fun show(mode: Mode) {
        if (this.mode == mode && !free) return recenter()
        this.mode = mode
        recenter()
    }

    /** Back behind the rider, at the usual distance. */
    fun recenter() {
        free = false
        flingX = 0f
        flingY = 0f
        // Not all the way round if the camera has been turned several times.
        yaw.value %= 360
        userYaw = 0.0
        userPitch = 0.0
        zoom = 0.0
        spin = 0.0
    }

    /** The next picture shows where it's going at once, without the flight there. */
    fun jump() {
        ready = false
        restX = 0.0
        restY = 0.0
    }

    // ---------------------------------------------------------------- fingers

    fun touch(down: Boolean) {
        if (down) {
            flingX = 0f
            flingY = 0f
        }
        held = down
        idle = 0f
    }

    /** One finger moved by a part of the picture's height. */
    fun drag(dx: Float, dy: Float) {
        idle = 0f
        if (mode == Mode.RIDE && far.value < ln(OVERVIEW_M)) {
            userYaw -= dx * 170
            userPitch += dy * 85
        } else {
            pan(dx, dy)
        }
    }

    private fun pan(dx: Float, dy: Float) {
        if (!free) {
            free = true
            freeX = x + restX
            freeY = y + restY
            restX = 0.0
            restY = 0.0
        }
        val d = exp(far.value) * viewTan * 2 / Mercator.metres(freeY)
        val a = Math.toRadians(yaw.value)
        val right = -dx * d
        val ahead = dy * d / max(sin(Math.toRadians(pitch.value)), 0.35)
        freeX += right * cos(a) + ahead * sin(a)
        freeY -= -right * sin(a) + ahead * cos(a)
        freeY = freeY.coerceIn(0.02, 0.98)
        freeX = freeX.coerceIn(0.0, 1.0)
    }

    /** Lets go of the map while it moves: it runs out. */
    fun fling(vx: Float, vy: Float) {
        flingX = vx.coerceIn(-4f, 4f)
        flingY = vy.coerceIn(-4f, 4f)
    }

    /** Closer to the map; behind the bike: back to the usual view. */
    fun doubleTap() {
        if (mode == Mode.RIDE) recenter() else pinch(2f)
    }

    fun pinch(factor: Float) {
        idle = 0f
        zoom -= ln(factor.coerceIn(0.5f, 2f).toDouble())
    }

    fun twist(degrees: Float) {
        idle = 0f
        userYaw -= degrees
    }

    /** Two fingers up or down: flatter or steeper. */
    fun tilt(dy: Float) {
        idle = 0f
        userPitch += dy * 70
    }

    // ---------------------------------------------------------------- every picture

    /**
     * Moves the camera on by [dt] seconds. [subject]: the rider it follows. [box]: the route on
     * the world map (west, north, east, south). [aspect]: width by height of the picture, of
     * which [clear] (a part of the height) and [across] (a part of the width) aren't covered.
     */
    fun update(dt: Float, subject: RiderMotion?, box: DoubleArray?, aspect: Float, clear: Float = 1f, across: Float = 1f) {
        if (!held && abs(flingX) + abs(flingY) > 0.02f) {
            val idleBefore = idle
            drag(flingX * dt, flingY * dt)
            idle = idleBefore
            flingX *= exp(-dt / 0.28f)
            flingY *= exp(-dt / 0.28f)
        }
        if (!held) idle += dt
        val rider = subject?.takeIf { it.ready }
        val speed = rider?.speed ?: 0f
        wide += ((speed / 32f).coerceIn(0f, 1f) - wide) * (1 - exp(-dt / 1.2f))

        var goalX = x
        var goalY = y
        val base: Double
        var toYaw = yaw.value
        var toPitch: Double
        when (mode) {
            Mode.RIDE -> {
                base = ln(RIDE_M * (1 + 0.20 * wide) * pace.toDouble().pow(0.75))
                if (rider != null) {
                    goalX = rider.x
                    goalY = rider.y
                    toYaw = rider.heading.toDouble()
                }
                toPitch = steepness(exp(base + zoom))
                // Riding on, the camera comes back behind the bike by itself.
                if (idle > 6 && speed > 2) {
                    val k = 1 - exp(-dt / 0.9)
                    userYaw -= RidePath.turn(0f, userYaw.toFloat()) * k
                    userPitch -= userPitch * k
                }
            }
            Mode.MAP -> {
                base = ln(MAP_M)
                if (rider != null) {
                    goalX = rider.x
                    goalY = rider.y
                }
                toYaw = 0.0
                toPitch = 89.0
            }
            Mode.ROUTE -> {
                val b = box ?: doubleArrayOf(goalX, goalY, goalX, goalY)
                goalX = (b[0] + b[2]) / 2
                goalY = (b[1] + b[3]) / 2
                val m = Mercator.metres(goalY)
                toPitch = 56.0
                base = ln(fitting((b[2] - b[0]) * m / 2, (b[3] - b[1]) * m / 2, toPitch, aspect, clear, across).coerceIn(180.0, 3_000_000.0))
                if (turntable && idle > 2) spin += dt * 4
                toYaw = spin
            }
        }
        if (free) {
            goalX = freeX
            goalY = freeY
        }
        zoom = zoom.coerceIn(ln(MIN_M) - base, ln(MAX_M) - base)
        userPitch = userPitch.coerceIn(MIN_PITCH - toPitch, 89.0 - toPitch)
        toYaw += userYaw
        toPitch += userPitch

        if (!ready && (rider != null || (mode == Mode.ROUTE && box != null))) {
            ready = true
            yaw.set(toYaw)
            pitch.set(toPitch)
            far.set(base + zoom)
            x = goalX
            y = goalY
        } else {
            val quick = if (held || idle < 0.6f) 16.0 else 0.0
            yaw.to(yaw.value + RidePath.turn(yaw.value.toFloat(), toYaw.toFloat()), max(quick, if (mode != Mode.RIDE) 3.2 else if (pace > 3) 1.3 else 2.6), dt.toDouble())
            pitch.to(toPitch, max(quick, 3.4), dt.toDouble())
            far.to(base + zoom, max(quick, 3.4), dt.toDouble())
        }

        // What it looks at jumps when the mode or the rider changes: the rest of the way is flown.
        val metres = Mercator.metres(goalY)
        val step = hypot(goalX - x, goalY - y) * metres
        if (step > max(3.0, speed * dt * 3.0 + 1.0) && !free) {
            restX += x - goalX
            restY += y - goalY
        }
        val rest = hypot(restX, restY) * metres
        // Very far away there's nothing to fly over: just be there.
        val fade = if (rest > 400_000) 0.0 else exp(-dt / 0.38)
        restX *= fade
        restY *= fade
        x = goalX
        y = goalY
    }

    /** How far away a box of ground (half its size in metres) fits into the free part of the picture. */
    private fun fitting(halfAcross: Double, halfTall: Double, pitch: Double, aspect: Float, clear: Float, across: Float): Double {
        val high = tan(Math.toRadians(fov(aspect, 0f) / 2.0))
        val side = high * aspect * across * if (turntable) 0.86 else 0.78 // (beside it there's room for the flag)
        val up = high * clear.coerceIn(0.15f, 1f) * 0.80
        val p = Math.toRadians(pitch)
        // Seen from any side, a slowly turning route must fit: then it's a circle.
        val r = hypot(halfAcross, halfTall)
        val a = if (turntable) r else halfTall
        // The near edge looks biggest: that's the one that has to fit.
        return max((if (turntable) r else halfAcross) / side + if (turntable) 0.0 else a * cos(p), a * sin(p) / up + a * cos(p))
    }

    /** The angle of the picture's height. A narrow picture sees the same to the sides. */
    private fun fov(aspect: Float, wide: Float): Float {
        val narrow = 36f + 5f * wide
        val fov = Math.toDegrees(2 * atan(tan(Math.toRadians(narrow / 2.0)) / min(1f, aspect))).toFloat().coerceAtMost(76f)
        return if (aspect > 1) fov + 8 else fov
    }

    /** The further away, the steeper it looks down. */
    private fun steepness(d: Double): Double {
        val t = ((ln(d) - ln(14.0)) / (ln(1800.0) - ln(14.0))).coerceIn(0.0, 1.0)
        return 13.5 + 48 * t * t * (3 - 2 * t)
    }

    /**
     * The camera as it stands. [shift] and [aside]: how much the subject is moved up (half heights)
     * and to the right (half widths) in the picture, to make room for what covers the rest.
     */
    fun camera(width: Int, height: Int, shift: Float, aside: Float = 0f): Camera {
        val d = exp(far.value).toFloat()
        val p = pitch.value.toFloat().coerceIn(MIN_PITCH.toFloat(), 89f)
        val h = heading
        val fov = fov(width.toFloat() / height, wide)
        viewTan = tan(Math.toRadians(fov / 2.0))
        val east = RidePath.east(h)
        val north = RidePath.north(h)
        val level = cos(Math.toRadians(p.toDouble())).toFloat()
        val rise = sin(Math.toRadians(p.toDouble())).toFloat()
        // Close behind the bike it looks at the rider's back and a little ahead.
        val close = (1 - (d - 12) / 30).coerceIn(0f, 1f)
        val at = V(east * 1.6f * close, north * 1.6f * close, 1.15f * close)
        val eye = V(at.x - east * level * d, at.y - north * level * d, max(at.z + rise * d, 0.4f))
        return Camera(x + restX, y + restY, eye, at, d, p, h, fov, width, height, shift, aside)
    }

    /** The compass direction it looks in. */
    val heading: Float get() = ((yaw.value % 360 + 360) % 360).toFloat()

    /** Metres to what it looks at. */
    val distance: Float get() = exp(far.value).toFloat()
    val isMoving: Boolean get() = held || idle < 1.5f || abs(far.velocity) > 0.01 || abs(yaw.velocity) > 0.2 || turntable

    companion object {
        private const val RIDE_M = 8.6
        private const val MAP_M = 750.0
        private const val MIN_M = 3.4
        private const val MAX_M = 6_000_000.0
        private const val MIN_PITCH = 2.5
        /** From here on a drag moves the map instead of turning around the bike. */
        private const val OVERVIEW_M = 220.0
    }
}
