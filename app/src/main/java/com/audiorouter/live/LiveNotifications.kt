package com.audiorouter.live

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.audiorouter.R
import com.audiorouter.chat.Contact
import com.audiorouter.ui.MainActivity

/** "Asha is riding: follow live." */
object LiveNotifications {
    private const val CHANNEL = "live_rides"
    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    private const val TIMEOUT_MS = 6 * 60 * 60_000L

    fun createChannels(context: Context) {
        val channel = NotificationChannel(CHANNEL, "Live rides", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "When a contact shares a ride with you, to follow it on the map"
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    @SuppressLint("MissingPermission") // checked via areNotificationsEnabled()
    fun showStarted(context: Context, contact: Contact, liveId: String) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        val id = idOf(liveId)
        val open = PendingIntent.getActivity(context, id, MainActivity.liveIntent(context, liveId), FLAGS)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_ride)
            .setContentTitle("${contact.name} is riding")
            .setContentText("Follow the ride live on the map.")
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setTimeoutAfter(TIMEOUT_MS)
            .setContentIntent(open)
            .addAction(R.drawable.ic_navigation, "Follow live", open)
            .build()
        manager.notify(id, notification)
    }

    fun cancel(context: Context, liveId: String) = NotificationManagerCompat.from(context).cancel(idOf(liveId))

    private fun idOf(liveId: String) = "live:$liveId".hashCode()
}
