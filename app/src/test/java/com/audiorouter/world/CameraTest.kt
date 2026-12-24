package com.audiorouter.world

import com.audiorouter.ride.track.TestRide
import com.audiorouter.ride.track.TrackPoint
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The camera keeps what matters in the part of the picture that isn't covered. */
class CameraTest {
    private val points = TestRide(2.0).leg(300, 20.0, turnDeg = 160.0).leg(600, 25.0, turnDeg = 60.0).recorded()
    private val path = RidePath(null).apply { append(points) }
    private val motion = RiderMotion(path)

    private fun CameraRig.run(seconds: Float, aspect: Float, clear: Float = 1f, box: DoubleArray? = path.box, subject: RiderMotion? = motion) {
        repeat((seconds * 30).toInt()) { update(1 / 30f, subject, box, aspect, clear) }
    }

    /** Where a place on the ground is in the picture: 0..1 from the left and from the top. */
    private fun Camera.see(x: Double, y: Double): Pair<Float, Float> = Mat4.project(view, V(east(x), north(y), 0f))!!.let { (it.x + 1) / 2 to (1 - it.y) / 2 }

    private fun check(rig: CameraRig, width: Int, height: Int, top: Float, bottom: Float) {
        val c = rig.camera(width, height, bottom - top)
        var least = 1f
        var most = 0f
        var highest = 1f
        var lowest = 0f
        for (i in 0 until path.size) {
            val (x, y) = c.see(path.x[i], path.y[i])
            assertTrue("$x across in $width x $height", x in 0.02f..0.98f)
            assertTrue("$y down in $width x $height, free is $top..${1 - bottom}", y in top - 0.005f..1 - bottom + 0.005f)
            least = minOf(least, x)
            most = maxOf(most, x)
            highest = minOf(highest, y)
            lowest = maxOf(lowest, y)
        }
        assertTrue("not lost in the middle either: $least..$most, $highest..$lowest", most - least > 0.30f || lowest - highest > (1 - top - bottom) * 0.35f)
    }

    @Test
    fun theWholeWayIsInThePicture() {
        // Full screen; half of it under the report; under the dashboard; on its side.
        for ((w, h, top, bottom) in listOf(listOf(1080, 2400, 0.05f, 0f), listOf(1080, 2400, 0.10f, 0.59f), listOf(1080, 2400, 0.10f, 0.33f), listOf(2400, 1080, 0f, 0f), listOf(1080, 1920, 0.1f, 0.5f))) {
            val rig = CameraRig()
            rig.show(CameraRig.Mode.ROUTE)
            rig.run(4f, (w as Int).toFloat() / (h as Int), 1 - (top as Float) - (bottom as Float))
            check(rig, w, h, top, bottom)
        }
    }

    @Test
    fun forAPictureNorthIsUpAtOnce() {
        val rig = CameraRig()
        rig.show(CameraRig.Mode.ROUTE)
        rig.turntable = true
        rig.run(20f, 0.45f, 0.35f)
        assertTrue("turned: ${rig.heading}", rig.heading in 30f..330f)
        rig.turntable = false
        rig.show(CameraRig.Mode.ROUTE)
        rig.jump()
        rig.run(0.1f, 0.45f, 0.35f)
        assertEquals(0f, rig.heading, 0.1f)
        check(rig, 1080, 2400, 0.10f, 0.55f)
    }

    @Test
    fun itStaysInThePictureFromAllSides() {
        val rig = CameraRig()
        rig.show(CameraRig.Mode.ROUTE)
        rig.turntable = true
        rig.run(4f, 0.45f, 0.35f)
        repeat(12) {
            rig.run(8f, 0.45f, 0.35f)
            check(rig, 1080, 2400, 0.10f, 0.55f)
        }
    }

    @Test
    fun theBikeIsInTheFreePart() {
        val rig = CameraRig()
        motion.update(points[400].t, 0.033f, live = false)
        rig.run(3f, 0.45f, 0.6f)
        val c = rig.camera(1080, 2400, 0.32f - 0.08f)
        val (x, y) = c.see(motion.x, motion.y)
        assertEquals(0.5f, x, 0.03f)
        assertTrue("wheels at $y", y in 0.36f..0.67f)
        assertTrue("behind the bike, looking where it goes", abs(RidePath.turn(rig.heading, motion.heading)) < 3)
        assertTrue("close: ${rig.distance} m", rig.distance in 7f..13f)
    }

    @Test
    fun besideTheDashboardOnItsSide() {
        // The phone on its side: the left half is covered.
        for (mode in listOf(CameraRig.Mode.RIDE, CameraRig.Mode.MAP)) {
            val rig = CameraRig()
            motion.update(points[400].t, 0.033f, live = false)
            rig.show(mode)
            repeat(90) { rig.update(1 / 30f, motion, path.box, 2.2f, 1f, across = 0.5f) }
            val (x, _) = rig.camera(2376, 1080, 0f, aside = 0.5f).see(motion.x, motion.y)
            assertEquals("$mode: the middle of the right half", 0.75f, x, 0.03f)
        }
        val rig = CameraRig()
        rig.show(CameraRig.Mode.ROUTE)
        repeat(120) { rig.update(1 / 30f, motion, path.box, 2.2f, 1f, across = 0.5f) }
        val c = rig.camera(2376, 1080, 0f, aside = 0.5f)
        for (i in 0 until path.size) {
            val (x, y) = c.see(path.x[i], path.y[i])
            assertTrue("$x across, $y down", x in 0.51f..0.99f && y in 0.01f..0.99f)
        }
    }

