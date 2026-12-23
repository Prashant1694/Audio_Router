package com.audiorouter.rooms

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import android.widget.Toast
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.audiorouter.Graph
import com.audiorouter.ride.Locator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps a group call or ride going with the screen off: a foreground service with the
 * microphone type (and location while sharing on a ride). Started from the app, or from an
 * invitation's Join button: both let Android allow the mic in the background.
 */
class RoomService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observing = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Started with startForegroundService(): Android requires startForeground() right away.
        if (!promote(Graph.rooms.state.value)) {
            stop()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_JOIN) {
            val invite = inviteFrom(intent)
            // Whatever happens next, the invitation stops ringing (it stays in the app).
            invite?.let { RoomNotifications.cancelInvite(this, it.roomId) }
            // accept() is null when it worked (or you're already in that room).
            val problem = if (invite == null) "That invitation is incomplete." else Graph.rooms.accept(invite)
            if (problem != null) {
                Toast.makeText(this, problem, Toast.LENGTH_LONG).show()
                if (!Graph.rooms.active) {
                    stop()
                    return START_NOT_STICKY
                }
            }
        } else if (!Graph.rooms.active) {
            stop()
            return START_NOT_STICKY
        }
        holdLocks()
        if (!observing) {
            observing = true
            scope.launch {
                Graph.rooms.state
                    .map { s -> s?.let { Key(it.roomId, it.phase, it.peers.count { p -> p.joined }, it.muted, it.online, it.name, it.joinedAt) } }
                    .distinctUntilChanged()
                    .collect { key ->
                        if (key == null || key.phase == RoomPhase.ENDED) stop() else promote(Graph.rooms.state.value)
                    }
            }
        }
        return START_NOT_STICKY
    }

    /** Shows the notification and sets the service types. False if Android refused all of them. */
    private fun promote(state: RoomState?): Boolean {
        val notification = RoomNotifications.ongoing(this, state)
        val phone = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL else 0
        val mic = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        val location = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && state?.sharing == true && Locator.hasPermission(this)) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else {
            0
        }
        val attempts = listOf(phone or mic or location, phone or mic, phone).distinct()
        for (type in attempts) {
            try {
                ServiceCompat.startForeground(this, RoomNotifications.ROOM_ID, notification, type)
                if (mic != 0 && (type and mic) == 0) {
                    Graph.rooms.log("Running without the background mic: it may stop while the screen is off")
                }
                return true
            } catch (e: Exception) {
                Log.w(TAG, "startForeground(type=$type) failed", e)
            }
        }
        Graph.rooms.log("Android refused to keep the group running in the background")
        return false
    }

    @SuppressLint("WakelockTimeout")
    private fun holdLocks() {
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AudioRouter:group")
                .apply {
                    setReferenceCounted(false)
                    acquire(MAX_ROOM_MS)
                }
        }
        if (wifiLock == null) {
            @Suppress("DEPRECATION")
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = runCatching {
                applicationContext.getSystemService(WifiManager::class.java)
                    .createWifiLock(mode, "AudioRouter:group")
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

    private data class Key(
        val roomId: String,
        val phase: RoomPhase,
        val here: Int,
        val muted: Boolean,
        val online: Boolean,
        val name: String?,
        val joinedAt: Long?,
    )

    companion object {
        private const val TAG = "AudioRouter"
        private const val ACTION_JOIN = "com.audiorouter.rooms.JOIN"
        private const val ACTION_KEEP = "com.audiorouter.rooms.KEEP"
        private const val EXTRA_ROOM = "room"
        private const val EXTRA_KIND = "kind"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_FROM = "from"
        private const val EXTRA_FROM_NAME = "fromName"
        private const val MAX_ROOM_MS = 12 * 60 * 60 * 1000L

        /** Starts (or updates) the service for the room you're in. False if Android refused. */
        fun start(context: Context): Boolean = runCatching {
            ContextCompat.startForegroundService(context, Intent(context, RoomService::class.java).setAction(ACTION_KEEP))
        }.isSuccess

        /** Promotes the service again (e.g. location sharing turned on, with the app in front). */
        fun refresh(context: Context) {
            if (Graph.rooms.active) start(context)
        }

        /** An invitation's Join button. */
        fun joinIntent(context: Context, invite: RoomInvite): Intent =
            Intent(context, RoomService::class.java)
                .setAction(ACTION_JOIN)
                .setData(Uri.parse("room:${invite.roomId}")) // one PendingIntent per room
                .putExtra(EXTRA_ROOM, invite.roomId)
                .putExtra(EXTRA_KIND, invite.kind)
                .putExtra(EXTRA_NAME, invite.name)
                .putExtra(EXTRA_FROM, invite.from)
                .putExtra(EXTRA_FROM_NAME, invite.fromName)

        private fun inviteFrom(intent: Intent): RoomInvite? {
            val roomId = intent.getStringExtra(EXTRA_ROOM) ?: return null
            return RoomInvite(
                roomId = roomId,
                kind = intent.getStringExtra(EXTRA_KIND) ?: return null,
                name = intent.getStringExtra(EXTRA_NAME),
                from = intent.getStringExtra(EXTRA_FROM).orEmpty(),
                fromName = intent.getStringExtra(EXTRA_FROM_NAME).orEmpty(),
                receivedAt = System.currentTimeMillis(),
            )
        }
    }
}
