package com.audiorouter.push

import android.content.Intent
import android.util.Log
import com.audiorouter.Graph
import com.audiorouter.chat.OutboxJob
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Receives what our Cloudflare server sends through Firebase Cloud Messaging: calls ringing or
 * cancelled, messages and receipts (sealed end to end), new contacts and group invitations.
 * Calls and messages are high-priority data messages, which wake the phone and let the app
 * work even when it isn't running.
 */
class PushService : FirebaseMessagingService() {
    /** Pushes taken from Firebase's queue along with another one: their turn is right after it. */
    private val more = ConcurrentLinkedQueue<Intent>()

    /**
     * The next push in Firebase's queue. When Android doesn't let Firebase start this service (the
     * app is in the background), Firebase hands the push over in another way, but leaves it in its
     * queue too (seen in version 26.0.2). From then on every push would get the one before it, and
     * the newest would be stuck until yet another comes. So this takes all there are, and skips
     * those already handled.
     */
    override fun getStartCommandIntent(originalIntent: Intent?): Intent? {
        while (true) {
            val next = super.getStartCommandIntent(originalIntent) ?: break
            if (!wasHandled(next)) more.add(next)
        }
        return more.poll()
    }

    override fun handleIntent(intent: Intent) {
        var next: Intent? = intent
        while (next != null) {
            markHandled(next)
            super.handleIntent(next)
            next = more.poll()
        }
    }

    // Deprecated with registration tokens (see Account.pushToken); still called while they work.
    @Deprecated("Firebase registration tokens are being replaced by installation ids")
    override fun onNewToken(token: String) {
        if (Graph.callingReady) Graph.account.saveToken(token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (!Graph.callingReady) return
        val data = message.data
        when (data["type"]) {
            "ring", "cancel" -> {
                val callId = data["callId"] ?: return
                val callerId = data["callerId"].orEmpty()
                val callerName = data["callerName"].orEmpty()
                if (data["type"] == "ring") {
                    Graph.calls.onIncomingCall(callId, callerId, callerName, data["sentAt"]?.toLongOrNull())
                } else {
                    Graph.calls.onCallCancelled(callId, callerId, callerName)
                }
            }
            "msg", "rcpt", "contact" -> handleNow { Graph.chats.handlePush(data) }
            "room" -> Graph.rooms.onInvite(data)
        }
    }

    /** Firebase dropped messages it couldn't deliver in time: collect them from the server instead. */
    override fun onDeletedMessages() {
        if (!Graph.callingReady) return
        handleNow { Graph.chats.syncNow() }
    }

    /**
     * Runs [block] before returning: Android may freeze the app right after this service is done,
     * so the work (saving, acknowledging, receipts) must be finished by then. This runs on
     * Firebase's own background thread, so blocking it is fine.
     */
    private fun handleNow(block: suspend () -> Unit) {
        runBlocking {
            val finished = withTimeoutOrNull(HANDLE_LIMIT_MS) {
                runCatching { block() }.onFailure { Log.w(TAG, "Handling a push failed", it) }
            }
            if (finished == null) Log.w(TAG, "Handling a push took too long; the rest happens later")
            if (finished?.isSuccess != true) OutboxJob.schedule(applicationContext)
        }
    }

    private companion object {
        const val TAG = "AudioRouter"
        const val HANDLE_LIMIT_MS = 9_000L
        const val MAX_HANDLED = 200

        /** The latest pushes handled, by Firebase's id for them. */
        val handled = LinkedHashSet<String>()

        fun wasHandled(push: Intent): Boolean = synchronized(handled) { push.getStringExtra("google.message_id") in handled }

        fun markHandled(push: Intent) = synchronized(handled) {
            push.getStringExtra("google.message_id")?.let(handled::add)
            while (handled.size > MAX_HANDLED) handled.remove(handled.first())
        }
    }
}
