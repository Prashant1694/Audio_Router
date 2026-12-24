package com.audiorouter.ride

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import android.widget.Toast
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.audiorouter.Graph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * Keeps ride mode running with the screen off: a foreground service ("connected device", plus
 * "location" and "microphone" when Android allows them) with the ride notification, the crash
 * detector's sensors and a wake lock for them. The ride itself is [RideManager].
 *
 * Android only lets a service use the mic and location in the background when it was started
 * (or last promoted) from something the user did: the app's button, a notification button,
 * or the app being open. Started by the helmet connecting, it runs without them until the app
 * is opened once ([refresh]).
 */
class RideService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var sensors: RideSensors? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var observing = false
    private var startedBy = StartedBy.APP

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val restart = intent == null
        val refresh = intent?.action == ACTION_REFRESH
        val by = when {
            restart -> StartedBy.RESTART
            refresh -> startedBy
            else -> intent.getStringExtra(EXTRA_BY)?.let { n -> StartedBy.entries.firstOrNull { it.name == n } } ?: StartedBy.APP
        }
        val wanted = when {
            restart -> Graph.ride.canResume()
            refresh -> Graph.ride.state.value.active
            else -> true
        }
        // Started with startForegroundService(): Android requires startForeground() right away, even to stop.
        val caps = promote(eligible = refresh || by.eligible)
        if (caps == null || !wanted) {
            if (caps == null) {
                Graph.ride.log("Android refused to run ride mode in the background")
                Toast.makeText(this, "Android didn't let ride mode start. Open the app and try again.", Toast.LENGTH_LONG).show()
            }
            stop()
            return START_NOT_STICKY
        }
        if (!refresh) startedBy = by
        Graph.ride.onServiceRunning(startedBy, caps.mic, caps.location)
        configureSensors()
        if (!observing) {
            observing = true
            observe()
        }
        return START_STICKY
    }

    private data class Caps(val mic: Boolean, val location: Boolean)

    /** Shows the ride notification with the most the service may use. Null if Android refused. */
    private fun promote(eligible: Boolean): Caps? {
        val notification = RideNotifications.ongoing(this, Graph.ride.state.value, Graph.ride.prefs.current)
        val sdk = Build.VERSION.SDK_INT
        val micGranted = granted(Manifest.permission.RECORD_AUDIO)
        val locationGranted = Locator.hasPermission(this)
        val connected = if (sdk >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        val location = if (sdk >= Build.VERSION_CODES.Q && locationGranted) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        val mic = if (sdk >= Build.VERSION_CODES.R && micGranted) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        // Android 14+ refuses mic and location types it won't allow; older versions take them and quietly don't allow them.
        val attempts = listOf(connected or location or mic, connected or location, connected or mic, connected).distinct()
        for (type in attempts) {
            try {
                ServiceCompat.startForeground(this, RideNotifications.RIDE_ID, notification, type)
                val backgroundLocation = sdk >= Build.VERSION_CODES.Q && granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                return Caps(
                    mic = micGranted && (sdk < Build.VERSION_CODES.R || (mic != 0 && (type and mic) != 0 && eligible)),
                    location = locationGranted &&
                        (sdk < Build.VERSION_CODES.Q || (location != 0 && (type and location) != 0 && (eligible || backgroundLocation))),
                )
            } catch (e: Exception) {
                Log.w(TAG, "startForeground(type=$type) failed", e)
            }
        }
        return null
    }

    /** Starts (or changes) the sensors to match the settings and what Android allows. */
    private fun configureSensors() {
        val s = Graph.ride.prefs.current
        val ride = Graph.ride.state.value
        val record = ride.locationReady && (s.recordRides || Graph.ride.lineWanted.value)
        val gps = ride.locationReady && (record || s.crashDetection || (s.arrivalAlerts && s.places.isNotEmpty()))
        val config = RideSensors.Config(
            crash = s.crashDetection,
            level = s.crashLevel,
            gpsIntervalMs = if (!gps) 0L else if (s.crashDetection || record) RIDE_GPS_MS else ARRIVAL_GPS_MS,
            pressure = record,
        )
        var current = sensors
        if (current == null || current.config != config) {
            current?.stop()
            val manager = Graph.ride
            current = RideSensors(
                this,
                config,
                onCrash = manager::onCrashDetected,
                onImpact = manager::onImpact,
                onCleared = manager::onCleared,
                onFix = manager::onFix,
                onPressure = manager.recorder::onPressure,
            ).also { it.start() }
            sensors = current
            manager.sensors = current
        }
        if (current.crashActive || (record && current.gpsActive)) holdWakeLock() else releaseWakeLock()
        Graph.ride.onSensors(current.crashActive, current.gpsActive)
        Graph.ride.onRecording(record && current.gpsActive)
    }

    private fun observe() {
        scope.launch {
            combine(Graph.ride.settings, Graph.ride.lineWanted) { s, line ->
                listOf(s.crashDetection, s.crashLevel, s.arrivalAlerts && s.places.isNotEmpty(), s.recordRides, line)
            }
                .distinctUntilChanged()
                .drop(1)
                .collect { if (Graph.ride.state.value.active) configureSensors() }
        }
        scope.launch {
            combine(Graph.ride.state, Graph.ride.settings, Graph.live.sharing) { r, s, live ->
                listOf(r.active, r.crashWatch, r.gpsOn, r.micReady, r.locationReady, r.helmetConnected, s.crashDetection, live?.followers)
            }.distinctUntilChanged().collect {
                val ride = Graph.ride.state.value
                if (ride.active) {
                    runCatching {
                        getSystemService(NotificationManager::class.java)
                            .notify(RideNotifications.RIDE_ID, RideNotifications.ongoing(this@RideService, ride, Graph.ride.prefs.current))
                    }
                }
            }
        }
    }

    @SuppressLint("WakelockTimeout")
    private fun holdWakeLock() {
        if (wakeLock != null) return
        // The accelerometer only reports while the processor is awake, and no part of the ride should be missing.
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AudioRouter:ride")
            .apply {
                setReferenceCounted(false)
                acquire(MAX_RIDE_MS)
            }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun stop() {
        sensors?.stop()
        sensors = null
        releaseWakeLock()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        sensors?.stop()
        sensors = null
        releaseWakeLock()
        scope.cancel()
        Graph.ride.onServiceGone()
        super.onDestroy()
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val TAG = "AudioRouter"
        const val ACTION_START = "com.audiorouter.ride.START"
        const val ACTION_REFRESH = "com.audiorouter.ride.REFRESH"
        private const val EXTRA_BY = "by"
        private const val MAX_RIDE_MS = 12 * 60 * 60_000L
        private const val RIDE_GPS_MS = 1_000L
        private const val ARRIVAL_GPS_MS = 10_000L

        fun startIntent(context: Context, by: StartedBy): Intent =
            Intent(context, RideService::class.java).setAction(ACTION_START).putExtra(EXTRA_BY, by.name)

        /** Starts ride mode's service. False if Android didn't allow it. */
        fun start(context: Context, by: StartedBy): Boolean = try {
            ContextCompat.startForegroundService(context, startIntent(context, by))
            true
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't start ride mode", e)
            false
        }

        /** With the app open: promotes the running ride again, so Android allows the mic and location. */
        fun refresh(context: Context): Boolean = try {
            context.startService(Intent(context, RideService::class.java).setAction(ACTION_REFRESH))
            true
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't refresh ride mode", e)
            false
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, RideService::class.java)) }
        }
    }
}
