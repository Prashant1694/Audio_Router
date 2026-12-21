package com.audiorouter.call

import android.annotation.SuppressLint
import android.app.Notification
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.audiorouter.Graph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps a call alive with the screen off: a foreground service with the "phone call" type
 * (allowed to start from the ring push) and, once the call is answered, the "microphone" type
 * too (Android only lets apps use the mic in the background with it). Shows the call
 * notification and follows [CallManager.state] until the call ends.
 */
class CallService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observing = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Started with startForegroundService(): Android requires startForeground() right away.
        val state = Graph.calls.state.value
        val live = state != null && state.phase != CallPhase.ENDED
        if (!promote(if (live) state else null) || !live) {
            stop()
            return START_NOT_STICKY
        }
        holdLocks()
        if (!observing) {
            observing = true
            scope.launch {
                Graph.calls.state
                    .map { it?.let { s -> NotificationKey(s.callId, s.phase, s.direction, s.peerRinging, s.connectedAt) } }
                    .distinctUntilChanged()
                    .collect { key ->
                        val current = Graph.calls.state.value
                        if (key == null || current == null || current.phase == CallPhase.ENDED) stop() else promote(current)
                    }
            }
        }
        return START_NOT_STICKY
    }

    /** Shows the notification for [state] and sets the service type. False if Android refused. */
    private fun promote(state: CallState?): Boolean {
        val ringing = state != null && state.direction == CallDirection.INCOMING && state.phase == CallPhase.RINGING
        val notification: Notification = when {
            state == null -> CallNotifications.ending(this)
            ringing -> CallNotifications.incoming(this, state)
            else -> CallNotifications.ongoing(this, state)
        }
        val phone = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL else 0
        val mic = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        // While ringing only "phone call" (allowed from the background); the mic type once answered.
        val attempts = if (state != null && !ringing && mic != 0) listOf(phone or mic, phone) else listOf(phone)
        for (type in attempts) {
            try {
                ServiceCompat.startForeground(this, CallNotifications.CALL_NOTIFICATION_ID, notification, type)
                if (type != attempts.first()) {
                    Graph.calls.log("Running without the background-mic permission: the mic may stop while the screen is off")
                }
                return true
            } catch (e: Exception) {
                Log.w(TAG, "startForeground(type=$type) failed", e)
            }
        }
        Graph.calls.log("Android refused to keep the call running in the background")
        return false
    }

    @SuppressLint("WakelockTimeout")
    private fun holdLocks() {
        if (wakeLock == null) {
            // Keeps the phone's processor awake while ringing or on a call with the screen off.
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AudioRouter:call")
                .apply {
                    setReferenceCounted(false)
                    acquire(MAX_CALL_MS)
                }
        }
        if (wifiLock == null) {
            // Stops Wi-Fi power saving from adding delay to call audio.
            @Suppress("DEPRECATION")
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = runCatching {
                applicationContext.getSystemService(WifiManager::class.java)
                    .createWifiLock(mode, "AudioRouter:call")
                    .apply {
                        setReferenceCounted(false)
                        acquire()
                    }
            }.getOrNull()
        }
    }

    private fun releaseLocks() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        wifiLock?.let { if (it.isHeld) it.release() }
        wifiLock = null
    }

    private fun stop() {
        releaseLocks()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        releaseLocks()
        scope.cancel()
        super.onDestroy()
    }

    private data class NotificationKey(
        val callId: String,
        val phase: CallPhase,
        val direction: CallDirection,
        val peerRinging: Boolean,
        val connectedAt: Long?,
    )

    companion object {
        private const val TAG = "AudioRouter"
        private const val MAX_CALL_MS = 4 * 60 * 60 * 1000L

        /** Starts the service for the current call. False if Android didn't allow it. */
        fun start(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, CallService::class.java))
            true
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't start the call service", e)
            false
        }
    }
}

/** The Decline and Hang up buttons in the call notifications. */
class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val job = when (intent.action) {
            ACTION_DECLINE -> Graph.calls.decline()
            ACTION_HANG_UP -> Graph.calls.hangUp()
            else -> null
        } ?: return
        // Let the "declined"/"ended" message reach the other phone before Android may pause the app.
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main.immediate).launch {
            withTimeoutOrNull(8_000) { job.join() }
            pending.finish()
        }
    }

    companion object {
        const val ACTION_DECLINE = "com.audiorouter.action.DECLINE"
        const val ACTION_HANG_UP = "com.audiorouter.action.HANG_UP"

        fun intent(context: Context, action: String): Intent =
            Intent(context, CallActionReceiver::class.java).setAction(action)
    }
}
