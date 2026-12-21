package com.audiorouter

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.util.Log
import com.audiorouter.call.CallNotifications
import com.audiorouter.lab.LabAudioService
import kotlinx.coroutines.launch

class AudioRouterApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Graph.init(this)
        createChannels()

        if (Graph.callingReady && Graph.account.isSignedIn) {
            // Tell the server where to ring this phone (the push address can change).
            Graph.appScope.launch {
                runCatching { Graph.account.refreshDevice() }
                    .onFailure { Log.w(TAG, "Couldn't refresh the push registration", it) }
            }
        }
    }

    private fun createChannels() {
        val lab = NotificationChannel(
            LabAudioService.CHANNEL_ID,
            "Routing tests",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Shown while a routing test is using the microphone"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(lab)
        CallNotifications.createChannels(this)
    }

    private companion object {
        const val TAG = "AudioRouter"
    }
}
