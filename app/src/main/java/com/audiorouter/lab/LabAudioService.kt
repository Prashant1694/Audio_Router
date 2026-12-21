package com.audiorouter.lab

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.audiorouter.R
import com.audiorouter.audio.AudioEndpoint
import com.audiorouter.audio.AudioEndpointCatalog
import com.audiorouter.audio.RouteMethod
import com.audiorouter.ui.MainActivity

/**
 * Foreground service that runs the routing test, so it keeps working with the screen
 * off (phone in pocket, helmet on). Android only lets a foreground service with the
 * "microphone" type use the mic in the background.
 */
class LabAudioService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var engine: SplitLoopback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart(intent)
            ACTION_STOP -> handleStop()
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun handleStart(intent: Intent) {
        val audioManager = getSystemService(AudioManager::class.java)
        val input = AudioEndpointCatalog.resolve(audioManager, intent.getStringExtra(EXTRA_INPUT).orEmpty())
        val output = AudioEndpointCatalog.resolve(audioManager, intent.getStringExtra(EXTRA_OUTPUT).orEmpty())
        val method = RouteMethod.entries.getOrNull(intent.getIntExtra(EXTRA_METHOD, 0)) ?: RouteMethod.CALL_MODE

        // startForeground() must be called promptly after startForegroundService(), even if we bail out.
        val text = if (input != null && output != null) {
            "${AudioEndpoint.from(input).label} → ${AudioEndpoint.from(output).label}"
        } else {
            "Starting…"
        }
        if (!goForeground(text)) return

        if (engine != null) {
            LabState.log("A test is already running")
            return
        }
        if (input == null || output == null) {
            fail("The selected ${if (input == null) "microphone" else "output"} is no longer connected.")
            return
        }

        LabState.update {
            LabStatus(
                phase = LabPhase.STARTING,
                method = method,
                requestedInput = AudioEndpoint.from(input),
                requestedOutput = AudioEndpoint.from(output),
            )
        }
        val newEngine = SplitLoopback(this, input, output, method) {
            mainHandler.post { onEngineFinished() }
        }
        engine = newEngine
        newEngine.start()
    }

    private fun handleStop() {
        val running = engine
        if (running == null) {
            LabState.update { it.copy(phase = LabPhase.IDLE) }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        LabState.update { it.copy(phase = LabPhase.STOPPING) }
        running.stop() // The engine releases everything, then onEngineFinished() stops the service.
    }

    private fun onEngineFinished() {
        engine = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun goForeground(text: String): Boolean = try {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(text), type)
        true
    } catch (e: Exception) {
        // e.g. microphone permission missing, or Android refusing a background start.
        LabState.log("Couldn't start the background audio service: ${e.message}")
        LabState.update { it.copy(phase = LabPhase.IDLE, error = "Couldn't start: ${e.message}") }
        stopSelf()
        false
    }

    private fun fail(message: String) {
        LabState.log(message)
        LabState.update { it.copy(phase = LabPhase.IDLE, error = message) }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun buildNotification(text: String): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            stopIntent(this),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_route)
            .setContentTitle("Routing test running")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openApp)
            .addAction(0, "Stop", stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    override fun onDestroy() {
        engine?.stop()
        engine = null
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "routing_test"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_START = "com.audiorouter.action.START_TEST"
        private const val ACTION_STOP = "com.audiorouter.action.STOP_TEST"
        private const val EXTRA_INPUT = "input"
        private const val EXTRA_OUTPUT = "output"
        private const val EXTRA_METHOD = "method"

        fun startIntent(context: Context, inputKey: String, outputKey: String, method: RouteMethod): Intent =
            Intent(context, LabAudioService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_INPUT, inputKey)
                .putExtra(EXTRA_OUTPUT, outputKey)
                .putExtra(EXTRA_METHOD, method.ordinal)

        fun stopIntent(context: Context): Intent =
            Intent(context, LabAudioService::class.java).setAction(ACTION_STOP)
    }
}
