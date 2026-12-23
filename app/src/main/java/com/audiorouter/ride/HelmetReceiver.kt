package com.audiorouter.ride

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.IntentCompat
import com.audiorouter.Graph

/**
 * Hears Bluetooth headsets (the helmet) connect and disconnect, also with the app closed: Android
 * delivers this broadcast to the app's manifest (it needs the "Nearby devices" permission on
 * Android 12+), and lets the app start ride mode from it.
 */
class HelmetReceiver : BroadcastReceiver() {
    @SuppressLint("MissingPermission") // the broadcast only arrives with BLUETOOTH_CONNECT granted
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED) return
        val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        val address = runCatching { device?.address }.getOrNull()
        when (intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)) {
            BluetoothProfile.STATE_CONNECTED -> {
                val name = runCatching { device?.name }.getOrNull()
                Graph.ride.onHelmetConnected(address, name)
            }
            BluetoothProfile.STATE_DISCONNECTED -> Graph.ride.onHelmetDisconnected(address)
        }
    }
}
