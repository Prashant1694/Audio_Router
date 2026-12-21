package com.audiorouter.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Live lists of the microphones and outputs currently connected to the phone. */
class AudioEndpointCatalog(context: Context) {

    private val audioManager: AudioManager = context.getSystemService(AudioManager::class.java)

    private val _inputs = MutableStateFlow<List<AudioEndpoint>>(emptyList())
    val inputs: StateFlow<List<AudioEndpoint>> = _inputs.asStateFlow()

    private val _outputs = MutableStateFlow<List<AudioEndpoint>>(emptyList())
    val outputs: StateFlow<List<AudioEndpoint>> = _outputs.asStateFlow()

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refresh()
    }
    private var listening = false

    fun start() {
        if (listening) return
        listening = true
        audioManager.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
        refresh()
    }

    fun stop() {
        if (!listening) return
        listening = false
        audioManager.unregisterAudioDeviceCallback(callback)
    }

    fun refresh() {
        _inputs.value = list(audioManager, inputs = true)
        _outputs.value = list(audioManager, inputs = false)
    }

    companion object {
        fun list(audioManager: AudioManager, inputs: Boolean): List<AudioEndpoint> {
            val flag = if (inputs) AudioManager.GET_DEVICES_INPUTS else AudioManager.GET_DEVICES_OUTPUTS
            val wanted = if (inputs) INPUT_TYPES else OUTPUT_TYPES
            return audioManager.getDevices(flag)
                .filter { it.type in wanted }
                .map { AudioEndpoint.from(it) }
                .distinctBy { it.key }
                .sortedBy { AudioEndpoint.rank(it.type) }
        }

        /** The live device for a saved [AudioEndpoint.key], or null if it is no longer connected. */
        fun resolve(audioManager: AudioManager, key: String): AudioDeviceInfo? {
            val flag = if (key.startsWith("in|")) AudioManager.GET_DEVICES_INPUTS else AudioManager.GET_DEVICES_OUTPUTS
            return audioManager.getDevices(flag).firstOrNull { AudioEndpoint.from(it).key == key }
        }
    }
}
