package com.audiorouter.audio

import android.content.Context
import android.media.AudioDeviceInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The kinds of device a call can use, independent of which exact gadget is plugged in. */
enum class DeviceKind(val micLabel: String, val soundLabel: String) {
    BLUETOOTH("Bluetooth headset / helmet mic", "Bluetooth headset / helmet"),
    WIRED("Earphone mic (wired or USB-C)", "Earphones (wired or USB-C)"),
    PHONE("Phone microphone", "Phone earpiece"),
    SPEAKER("Phone microphone", "Loudspeaker"),
}

val AudioEndpoint.kind: DeviceKind
    get() = when {
        isBluetooth -> DeviceKind.BLUETOOTH
        isWired -> DeviceKind.WIRED
        type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> DeviceKind.SPEAKER
        else -> DeviceKind.PHONE
    }

/** Outputs that make sense for a call. Bluetooth media (A2DP) can't run while the headset's mic is in use. */
fun List<AudioEndpoint>.callOutputs(): List<AudioEndpoint> = filter {
    it.type != AudioDeviceInfo.TYPE_BLUETOOTH_A2DP && it.type != AudioDeviceInfo.TYPE_BLE_SPEAKER
}

/**
 * Which mic and which output calls should use. Saved as a kind ("Bluetooth headset", "earphones")
 * plus the exact device last picked, so the choice survives unplugging and re-pairing.
 * Defaults to the reason this app exists: helmet mic + earphones.
 */
class RoutePreferences(context: Context) {
    private val prefs = context.getSharedPreferences("route", Context.MODE_PRIVATE)

    private val _micKind = MutableStateFlow(load("micKind", DeviceKind.BLUETOOTH))
    val micKind: StateFlow<DeviceKind> = _micKind.asStateFlow()

    private val _soundKind = MutableStateFlow(load("soundKind", DeviceKind.WIRED))
    val soundKind: StateFlow<DeviceKind> = _soundKind.asStateFlow()

    private var micKey: String? = prefs.getString("micKey", null)
    private var soundKey: String? = prefs.getString("soundKey", null)

    fun setMicKind(kind: DeviceKind) {
        _micKind.value = kind
        micKey = null
        save()
    }

    fun setSoundKind(kind: DeviceKind) {
        _soundKind.value = kind
        soundKey = null
        save()
    }

    fun chooseMic(endpoint: AudioEndpoint) {
        _micKind.value = endpoint.kind
        micKey = endpoint.key
        save()
    }

    fun chooseSound(endpoint: AudioEndpoint) {
        _soundKind.value = endpoint.kind
        soundKey = endpoint.key
        save()
    }

    /** The mic to use from what's connected right now. */
    fun pickMic(available: List<AudioEndpoint>): AudioEndpoint? {
        available.firstOrNull { it.key == micKey }?.let { return it }
        val order = listOf(_micKind.value, DeviceKind.BLUETOOTH, DeviceKind.WIRED, DeviceKind.PHONE)
        return order.firstNotNullOfOrNull { kind -> available.firstOrNull { it.kind == kind } } ?: available.firstOrNull()
    }

    /** The output to use from what's connected right now. */
    fun pickSound(available: List<AudioEndpoint>): AudioEndpoint? {
        available.firstOrNull { it.key == soundKey }?.let { return it }
        val order = listOf(_soundKind.value, DeviceKind.WIRED, DeviceKind.BLUETOOTH, DeviceKind.PHONE, DeviceKind.SPEAKER)
        return order.firstNotNullOfOrNull { kind -> available.firstOrNull { it.kind == kind } } ?: available.firstOrNull()
    }

    private fun load(key: String, default: DeviceKind): DeviceKind =
        prefs.getString(key, null)?.let { name -> DeviceKind.entries.firstOrNull { it.name == name } } ?: default

    private fun save() {
        prefs.edit()
            .putString("micKind", _micKind.value.name)
            .putString("soundKind", _soundKind.value.name)
            .putString("micKey", micKey)
            .putString("soundKey", soundKey)
            .apply()
    }
}
