package com.audiorouter

import android.app.Application
import com.audiorouter.audio.RoutePreferences
import com.audiorouter.audio.fx.SoundSettings
import com.audiorouter.call.CallManager
import com.audiorouter.chat.Chats
import com.audiorouter.data.Account
import com.audiorouter.data.ServerApi
import com.audiorouter.media.HelmetButton
import com.audiorouter.media.Speaker
import com.audiorouter.media.VoicePlayer
import com.audiorouter.ride.RideManager
import com.audiorouter.rooms.RoomManager
import com.google.firebase.FirebaseApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** App-wide singletons, created on first use. */
object Graph {
    lateinit var app: Application
        private set

    /** For work that should outlive a screen (lives as long as the app's process). */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun init(application: Application) {
        app = application
    }

    /** False until app/google-services.json (Firebase, for ringing) has been added and the app rebuilt. */
    val pushReady: Boolean get() = FirebaseApp.getApps(app).isNotEmpty()

    /** False until the Cloudflare server's address is set in gradle.properties and the app rebuilt. */
    val serverReady: Boolean get() = BuildConfig.SERVER_URL.startsWith("https://")

    /** Calls need both. */
    val callingReady: Boolean get() = pushReady && serverReady

    val sound by lazy { SoundSettings(app) }
    val appearance by lazy { com.audiorouter.ui.theme.AppearanceSettings(app) }
    val routePrefs by lazy { RoutePreferences(app) }
    val account by lazy { Account(app) }
    val server by lazy { ServerApi(token = { account.authToken() }, renew = { account.renew(it) }) }
    val calls by lazy { CallManager(app) }
    val chats by lazy { Chats(app) }
    /** Plays voice notes and spoken messages (main thread). */
    val player by lazy { VoicePlayer(app) }
    /** Says things in your earphones (text-to-speech), one at a time. */
    val speaker by lazy { Speaker(app) }
    val ride by lazy { RideManager(app) }
    val helmet by lazy { HelmetButton(app) }
    val rooms by lazy { RoomManager(app) }
}
