package com.audiorouter.call

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Tells a call when the phone's internet connection switches (Wi-Fi ↔ mobile data, or back
 * after a dropout), so it can reconnect right away instead of waiting for timeouts. Main thread.
 */
class NetworkWatcher(context: Context, private val onChange: () -> Unit) {
    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var registered = false
    private var heardFirst = false
    private var current: Network? = null

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            main.post {
                if (!registered) return@post
                // The first call reports the network we already had; only later ones are switches.
                val switched = heardFirst && network != current
                heardFirst = true
                current = network
                if (switched) onChange()
            }
        }

        override fun onLost(network: Network) {
            main.post { if (network == current) current = null }
        }
    }

    fun start() {
        if (registered) return
        heardFirst = false
        current = null
        registered = runCatching { connectivity.registerDefaultNetworkCallback(callback, main) }
            .onFailure { Log.w(TAG, "Can't follow network changes", it) }
            .isSuccess
    }

    fun stop() {
        if (!registered) return
        registered = false
        runCatching { connectivity.unregisterNetworkCallback(callback) }
    }

    private companion object {
        const val TAG = "AudioRouter"
    }
}