    @Test
    fun aroundAndBackAgain() {
        val rig = CameraRig()
        motion.update(points[400].t, 0.033f, live = false)
        rig.run(3f, 0.45f)
        val behind = rig.heading
        // Looks at the bike from the side; while it's standing the view stays there.
        rig.touch(true)
        repeat(20) { rig.drag(0.03f, 0f); rig.run(0.034f, 0.45f) }
        rig.touch(false)
        rig.run(1f, 0.45f)
        assertTrue("turned by ${RidePath.turn(behind, rig.heading)}", abs(RidePath.turn(behind, rig.heading)) > 60)
        assertFalse("still with the rider", rig.free)
        rig.recenter()
        rig.run(3f, 0.45f)
        assertEquals(0f, RidePath.turn(behind, rig.heading), 2f)
    }

    @Test
    fun aFingerPushesTheMapAsFarAsItMoves() {
        for (aspect in listOf(0.45f, 2.2f)) {
            val (w, h) = if (aspect < 1) 1080 to 2400 else 2376 to 1080
            val rig = CameraRig()
            motion.update(points[400].t, 0.033f, live = false)
            rig.show(CameraRig.Mode.MAP)
            rig.run(3f, aspect)
            val before = rig.camera(w, h, 0f).see(motion.x, motion.y)
            rig.touch(true)
            rig.drag(0.10f, 0.20f)
            rig.run(1f, aspect)
            val after = rig.camera(w, h, 0f).see(motion.x, motion.y)
            assertTrue(rig.free)
            assertEquals("across (aspect $aspect)", 0.10f / aspect, after.first - before.first, 0.02f)
            assertEquals("down (aspect $aspect)", 0.20f, after.second - before.second, 0.03f)
            rig.touch(false)
            rig.recenter()
            rig.run(3f, aspect)
            assertFalse(rig.free)
            assertEquals(before.first, rig.camera(w, h, 0f).see(motion.x, motion.y).first, 0.01f)
        }
    }

    @Test
    fun zoomingHasItsLimits() {
        val rig = CameraRig()
        motion.update(points[400].t, 0.033f, live = false)
        rig.run(1f, 0.45f)
        repeat(40) { rig.pinch(2f); rig.run(0.1f, 0.45f) }
        assertTrue("${rig.distance} m", rig.distance in 3f..4f)
        repeat(80) { rig.pinch(0.5f); rig.run(0.1f, 0.45f) }
        rig.run(3f, 0.45f)
        assertTrue("${rig.distance} m", rig.distance in 5e6f..6.5e6f)
        val c = rig.camera(1080, 2400, 0f)
        assertTrue("no broken numbers", c.view.all { it.isFinite() } && c.back.all { it.isFinite() })
    }

    @Test
    fun fastReplaysKeepMoreDistance() {
        val rig = CameraRig()
        motion.update(points[400].t, 0.033f, live = false)
        rig.run(3f, 0.45f)
        val usual = rig.distance
        rig.pace = 20f
        rig.run(4f, 0.45f)
        assertTrue("${rig.distance} instead of $usual", rig.distance > usual * 5)
    }

    @Test
    fun aRideOfOnePlaceDoesntBreakIt() {
        val here = TrackPoint(0, 26.9239, 75.8267, 0f, 0f, Float.NaN, 5f)
        val one = RidePath(null).apply { append(listOf(here)) }
        val bike = RiderMotion(one).apply { update(0, 0.033f, live = true) }
        for (mode in CameraRig.Mode.entries) {
            val rig = CameraRig()
            rig.show(mode)
            rig.run(2f, 0.45f, 0.4f, one.box, bike)
            val c = rig.camera(1080, 2400, 0.2f)
            assertTrue("$mode", c.view.all { it.isFinite() })
            assertTrue("$mode: ${rig.distance}", rig.distance in 5f..2000f)
        }
    }

    @Test
    fun namesOfMatricesUndoEachOther() {
        val m = Mat4.mul(Mat4.perspective(50f, 0.5f, 1f, 1000f), Mat4.look(V(3f, -8f, 4f), V(0f, 0f, 1f), V(0f, 0f, 1f)))
        val i = Mat4.mul(m, Mat4.invert(m))
        for (k in 0 until 16) assertEquals(if (k % 5 == 0) 1f else 0f, i[k], 1e-3f)
        val p = Mat4.project(m, V(0f, 0f, 1f))!!
        assertTrue("what it looks at is in the middle", hypot(p.x, p.y) < 1e-3)
    }
}
