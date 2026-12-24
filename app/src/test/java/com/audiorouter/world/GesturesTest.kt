package com.audiorouter.world

import android.app.Application
import android.view.MotionEvent
import android.view.View
import com.audiorouter.ride.track.TestRide
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Fingers on the 3D map: one to look around or push it, two to zoom, turn and tilt. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class GesturesTest {
    private lateinit var view: WorldView
    private val points = TestRide().leg(120, 15.0).fixes
    private val path = RidePath(null).apply { append(points) }
    private val motion = RiderMotion(path).apply { update(points[60].t, 0.033f, live = false) }
    private var now = 1000L
    private var taps = 0

    @Before
    fun open() {
        view = WorldView(RuntimeEnvironment.getApplication(), TestTiles())
        view.measure(View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(H, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, W, H)
        view.onTap = { taps++ }
        settle()
    }

    /** What the drawing thread does before each picture, without a graphics chip. */
    private fun settle(seconds: Float = 1.5f) {
        pictures(1)
        pictures((seconds * 30).toInt())
    }

    private fun pictures(n: Int) = repeat(n) {
        view.world.catchUp()
        view.world.camera.update(1 / 30f, motion, path.box, W.toFloat() / H)
    }

    private fun send(action: Int, vararg at: Pair<Float, Float>) {
        now += 12
        val properties = Array(at.size) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(at.size) { i -> MotionEvent.PointerCoords().apply { x = at[i].first; y = at[i].second; pressure = 1f; size = 1f } }
        val e = MotionEvent.obtain(1000L, now, action, at.size, properties, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
        view.onTouchEvent(e)
        e.recycle()
        pictures(1)
    }

    /** Two fingers from one spread (pixels), angle (degrees) and height to another. */
    private fun two(spread: Pair<Float, Float>, angle: Pair<Float, Float>, y: Pair<Float, Float>) {
        fun at(k: Float): Array<Pair<Float, Float>> {
            val s = spread.first + (spread.second - spread.first) * k
            val a = Math.toRadians((angle.first + (angle.second - angle.first) * k).toDouble())
            val cy = y.first + (y.second - y.first) * k
            val dx = (cos(a) * s / 2).toFloat()
            val dy = (sin(a) * s / 2).toFloat()
            return arrayOf(W / 2 - dx to cy - dy, W / 2 + dx to cy + dy)
        }
        val start = at(0f)
        send(MotionEvent.ACTION_DOWN, start[0])
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), *start)
        for (i in 1..30) send(MotionEvent.ACTION_MOVE, *at(i / 30f))
        val end = at(1f)
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), *end)
        send(MotionEvent.ACTION_UP, end[0])
        pictures(20)
    }

    private val camera get() = view.world.camera

    @Test
    fun fingersApartZoomIn() {
        val before = camera.distance
        two(200f to 400f, 10f to 10f, 900f to 900f)
        assertTrue("$before m to ${camera.distance} m", camera.distance < before * 0.65f)
        two(400f to 200f, 10f to 10f, 900f to 900f)
        assertEquals("and together out again", before, camera.distance, before * 0.15f)
    }

    @Test
    fun fingersAroundEachOtherTurnIt() {
        val before = camera.heading
        two(300f to 300f, 0f to 60f, 900f to 900f)
        val turned = RidePath.turn(before, camera.heading)
        assertTrue("turned by $turned°", turned in -62f..-38f)
        assertTrue("without zooming", camera.distance in 7f..13f)
    }

    @Test
    fun twoFingersUpAndDownTiltIt() {
        val before = camera.camera(W, H, 0f).pitch
        two(300f to 300f, 0f to 0f, 600f to 1200f)
        val steeper = camera.camera(W, H, 0f).pitch
        assertTrue("$before° to $steeper°", steeper > before + 10)
    }

    @Test
    fun aTapIsNoDrag() {
        send(MotionEvent.ACTION_DOWN, 300f to 500f)
        send(MotionEvent.ACTION_MOVE, 302f to 501f)
        send(MotionEvent.ACTION_UP, 302f to 501f)
        assertEquals(1, taps)
        assertFalse(camera.free)
    }

    @Test
    fun oneFingerLooksAround() {
        val before = camera.heading
        send(MotionEvent.ACTION_DOWN, 300f to 900f)
        for (i in 1..20) send(MotionEvent.ACTION_MOVE, 300f + i * 20 to 900f)
        send(MotionEvent.ACTION_UP, 700f to 900f)
        pictures(20)
        assertEquals(0, taps)
        assertTrue("turned", kotlin.math.abs(RidePath.turn(before, camera.heading)) > 15)
        assertFalse("still behind the rider", camera.free)
    }

    @Test
    fun oneFingerPushesTheMapFromAbove() {
        camera.show(CameraRig.Mode.MAP)
        settle()
        send(MotionEvent.ACTION_DOWN, 300f to 900f)
        for (i in 1..20) send(MotionEvent.ACTION_MOVE, 300f to 900f + i * 20)
        send(MotionEvent.ACTION_UP, 300f to 1300f)
        assertTrue("away from the rider", camera.free)
        camera.recenter()
        settle()
        assertFalse(camera.free)
    }

    @Test
    fun aMapThatOnlyShowsLeavesFingersAlone() {
        view.interactive = false
        val before = camera.heading
        send(MotionEvent.ACTION_DOWN, 300f to 900f)
        for (i in 1..20) send(MotionEvent.ACTION_MOVE, 300f + i * 20 to 900f)
        assertEquals(before, camera.heading, 1f)
    }

    private companion object {
        const val W = 1080
        const val H = 2200
    }
}
