package com.audiorouter.call

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import com.audiorouter.R
import com.audiorouter.ui.CallActivity
import com.audiorouter.ui.MainActivity

/** The call notifications: incoming (rings, full screen), ongoing (timer, hang up) and missed. */
object CallNotifications {
    const val CHANNEL_INCOMING = "incoming_calls"
    const val CHANNEL_ONGOING = "ongoing_calls"
    const val CHANNEL_MISSED = "missed_calls"
    const val CALL_NOTIFICATION_ID = 10

    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    fun createChannels(context: Context) {
        val incoming = NotificationChannel(CHANNEL_INCOMING, "Incoming calls", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Shows who is calling. The app plays the ringtone itself."
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val ongoing = NotificationChannel(CHANNEL_ONGOING, "Ongoing calls", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shown during a call, with a button to hang up"
            setShowBadge(false)
        }
        val missed = NotificationChannel(CHANNEL_MISSED, "Missed calls", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Calls you didn't answer"
        }
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannels(listOf(incoming, ongoing, missed))
    }

    fun incoming(context: Context, state: CallState): Notification {
        val caller = person(state.peerName)
        val fullScreen = PendingIntent.getActivity(context, 10, CallActivity.intent(context), FLAGS)
        val answer = PendingIntent.getActivity(context, 11, CallActivity.intent(context, answer = true), FLAGS)
        val decline = PendingIntent.getBroadcast(context, 12, CallActionReceiver.intent(context, CallActionReceiver.ACTION_DECLINE), FLAGS)
        return NotificationCompat.Builder(context, CHANNEL_INCOMING)
            .setSmallIcon(R.drawable.ic_stat_call)
            .setContentTitle(state.peerName)
            .setContentText("Incoming call")
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setContentIntent(fullScreen)
            .setFullScreenIntent(fullScreen, true)
            .setStyle(NotificationCompat.CallStyle.forIncomingCall(caller, decline, answer))
            .addPerson(caller)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    fun ongoing(context: Context, state: CallState): Notification {
        val other = person(state.peerName)
        val open = PendingIntent.getActivity(context, 13, CallActivity.intent(context), FLAGS)
        val hangUp = PendingIntent.getBroadcast(context, 14, CallActionReceiver.intent(context, CallActionReceiver.ACTION_HANG_UP), FLAGS)
        val text = when (state.phase) {
            CallPhase.RINGING -> if (state.peerRinging) "Ringing…" else "Calling…"
            CallPhase.CONNECTING -> "Connecting…"
            CallPhase.RECONNECTING -> "Reconnecting…"
            CallPhase.ACTIVE -> "Ongoing call"
            CallPhase.ENDED -> "Call ended"
        }
        val builder = NotificationCompat.Builder(context, CHANNEL_ONGOING)
            .setSmallIcon(R.drawable.ic_stat_call)
            .setContentTitle(state.peerName)
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open)
            .setStyle(NotificationCompat.CallStyle.forOngoingCall(other, hangUp))
            .addPerson(other)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        state.connectedAt?.let { connectedAt ->
            builder.setUsesChronometer(true)
                .setShowWhen(true)
                .setWhen(System.currentTimeMillis() - (SystemClock.elapsedRealtime() - connectedAt))
        }
        return builder.build()
    }

    /** Placeholder for the rare case the service starts after the call already ended. */
    fun ending(context: Context): Notification =
        NotificationCompat.Builder(context, CHANNEL_ONGOING)
            .setSmallIcon(R.drawable.ic_stat_call)
            .setContentTitle("Call ended")
            .setSilent(true)
            .build()

    @SuppressLint("MissingPermission") // checked via areNotificationsEnabled()
    fun showMissed(context: Context, callerName: String, callerId: String, callId: String) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        val open = PendingIntent.getActivity(context, 20, MainActivity.intent(context), FLAGS)
        val callBack = PendingIntent.getActivity(
            context,
            callId.hashCode(),
            MainActivity.callBackIntent(context, callerId, callerName),
            FLAGS,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_MISSED)
            .setSmallIcon(R.drawable.ic_stat_call)
            .setContentTitle("Missed call")
            .setContentText(callerName)
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(R.drawable.ic_call, "Call back", callBack)
            .build()
        manager.notify(callId.hashCode(), notification)
    }

    fun cancelMissed(context: Context, callId: String) {
        NotificationManagerCompat.from(context).cancel(callId.hashCode())
    }

    private fun person(name: String): Person = Person.Builder().setName(name).setImportant(true).build()
}
