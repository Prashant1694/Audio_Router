package com.audiorouter.rooms

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.audiorouter.Graph
import com.audiorouter.R
import com.audiorouter.ui.MainActivity

/** Group calls' and rides' notifications: the ongoing one (Mute, Leave) and invitations (Join). */
object RoomNotifications {
    const val CHANNEL_ROOM = "group"
    const val CHANNEL_INVITE = "group_invite"
    const val CHANNEL_RING = "group_call"
    const val ROOM_ID = 40
    private const val INVITE_ID = 41
    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    private const val CALL_RING_MS = 60_000L
    private const val RIDE_INVITE_MS = 30 * 60_000L

    fun createChannels(context: Context) {
        val room = NotificationChannel(CHANNEL_ROOM, "Group call or ride", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shown while you're in a group call or ride, with Mute and Leave"
            setShowBadge(false)
        }
        val invite = NotificationChannel(CHANNEL_INVITE, "Group ride invitations", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "When someone asks you to ride together"
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val ringtone = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE) ?: Settings.System.DEFAULT_RINGTONE_URI
        val ring = NotificationChannel(CHANNEL_RING, "Group calls", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Rings when someone calls you into a group call"
            setSound(
                ringtone,
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 800, 600, 800, 600)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(room, invite, ring))
    }

    /** The notification of the foreground service while you're in a group call or ride. */
    fun ongoing(context: Context, state: RoomState?): Notification {
        val open = PendingIntent.getActivity(context, 40, MainActivity.roomIntent(context), FLAGS)
        val leave = PendingIntent.getBroadcast(context, 41, RoomActionReceiver.intent(context, RoomActionReceiver.ACTION_LEAVE), FLAGS)
        val muted = state?.muted == true
        val mute = PendingIntent.getBroadcast(
            context,
            42,
            RoomActionReceiver.intent(context, if (muted) RoomActionReceiver.ACTION_UNMUTE else RoomActionReceiver.ACTION_MUTE),
            FLAGS,
        )
        val what = if (state?.isRide == false) "Group call" else "Group ride"
        val here = state?.peers?.count { it.joined } ?: 0
        val text = when {
            state == null || state.phase == RoomPhase.JOINING -> "Joining…"
            !state.online -> "Reconnecting…"
            here == 0 -> "Waiting for the others to join"
            else -> buildString {
                append(if (here == 1) "With ${state.peers.first { it.joined }.name}" else "With $here others")
                if (muted) append(" · You're muted")
            }
        }
        val builder = NotificationCompat.Builder(context, CHANNEL_ROOM)
            .setSmallIcon(if (state?.isRide == false) R.drawable.ic_stat_call else R.drawable.ic_stat_ride)
            .setContentTitle(state?.name?.let { "$what: $it" } ?: what)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(open)
            .addAction(if (muted) R.drawable.ic_mic else R.drawable.ic_mic_off, if (muted) "Unmute" else "Mute", mute)
            .addAction(R.drawable.ic_call_end, "Leave", leave)
        state?.joinedAt?.let {
            builder.setUsesChronometer(true).setWhen(System.currentTimeMillis() - (SystemClock.elapsedRealtime() - it))
        }
        return builder.build()
    }

    /** "Rahul asks you to ride together": Join, Not now. A group call rings until it's answered or a minute has passed. */
    @SuppressLint("MissingPermission") // checked via areNotificationsEnabled()
    fun showInvite(context: Context, invite: RoomInvite) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        val code = invite.roomId.hashCode()
        val join = PendingIntent.getForegroundService(context, code, RoomService.joinIntent(context, invite), FLAGS)
        val dismiss = PendingIntent.getBroadcast(context, code + 1, RoomActionReceiver.dismissIntent(context, invite.roomId), FLAGS)
        val open = PendingIntent.getActivity(
            context,
            code + 2,
            if (invite.isRide) MainActivity.rideIntent(context) else MainActivity.intent(context),
            FLAGS,
        )
        val builder = NotificationCompat.Builder(context, if (invite.isRide) CHANNEL_INVITE else CHANNEL_RING)
            .setSmallIcon(if (invite.isRide) R.drawable.ic_stat_ride else R.drawable.ic_stat_call)
            .setContentTitle(
                if (invite.isRide) "${invite.fromName} asks you to ride together" else "Group call from ${invite.fromName}",
            )
            .setContentText(invite.name ?: if (invite.isRide) "Talk on the way and see where everyone is" else "Join to talk with everyone")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(if (invite.isRide) NotificationCompat.CATEGORY_SOCIAL else NotificationCompat.CATEGORY_CALL)
            .setAutoCancel(true)
            .setTimeoutAfter(if (invite.isRide) RIDE_INVITE_MS else CALL_RING_MS)
            .setContentIntent(open)
            .addAction(if (invite.isRide) R.drawable.ic_ride else R.drawable.ic_call, "Join", join)
            .addAction(R.drawable.ic_close, "Not now", dismiss)
        val notification = builder.build()
        // A group call keeps ringing (like a phone call) until it's answered or dismissed.
        if (!invite.isRide) notification.flags = notification.flags or Notification.FLAG_INSISTENT
        manager.notify(invite.roomId, INVITE_ID, notification)
    }

    fun cancelInvite(context: Context, roomId: String) = NotificationManagerCompat.from(context).cancel(roomId, INVITE_ID)
}

/** The notifications' buttons: Leave, Mute/Unmute, and "Not now" on an invitation. */
class RoomActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_LEAVE -> Graph.rooms.leave()
            ACTION_MUTE -> Graph.rooms.setMuted(true)
            ACTION_UNMUTE -> Graph.rooms.setMuted(false)
            ACTION_DISMISS -> intent.getStringExtra(EXTRA_ROOM)?.let { Graph.rooms.dismissInvite(it) }
        }
    }

    companion object {
        const val ACTION_LEAVE = "com.audiorouter.rooms.LEAVE"
        const val ACTION_MUTE = "com.audiorouter.rooms.MUTE"
        const val ACTION_UNMUTE = "com.audiorouter.rooms.UNMUTE"
        const val ACTION_DISMISS = "com.audiorouter.rooms.DISMISS"
        private const val EXTRA_ROOM = "room"

        fun intent(context: Context, action: String): Intent = Intent(context, RoomActionReceiver::class.java).setAction(action)

        fun dismissIntent(context: Context, roomId: String): Intent =
            intent(context, ACTION_DISMISS).putExtra(EXTRA_ROOM, roomId).setData(android.net.Uri.parse("room:$roomId"))
    }
}
