package com.audiorouter.ride

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.audiorouter.audio.AudioPorts

/** Which Bluetooth device is the helmet, and whether it's connected. */
object Helmets {
    data class Device(val name: String, val address: String, val audio: Boolean, val connected: Boolean)

    /** Android 12+ needs the "Nearby devices" permission to list paired devices and see them connect. */
    fun canList(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /** Paired Bluetooth devices: connected ones first, then headsets and other audio devices. */
    @SuppressLint("MissingPermission") // checked in canList()
    fun paired(context: Context): List<Device> {
        if (!canList(context)) return emptyList()
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
        val connected = connectedAddresses(context)
        val bonded = runCatching { adapter.bondedDevices.orEmpty() }.getOrDefault(emptySet())
        return bonded.map { d ->
            val major = runCatching { d.bluetoothClass?.majorDeviceClass }.getOrNull()
            Device(
                name = runCatching { d.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: d.address,
                address = d.address,
                audio = major == BluetoothClass.Device.Major.AUDIO_VIDEO,
                connected = d.address.uppercase() in connected,
            )
        }.sortedWith(compareByDescending<Device> { it.connected }.thenByDescending { it.audio }.thenBy { it.name.lowercase() })
    }

    /** Addresses of the Bluetooth audio devices connected now. Empty before Android 9 (no addresses there). */
    fun connectedAddresses(context: Context): Set<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return emptySet()
        val audio = context.getSystemService(AudioManager::class.java) ?: return emptySet()
        return audio.getDevices(AudioManager.GET_DEVICES_INPUTS or AudioManager.GET_DEVICES_OUTPUTS)
            .filter { it.type in BLUETOOTH_TYPES }
            .mapNotNull { it.address?.takeIf { a -> a.isNotBlank() }?.uppercase() }
            .toSet()
    }

    /** The helmet (or, with none chosen, any Bluetooth headset) is connected now. */
    fun connected(context: Context, s: RideSettings): Boolean {
        val wanted = s.helmetAddress
        if (wanted == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return AudioPorts.helmetConnected(context)
        return wanted.uppercase() in connectedAddresses(context)
    }

    /** [address] is the helmet (any headset counts when none is chosen). */
    fun matches(s: RideSettings, address: String?): Boolean {
        val wanted = s.helmetAddress ?: return true
        return address != null && wanted.equals(address, ignoreCase = true)
    }

    private val BLUETOOTH_TYPES = setOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        26, // TYPE_BLE_HEADSET (Android 12)
    )
}
