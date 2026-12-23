package com.audiorouter.chat

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import com.audiorouter.Graph
import com.audiorouter.R
import com.audiorouter.ui.AppShortcuts
import com.audiorouter.ui.MainActivity
import kotlinx.coroutines.launch

/** Notifications for messages, help alerts (SOS) and new contacts. */
object ChatNotifications {
    const val CHANNEL_MESSAGES = "messages"
    const val CHANNEL_SOS = "sos_alerts"
    const val CHANNEL_CONTACTS = "contacts"

    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    fun createChannels(context: Context) {
        val messages = NotificationChannel(CHANNEL_MESSAGES, "Messages", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Messages from your contacts"
        }
        val sos = NotificationChannel(CHANNEL_SOS, "Help alerts", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "When a contact may have crashed or asks for help. Loud on purpose."
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build(),
            )
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 800, 300, 800, 300, 800)
            setBypassDnd(true)
        }
        val contacts = NotificationChannel(CHANNEL_CONTACTS, "New contacts", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "When someone adds you with your friend code"
        }
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannels(listOf(messages, sos, contacts))
    }

    /** Shows (or updates) [contact]'s conversation with the messages you haven't seen. */
    @SuppressLint("MissingPermission") // checked via areNotificationsEnabled()
    fun showConversation(context: Context, contact: Contact, unseen: List<ChatMessage>) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        if (unseen.isEmpty()) {
            cancelConversation(context, contact.uid)
            return
        }
        val sender = Person.Builder().setName(contact.name).setKey(contact.uid).build()
        val me = Person.Builder().setName("You").build()
        val style = NotificationCompat.MessagingStyle(me)
        unseen.forEach { style.addMessage(ChatText.preview(it), it.sortAt, sender) }

        val id = notificationId(contact.uid)
        val open = PendingIntent.getActivity(context, id, MainActivity.chatIntent(context, contact.uid), FLAGS)
        val replyInput = RemoteInput.Builder(ChatActionReceiver.KEY_REPLY).setLabel("Reply").build()
        val reply = PendingIntent.getBroadcast(
            context,
            id,
            ChatActionReceiver.intent(context, ChatActionReceiver.ACTION_REPLY, contact.uid),
            PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0),
        )
        val markRead = PendingIntent.getBroadcast(
            context,
            id + 1,
            ChatActionReceiver.intent(context, ChatActionReceiver.ACTION_MARK_READ, contact.uid),
            FLAGS,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_stat_message)
            .setStyle(style)
            .setContentTitle(contact.name)
            .setContentText(ChatText.preview(unseen.last()))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setContentIntent(open)
            .setNumber(unseen.size)
            .addPerson(sender)
            .apply { AppShortcuts.conversation(context, contact)?.let { setShortcutInfo(it) } }
            .addAction(
                NotificationCompat.Action.Builder(R.drawable.ic_send, "Reply", reply)
                    .addRemoteInput(replyInput)
                    .setAllowGeneratedReplies(true)
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
                    .setShowsUserInterface(false)
                    .build(),
            )
            .addAction(
                NotificationCompat.Action.Builder(R.drawable.ic_check, "Mark as read", markRead)
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
                    .setShowsUserInterface(false)
                    .build(),
            )
            .build()
        manager.notify(id, notification)
    }

    /** A contact needs help: loud, with their location and a call button. */
    @SuppressLint("MissingPermission")
    fun showSos(context: Context, contact: Contact, message: ChatMessage) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        val id = ("sos:" + message.id).hashCode()
        val open = PendingIntent.getActivity(context, id, MainActivity.chatIntent(context, contact.uid), FLAGS)
        val call = PendingIntent.getActivity(context, id + 1, MainActivity.callBackIntent(context, contact.uid, contact.name), FLAGS)
        val crash = message.data.optString("reason") == "crash"
        val title = if (crash) "${contact.name} may have crashed" else "${contact.name} needs help"
        val builder = NotificationCompat.Builder(context, CHANNEL_SOS)
            .setSmallIcon(R.drawable.ic_stat_sos)
            .setContentTitle(title)
            .setContentText(message.text ?: "Open the chat to see where they are.")
            .setStyle(NotificationCompat.BigTextStyle().bigText(message.text ?: "Open the chat to see where they are."))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(R.drawable.ic_call, "Call", call)
        val lat = message.lat
        val lng = message.lng
        if (lat != null && lng != null) {
            val map = Intent(Intent.ACTION_VIEW, mapUri(lat, lng, contact.name)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            builder.addAction(R.drawable.ic_place, "Map", PendingIntent.getActivity(context, id + 2, map, FLAGS))
        }
        manager.notify(id, builder.build())
    }

    @SuppressLint("MissingPermission")
    fun showContactAdded(context: Context, uid: String, name: String) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        val id = ("contact:$uid").hashCode()
        val open = PendingIntent.getActivity(context, id, MainActivity.chatIntent(context, uid), FLAGS)
        val notification = NotificationCompat.Builder(context, CHANNEL_CONTACTS)
            .setSmallIcon(R.drawable.ic_stat_message)
            .setContentTitle("$name added you")
            .setContentText("You can now call and message each other.")
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        manager.notify(id, notification)
    }

    fun cancelConversation(context: Context, peer: String) {
        NotificationManagerCompat.from(context).cancel(notificationId(peer))
    }

    /** A map app's link to a point, labelled with [label]. */
    fun mapUri(lat: Double, lng: Double, label: String): Uri =
        Uri.parse("geo:$lat,$lng?q=$lat,$lng(${Uri.encode(label)})")

    private fun notificationId(peer: String) = ("chat:$peer").hashCode()
}

/** The Reply and Mark-as-read buttons on a message notification. */
class ChatActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val peer = intent.getStringExtra(EXTRA_PEER) ?: return
        val chats = Graph.chats
        when (intent.action) {
            ACTION_REPLY -> {
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_REPLY)?.toString()
                if (!text.isNullOrBlank()) chats.sendText(peer, text)
                chats.markRead(peer)
            }
            ACTION_MARK_READ -> chats.markRead(peer)
        }
        // Sending happens in the background; keep the process around for it briefly.
        val pending = goAsync()
        Graph.appScope.launch {
            try {
                kotlinx.coroutines.withTimeoutOrNull(8_000) { chats.syncNow() }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_REPLY = "com.audiorouter.chat.REPLY"
        const val ACTION_MARK_READ = "com.audiorouter.chat.MARK_READ"
        const val KEY_REPLY = "reply"
        private const val EXTRA_PEER = "peer"

        fun intent(context: Context, action: String, peer: String): Intent =
            Intent(context, ChatActionReceiver::class.java).setAction(action).putExtra(EXTRA_PEER, peer)
    }
}
