package com.audiorouter.world

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.Process
import android.util.Log
import android.view.Choreographer
import android.view.MotionEvent
import android.view.TextureView
import android.view.ViewConfiguration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.min

/**
 * The 3D map on the screen. It draws on a thread of its own, about 30 pictures a second while
 * riding and 60 while fingers move it, and only while it's [active].
 */
@SuppressLint("ViewConstructor")
internal class WorldView(
    context: Context,
    tiles: TileBytes,
    private val onInfo: (WorldInfo) -> Unit = {},
    /** This phone can't draw it. */
    private val onFail: () -> Unit = {},
) : TextureView(context), TextureView.SurfaceTextureListener {
    private val signs = AndroidSigns(context)
    val world = World(tiles, signs, startQuality(context)) { info -> post { onInfo(info) } }
    private var drawer: Drawer? = null
    /** Fingers move the map. */
    var interactive = true
    var onTap: () -> Unit = {}
    private var failed = false

    /** False while the screen isn't seen: nothing is drawn then. */
    var active = true
        set(value) {
            field = value
            drawer?.wake(value)
        }

    init {
        isOpaque = true
        surfaceTextureListener = this
    }

    /** The view is gone for good. */
    fun close() {
        drawer?.finish()
        drawer = null
        world.close()
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        if (failed) return
        drawer?.finish()
        drawer = Drawer(texture, width, height).also { it.start() }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        drawer?.resize(width, height)
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        drawer?.finish()
        drawer = null
        return true
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    // ---------------------------------------------------------------- the drawing thread

    private inner class Drawer(private val texture: SurfaceTexture, private var viewW: Int, private var viewH: Int) :
        HandlerThread("map-draw", Process.THREAD_PRIORITY_DISPLAY), Choreographer.FrameCallback {
        private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var gl: EGLContext = EGL14.EGL_NO_CONTEXT
        private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var config: EGLConfig? = null
        private val handler: Handler by lazy { Handler(looper) }
        private var width = 1
        private var height = 1
        private var running = false
        private var ticking = false
        private var last = 0L
        private var quality = -1
        private var slowness = 0.0
        private var frames = 0
        private var cool = 0L
        private var warm = false
        private var stumbled = 0L
        private val power = context.getSystemService(PowerManager::class.java)

        override fun onLooperPrepared() {
            try {
                begin()
                world.start()
                running = true
                tick(active)
            } catch (e: RuntimeException) {
                giveUp(e)
            }
        }

        /** No 3D map (any more): the graphics chip and memory are free for the rest of the app. */
        private fun giveUp(why: Throwable) {
            Log.w("WorldView", "No 3D map on this phone", why)
            running = false
            ticking = false
            Choreographer.getInstance().removeFrameCallback(this)
            end()
            post {
                failed = true
                onFail()
            }
        }

        fun wake(on: Boolean) {
            handler.post { tick(on) }
        }

        private fun tick(on: Boolean) {
            if (on == ticking || !running) return
            ticking = on
            last = 0L
            if (on) Choreographer.getInstance().postFrameCallback(this) else Choreographer.getInstance().removeFrameCallback(this)
        }

        fun resize(w: Int, h: Int) {
            handler.post {
                viewW = w
                viewH = h
                quality = -1
            }
        }

        /** Ends the thread and waits until the graphics chip has let go of the picture. */
        fun finish() {
            val done = CountDownLatch(1)
            handler.post {
                running = false
                ticking = false
                Choreographer.getInstance().removeFrameCallback(this)
                end()
                done.countDown()
                quitSafely()
            }
            done.await(1500, TimeUnit.MILLISECONDS)
        }

        override fun doFrame(nanos: Long) {
            if (!ticking || !running) return
            Choreographer.getInstance().postFrameCallback(this)
            // Whatever goes wrong here, the ride goes on: the map begins anew, or makes way for a simple drawing.
            try {
                picture(nanos)
            } catch (e: RuntimeException) {
                stumble(e, nanos)
            } catch (e: OutOfMemoryError) {
                giveUp(e)
            }
        }

        private fun stumble(e: RuntimeException, nanos: Long) {
            if (stumbled != 0L && nanos - stumbled < 20_000_000_000L) return giveUp(e)
            Log.w("WorldView", "The 3D map begins anew", e)
            stumbled = nanos
            restart()
        }

        private fun picture(nanos: Long) {
            val rate = if (warm) 24 else if (world.camera.isMoving) 60 else 30
            if (last != 0L && nanos - last < 1_000_000_000L / rate - 5_000_000L) return
            val dt = if (last == 0L) 0f else min((nanos - last) / 1e9f, 2f)
            last = nanos
            val began = System.nanoTime()
            fit()
            world.frame(System.currentTimeMillis(), dt, size(EGL14.EGL_WIDTH), size(EGL14.EGL_HEIGHT))
            if (!EGL14.eglSwapBuffers(display, surface)) {
                // The graphics chip was taken away (rare): from the start.
                if (EGL14.eglGetError() == EGL14.EGL_CONTEXT_LOST) restart()
                return
            }
            if (!world.posing) measure((System.nanoTime() - began) / 1e6, nanos)
        }

        /** Draws less when it takes too long or the phone gets hot. */
        private fun measure(ms: Double, now: Long) {
            frames++
            slowness = slowness * 0.94 + ms * 0.06
            if (frames > 90 && slowness > 27) {
                frames = 0
                slowness = 0.0
                world.slower()
            }
            if (now > cool) {
                cool = now + 8_000_000_000L
                val heat = if (Build.VERSION.SDK_INT >= 29) power?.currentThermalStatus ?: 0 else 0
                warm = heat >= 2 || power?.isPowerSaveMode == true
                if (heat >= 3 && world.qualityStep < 2) world.slower()
            }
        }

        private fun size(what: Int): Int {
            val v = IntArray(1)
            EGL14.eglQuerySurface(display, surface, what, v, 0)
            return v[0].coerceAtLeast(1)
        }

        /**
         * The picture's size in pixels: that of the view, or smaller where that's too much work.
         * Android sets it back to the view's without a word when the app comes to the front again.
         */
        private fun fit() {
            if (quality == world.qualityStep && size(EGL14.EGL_WIDTH) == width && size(EGL14.EGL_HEIGHT) == height) return
            quality = world.qualityStep
            val short = min(viewW, viewH).coerceAtLeast(1)
            val k = min(1f, Quality.STEPS[quality].shortSide.toFloat() / short)
            val w = (viewW * k).toInt().coerceAtLeast(16)
            val h = (viewH * k).toInt().coerceAtLeast(16)
            texture.setDefaultBufferSize(w, h)
            surface(texture)
            if (w != width || h != height) {
                signs.scale = resources.displayMetrics.density * k
                world.repaintSigns()
            }
            width = w
            height = h
        }

        private fun begin() {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize" }
            config = config(samples = 4, depth = 24) ?: config(samples = 2, depth = 24) ?: config(samples = 0, depth = 24) ?: config(samples = 0, depth = 16)
            gl = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            check(gl != EGL14.EGL_NO_CONTEXT) { "no OpenGL ES 3" }
            texture.setDefaultBufferSize(16, 16)
            surface(texture)
            fit()
        }

        private fun config(samples: Int, depth: Int): EGLConfig? {
            val wanted = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, 0x40, // OpenGL ES 3
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, depth,
                EGL14.EGL_SAMPLE_BUFFERS, if (samples > 0) 1 else 0, EGL14.EGL_SAMPLES, samples,
                EGL14.EGL_NONE,
            )
            val found = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            return if (EGL14.eglChooseConfig(display, wanted, 0, found, 0, 1, count, 0) && count[0] > 0) found[0] else null
        }

        private fun surface(texture: SurfaceTexture) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
            surface = EGL14.eglCreateWindowSurface(display, config, texture, intArrayOf(EGL14.EGL_NONE), 0)
            check(surface != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(display, surface, surface, gl)) { "no surface: ${EGL14.eglGetError()}" }
        }

        private fun end() {
            if (display == EGL14.EGL_NO_DISPLAY) return
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
            if (gl != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, gl)
            EGL14.eglReleaseThread()
            surface = EGL14.EGL_NO_SURFACE
            gl = EGL14.EGL_NO_CONTEXT
            display = EGL14.EGL_NO_DISPLAY
        }

        private fun restart() {
            try {
                end()
                quality = -1
                width = 1
                begin()
                world.start()
            } catch (e: RuntimeException) {
                giveUp(e)
            }
        }
    }

    // ---------------------------------------------------------------- fingers

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var spread = 1f
    private var angle = 0f
    private var startSpread = 1f
    private var startAngle = 0f
    private var startY = 0f
    private var moved = false
    private var zooming = false
    private var twisting = false
    private var tilting = false
    private var lastTap = 0L
    private var speedX = 0f
    private var speedY = 0f
    private var lastMove = 0L

    @SuppressLint("ClickableViewAccessibility") // The map's actions are all on buttons, too.
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!interactive) return super.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = e.x
                downY = e.y
                moved = false
                speedX = 0f
                speedY = 0f
                anchor(e, -1)
                world.post { camera.touch(true) }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                moved = true
                anchor(e, -1)
            }
            MotionEvent.ACTION_POINTER_UP -> anchor(e, e.actionIndex)
            MotionEvent.ACTION_MOVE -> if (e.pointerCount == 1) drag(e) else two(e)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val vx = if (e.eventTime - lastMove < 60) speedX else 0f
                val vy = if (e.eventTime - lastMove < 60) speedY else 0f
                world.post {
                    camera.touch(false)
                    if (abs(vx) + abs(vy) > 0.15f) camera.fling(vx, vy)
                }
                if (e.actionMasked == MotionEvent.ACTION_UP && !moved) tap(e.eventTime)
            }
        }
        return true
    }

    private fun tap(at: Long) {
        if (at - lastTap < ViewConfiguration.getDoubleTapTimeout()) {
            lastTap = 0
            world.post { camera.doubleTap() }
        } else {
            lastTap = at
            onTap()
        }
    }

    private fun drag(e: MotionEvent) {
        if (!moved && hypot(e.x - downX, e.y - downY) < slop) return
        if (!moved) {
            moved = true
            lastX = e.x
            lastY = e.y
            lastMove = e.eventTime
            return
        }
        val dx = (e.x - lastX) / height
        val dy = (e.y - lastY) / height
        val dt = (e.eventTime - lastMove).coerceAtLeast(1) / 1000f
        speedX += (dx / dt - speedX) * 0.4f
        speedY += (dy / dt - speedY) * 0.4f
        lastX = e.x
        lastY = e.y
        lastMove = e.eventTime
        world.post { camera.drag(dx, dy) }
    }

    /** Remembers where the fingers are; [without]: one that's just been lifted. */
    private fun anchor(e: MotionEvent, without: Int) {
        val left = (0 until e.pointerCount).filter { it != without }
        lastX = e.getX(left[0])
        lastY = e.getY(left[0])
        lastMove = e.eventTime
        zooming = false
        twisting = false
        tilting = false
        if (left.size >= 2) {
            val dx = e.getX(left[1]) - e.getX(left[0])
            val dy = e.getY(left[1]) - e.getY(left[0])
            spread = hypot(dx, dy).coerceAtLeast(1f)
            angle = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
            startSpread = spread
            startAngle = angle
            startY = (e.getY(left[0]) + e.getY(left[1])) / 2
            lastY = startY
        }
    }

    /** Two fingers: apart to zoom, around each other to turn, both up or down to tilt. */
    private fun two(e: MotionEvent) {
        val dx = e.getX(1) - e.getX(0)
        val dy = e.getY(1) - e.getY(0)
        val nowSpread = hypot(dx, dy).coerceAtLeast(1f)
        val nowAngle = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
        val y = (e.getY(0) + e.getY(1)) / 2
        val turn = RidePath.turn(angle, nowAngle)
        if (!tilting) {
            if (abs(ln(nowSpread / startSpread)) > 0.10f) zooming = true
            if (abs(RidePath.turn(startAngle, nowAngle)) > 9) twisting = true
            if (!zooming && !twisting && abs(y - startY) > slop * 2.2f) tilting = true
        }
        val factor = nowSpread / spread
        val up = (y - lastY) / height
        spread = nowSpread
        angle = nowAngle
        lastY = y
        world.post {
            if (zooming) camera.pinch(factor)
            if (twisting) camera.twist(turn)
            if (tilting) camera.tilt(up)
        }
    }

    companion object {
        /** Where to begin: older phones with less. */
        private fun startQuality(context: Context): Int {
            val manager = context.getSystemService(ActivityManager::class.java) ?: return 1
            val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo).totalMem / (1 shl 30).toDouble()
            return when {
                manager.isLowRamDevice || memory < 3.2 -> 2
                memory < 7 || Build.VERSION.SDK_INT < 31 -> 1
                else -> 0
            }
        }
    }
}
