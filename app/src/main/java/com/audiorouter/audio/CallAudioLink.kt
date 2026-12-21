package com.audiorouter.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat

/**
 * Opens and closes the phone's call-audio path the way calling apps do: puts the phone in
 * call mode and starts the Bluetooth call link (SCO or LE Audio), which is what makes a
 * Bluetooth headset's microphone usable at all.
 *
 * Android couples this link to "one device for mic and sound". The split happens elsewhere:
 * each audio stream is pinned to its own device (AudioRecord/AudioTrack.setPreferredDevice).
 */
class CallAudioLink(context: Context, private val log: (String) -> Unit) {

    private val appContext = context.applicationContext
    private val audioManager: AudioManager = appContext.getSystemService(AudioManager::class.java)

    private var target: AudioDeviceInfo? = null
    private var commDevice: AudioDeviceInfo? = null // Android 12+: the device given to setCommunicationDevice
    private var commListener: Any? = null // Android 12+: AudioManager.OnCommunicationDeviceChangedListener
    private var legacySco = false // Android 8–11: we started SCO
    private var legacySpeaker = false
    private var scoReceiver: BroadcastReceiver? = null
    @Volatile private var legacyScoState = AudioManager.SCO_AUDIO_STATE_DISCONNECTED

    /** Called on the main thread whenever the phone's call-audio device changes (e.g. the Bluetooth link comes up). */
    var onLinkChanged: (() -> Unit)? = null

    fun enterMode(callMode: Boolean) {
        val mode = if (callMode) AudioManager.MODE_IN_COMMUNICATION else AudioManager.MODE_NORMAL
        audioManager.mode = mode
        log("Audio mode → ${modeName(mode)} (phone reports ${modeName(audioManager.mode)})")
    }

    /** Asks the phone to carry call audio through [device]. Returns false if it refused. */
    fun request(device: AudioDeviceInfo): Boolean {
        target = device
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            requestModern(device)
        } else {
            releaseLegacy() // switching e.g. from Bluetooth to loudspeaker: undo the old route first
            requestLegacy(device)
        }
    }

    /** Drops the requested route but stays in call mode, so the phone picks its default (e.g. the earpiece). */
    fun clearRequest() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (commDevice != null) audioManager.clearCommunicationDevice()
            commDevice = null
        } else {
            releaseLegacy()
        }
        target = null
    }

    /** True once the requested link is really carrying audio. */
    fun isActive(): Boolean {
        val wanted = target ?: return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Android reports a Bluetooth SCO device here only once the SCO link is really up.
            val expected = commDevice ?: return false
            val current = audioManager.communicationDevice ?: return false
            return current.id == expected.id ||
                (current.type == expected.type && sameAddress(current, expected))
        }
        return wanted.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            legacyScoState == AudioManager.SCO_AUDIO_STATE_CONNECTED
    }

    /** Undoes the link, the listeners and call mode. Safe to call more than once. */
    fun release() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) releaseModern() else releaseLegacy()
        target = null
        audioManager.mode = AudioManager.MODE_NORMAL
        log("Call audio released, audio mode → NORMAL")
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun requestModern(device: AudioDeviceInfo): Boolean {
        if (commListener == null) {
            val listener = AudioManager.OnCommunicationDeviceChangedListener { current ->
                log("Phone's call-audio device is now: ${current?.let { AudioEndpoint.from(it).label } ?: "none"}")
                onLinkChanged?.invoke()
            }
            audioManager.addOnCommunicationDeviceChangedListener(appContext.mainExecutor, listener)
            commListener = listener
        }
        val candidates = audioManager.availableCommunicationDevices
        val match = candidates.firstOrNull { it.id == device.id }
            ?: candidates.filter { it.type == device.type }.let { sameType ->
                sameType.firstOrNull { sameAddress(it, device) } ?: sameType.firstOrNull()
            }
        if (match == null) {
            log(
                "No call-audio route matches ${AudioEndpoint.from(device).label}. " +
                    "The phone offers: ${candidates.joinToString { AudioEndpoint.from(it).label }}",
            )
            return false
        }
        commDevice = match
        val accepted = try {
            audioManager.setCommunicationDevice(match)
        } catch (e: IllegalArgumentException) {
            log("setCommunicationDevice failed: ${e.message}")
            false
        }
        log("Asked for call audio via ${AudioEndpoint.from(match).label}: ${if (accepted) "accepted" else "refused"}")
        return accepted
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun releaseModern() {
        if (commDevice != null) audioManager.clearCommunicationDevice()
        commDevice = null
        (commListener as? AudioManager.OnCommunicationDeviceChangedListener)?.let {
            audioManager.removeOnCommunicationDeviceChangedListener(it)
        }
        commListener = null
    }

    @Suppress("DEPRECATION")
    private fun requestLegacy(device: AudioDeviceInfo): Boolean {
        when (device.type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> {
                registerScoReceiver()
                audioManager.startBluetoothSco()
                audioManager.isBluetoothScoOn = true
                legacySco = true
                log("Started Bluetooth SCO (Android 11 and older)")
            }
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> {
                audioManager.isSpeakerphoneOn = true
                legacySpeaker = true
            }
        }
        return true
    }

    @Suppress("DEPRECATION")
    private fun releaseLegacy() {
        if (legacySco) {
            audioManager.isBluetoothScoOn = false
            audioManager.stopBluetoothSco()
            legacySco = false
        }
        if (legacySpeaker) {
            audioManager.isSpeakerphoneOn = false
            legacySpeaker = false
        }
        scoReceiver?.let { runCatching { appContext.unregisterReceiver(it) } }
        scoReceiver = null
    }

    private fun registerScoReceiver() {
        if (scoReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val state = intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, AudioManager.SCO_AUDIO_STATE_ERROR)
                legacyScoState = state
                log("Bluetooth SCO: ${scoStateName(state)}")
                onLinkChanged?.invoke()
            }
        }
        // A sticky system broadcast, so the current state arrives right away.
        ContextCompat.registerReceiver(
            appContext,
            receiver,
            IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED),
            ContextCompat.RECEIVER_EXPORTED,
        )
        scoReceiver = receiver
    }

    private fun sameAddress(a: AudioDeviceInfo, b: AudioDeviceInfo): Boolean {
        val address = AudioEndpoint.addressOf(a)
        return address.isNotEmpty() && address == AudioEndpoint.addressOf(b)
    }

    companion object {
        fun modeName(mode: Int): String = when (mode) {
            AudioManager.MODE_NORMAL -> "NORMAL"
            AudioManager.MODE_RINGTONE -> "RINGTONE"
            AudioManager.MODE_IN_CALL -> "IN_CALL"
            AudioManager.MODE_IN_COMMUNICATION -> "IN_COMMUNICATION"
            AudioManager.MODE_CALL_SCREENING -> "CALL_SCREENING"
            else -> "mode $mode"
        }

        private fun scoStateName(state: Int): String = when (state) {
            AudioManager.SCO_AUDIO_STATE_CONNECTED -> "connected"
            AudioManager.SCO_AUDIO_STATE_CONNECTING -> "connecting"
            AudioManager.SCO_AUDIO_STATE_DISCONNECTED -> "disconnected"
            else -> "error"
        }
    }
}
