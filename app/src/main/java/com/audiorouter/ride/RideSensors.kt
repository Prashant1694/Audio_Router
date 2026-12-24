package com.audiorouter.ride

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.altitude.AltitudeConverter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import kotlin.math.abs

/**
 * The ride's sensors, on their own thread: the accelerometer (50 Hz) into the [CrashDetector],
 * GPS (every second while the ride is recorded or with crash detection, else every 10 s, for
 * arriving at saved places), and the air pressure (the hills on the ride's report).
 * Calls back on the main thread. Needs a partial wake lock for the accelerometer with the
 * screen off (the service holds it).
 */
class RideSensors(
    private val context: Context,
    val config: Config,
    private val onCrash: (peakG: Float, reason: String) -> Unit,
    private val onImpact: (peakG: Float) -> Unit,
    private val onCleared: (reason: String) -> Unit,
    private val onFix: (Locator.Fix) -> Unit,
    /** Air pressure in hPa, about once a second, with its System.currentTimeMillis(). */
    private val onPressure: (hPa: Float, t: Long) -> Unit,
) {
    data class Config(val crash: Boolean, val level: CrashSensitivity, val gpsIntervalMs: Long, val pressure: Boolean)

    private val thread = HandlerThread("AudioRouter:ride").apply { start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private val sensorManager = context.getSystemService(SensorManager::class.java)
    private val locationManager = context.getSystemService(LocationManager::class.java)
    private val detector = CrashDetector(config.level) // only touched on [thread]

    /** Added to sensor timestamps so they're on the GPS clock (elapsed realtime); found from the first sample. */
    private var clockOffsetNs: Long? = null

    /** The accelerometer is running. */
    @Volatile var crashActive = false
        private set

    @Volatile var gpsActive = false
        private set

    private val accelListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val offset = clockOffsetNs ?: run {
                // Sensor timestamps are elapsed-realtime nanos on current phones; some old ones use another clock.
                val diff = SystemClock.elapsedRealtimeNanos() - event.timestamp
                (if (abs(diff) > 1_000_000_000L) diff else 0L).also { clockOffsetNs = it }
            }
            val v = event.values
            when (val e = detector.onAccel(event.timestamp + offset, v[0], v[1], v[2])) {
                is CrashEvent.CrashDetected -> main.post { onCrash(e.peakG, e.reason) }
                is CrashEvent.ImpactSuspected -> main.post { onImpact(e.peakG) }
                is CrashEvent.Cleared -> main.post { onCleared(e.reason) }
                null -> Unit
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val pressureListener = object : SensorEventListener {
        private var lastAt = 0L

        override fun onSensorChanged(event: SensorEvent) {
            val hPa = event.values[0]
            val now = System.currentTimeMillis()
            if (now - lastAt < 900) return // some phones send much more often than asked
            lastAt = now
            main.post { onPressure(hPa, now) }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    /** Works out heights above sea level where the GPS doesn't. */
    private val altitudes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) AltitudeConverter() else null

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            detector.onSpeed(location.elapsedRealtimeNanos, if (location.hasSpeed()) location.speed else null)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && location.hasAltitude() && !location.hasMslAltitude()) {
                runCatching { altitudes?.addMslAltitudeToLocation(context, location) }
            }
            val fix = Locator.toFix(location)
            main.post { onFix(fix) }
        }

        // Needed before Android 11 (abstract there).
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

        override fun onProviderEnabled(provider: String) = Unit

        override fun onProviderDisabled(provider: String) = Unit
    }

    @SuppressLint("MissingPermission") // Locator.hasPermission()
    fun start() {
        if (config.crash) {
            val accel = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            crashActive = accel != null &&
                sensorManager.registerListener(accelListener, accel, SAMPLE_PERIOD_US, 0, handler)
            if (!crashActive) Log.w(TAG, "No accelerometer: crash detection is off")
        }
        if (config.pressure) {
            sensorManager?.getDefaultSensor(Sensor.TYPE_PRESSURE)
                ?.let { sensorManager.registerListener(pressureListener, it, PRESSURE_PERIOD_US, 0, handler) }
        }
        if (config.gpsIntervalMs > 0 && Locator.hasPermission(context) && locationManager != null) {
            gpsActive = runCatching {
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, config.gpsIntervalMs, 0f, locationListener, thread.looper)
            }.onFailure { Log.w(TAG, "No GPS updates", it) }.isSuccess
        }
    }

    /** Forgets the impact being watched and the cooldown (after "I'm OK"). */
    fun reset() {
        handler.post { detector.reset() }
    }

    fun stop() {
        sensorManager?.unregisterListener(accelListener)
        sensorManager?.unregisterListener(pressureListener)
        runCatching { locationManager?.removeUpdates(locationListener) }
        crashActive = false
        gpsActive = false
        thread.quitSafely()
    }

    private companion object {
        const val TAG = "AudioRouter"
        const val SAMPLE_PERIOD_US = 20_000 // 50 Hz
        const val PRESSURE_PERIOD_US = 1_000_000
    }
}
