package com.audiorouter

import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Bundle
import android.util.Log
import com.audiorouter.call.CallNotifications
import com.audiorouter.chat.ChatNotifications
import com.audiorouter.lab.LabAudioService
import com.audiorouter.live.LiveNotifications
import com.audiorouter.ride.RideNotifications
import com.audiorouter.ride.RideService
import com.audiorouter.rooms.RoomNotifications
import com.audiorouter.rooms.RoomPhase
import com.audiorouter.ui.AppShortcuts
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

class AudioRouterApp : Application() {
    private var startedActivities = 0

    override fun onCreate() {
        super.onCreate()
        Graph.init(this)
        createChannels()

        if (Graph.callingReady && Graph.account.isSignedIn) {
            // Tell the server where to ring this phone (the push address can change), then catch up on messages.
            Graph.appScope.launch {
                runCatching { Graph.account.refreshDevice() }
                    .onFailure { Log.w(TAG, "Couldn't refresh the push registration", it) }
                Graph.chats.start()
            }
        }
        registerActivityLifecycleCallbacks(ForegroundWatcher())
        Graph.appScope.launch {
            delay(REPAIR_AFTER_MS) // the app's own start comes first
            Graph.ride.recorder.repair(except = Graph.ride.prefs.activeSince?.takeIf { Graph.ride.canResume() })
            Graph.live.tidy()
        }
        AppShortcuts.watch(this, Graph.appScope)
        // Calls use the riding sound while ride mode or a group ride is on.
        Graph.appScope.launch {
            combine(Graph.ride.state, Graph.rooms.state) { ride, room ->
                ride.active || (room != null && room.isRide && room.phase != RoomPhase.ENDED)
            }.distinctUntilChanged().collect { Graph.sound.setRiding(it) }
        }
    }

    /** Each time the app comes to the front: collect messages and send what's waiting. */
    private inner class ForegroundWatcher : ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            startedActivities++
            if (startedActivities != 1) return
            if (Graph.callingReady && Graph.account.isSignedIn) {
                Graph.chats.start()
                Graph.appScope.launch {
                    runCatching { Graph.account.refreshDevice(REFRESH_GAP_MS) }
                        .onFailure { Log.w(TAG, "Couldn't refresh the push registration", it) }
                }
            }
            // A ride started without the app open: now Android can allow it the mic and location.
            val ride = Graph.ride.state.value
            if (ride.active && (!ride.micReady || !ride.locationReady)) RideService.refresh(this@AudioRouterApp)
            Graph.ride.pickUp()
        }

        override fun onActivityStopped(activity: Activity) {
            startedActivities = (startedActivities - 1).coerceAtLeast(0)
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    /** True while one of the app's screens is showing. */
    val inForeground: Boolean get() = startedActivities > 0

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
        ChatNotifications.createChannels(this)
        RideNotifications.createChannels(this)
        RoomNotifications.createChannels(this)
        LiveNotifications.createChannels(this)
    }

    private companion object {
        const val TAG = "AudioRouter"
        /** How long the push registration counts as fresh. */
        const val REFRESH_GAP_MS = 6 * 60 * 60_000L
        const val REPAIR_AFTER_MS = 6_000L
    }
}
