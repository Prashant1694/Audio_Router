package com.audiorouter.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.audiorouter.Graph

/**
 * The mic and the output the app should use outside calls too (voice notes, messages read
 * aloud, spoken alerts): the same choice as calls, from the Audio tab (by default the helmet
 * mic and the earphones).
 */
object AudioPorts {
    fun preferredMic(context: Context): AudioDeviceInfo? {
        val audio = context.getSystemService(AudioManager::class.java)
        val inputs = AudioEndpointCatalog.list(audio, inputs = true)
        val wanted = Graph.routePrefs.pickMic(inputs) ?: return null
        return AudioEndpointCatalog.resolve(audio, wanted.key)
    }

    fun preferredOutput(context: Context): AudioDeviceInfo? {
        val audio = context.getSystemService(AudioManager::class.java)
        val outputs = AudioEndpointCatalog.list(audio, inputs = false).callOutputs()
        val wanted = Graph.routePrefs.pickSound(outputs) ?: return null
        return AudioEndpointCatalog.resolve(audio, wanted.key)
    }

    /** Media output for the same kind of device (A2DP is fine for playback outside calls). */
    fun mediaOutput(context: Context): AudioDeviceInfo? {
        val out = preferredOutput(context) ?: return null
        if (out.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO) return out
        // The helmet as an output for media: prefer its A2DP side, so no call link is needed.
        val audio = context.getSystemService(AudioManager::class.java)
        return audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP && AudioEndpoint.addressOf(it) == AudioEndpoint.addressOf(out)
        } ?: out
    }

    /** A Bluetooth headset is connected that can be used as a mic (e.g. the helmet). */
    fun helmetConnected(context: Context): Boolean {
        val audio = context.getSystemService(AudioManager::class.java)
        return audio.getDevices(AudioManager.GET_DEVICES_INPUTS).any { it.type in BLUETOOTH_INPUTS }
    }

    private val BLUETOOTH_INPUTS = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, 26 /* TYPE_BLE_HEADSET */)
}
