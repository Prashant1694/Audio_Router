package com.audiorouter.push

import com.audiorouter.Graph
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * Receives the ring and cancel messages our Cloudflare server sends through Firebase Cloud
 * Messaging. They are high-priority data messages, which wake the phone and let the app start
 * ringing even when it isn't running.
 */
class PushService : FirebaseMessagingService() {

    // Deprecated with registration tokens (see Account.pushToken); still called while they work.
    @Deprecated("Firebase registration tokens are being replaced by installation ids")
    override fun onNewToken(token: String) {
        if (Graph.callingReady) Graph.account.saveToken(token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (!Graph.callingReady) return
        val data = message.data
        val callId = data["callId"] ?: return
        val callerId = data["callerId"].orEmpty()
        val callerName = data["callerName"].orEmpty()
        when (data["type"]) {
            "ring" -> Graph.calls.onIncomingCall(callId, callerId, callerName, data["sentAt"]?.toLongOrNull())
            "cancel" -> Graph.calls.onCallCancelled(callId, callerId, callerName)
        }
    }
}
