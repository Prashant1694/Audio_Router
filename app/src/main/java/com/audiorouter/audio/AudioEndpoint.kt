package com.audiorouter.audio

import android.media.AudioDeviceInfo
import android.os.Build

/**
 * A microphone or an output (speaker, earphones, headset) as the app shows it.
 *
 * [key] identifies the physical device across reconnects (the platform's numeric [id]
 * can change when a Bluetooth device reconnects), so a selection survives list refreshes.
 */
data class AudioEndpoint(
    val id: Int,
    val type: Int,
    val isInput: Boolean,
    val label: String,
    val address: String,
) {
    val key: String get() = (if (isInput) "in|" else "out|") + "$type|$address"

    /** Bluetooth devices that carry call audio (mic and speaker) over a call link. */
    val isBluetoothCallAudio: Boolean get() = type in BLUETOOTH_CALL_TYPES

    val isBluetooth: Boolean get() = type in BLUETOOTH_TYPES

    val isWired: Boolean get() = type in WIRED_TYPES

    /** Outputs the phone can use as its call-audio device. */
    val canCarryCalls: Boolean get() = type in CALL_CAPABLE_OUTPUT_TYPES

    /** Same kind of device at the same address (an empty address matches any). */
    fun sameDeviceAs(other: AudioEndpoint): Boolean =
        type == other.type && (address.isEmpty() || other.address.isEmpty() || address == other.address)

    companion object {
        fun from(info: AudioDeviceInfo): AudioEndpoint = AudioEndpoint(
            id = info.id,
            type = info.type,
            isInput = info.isSource,
            label = labelFor(info),
            address = addressOf(info),
        )

        fun addressOf(info: AudioDeviceInfo): String =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.address.orEmpty() else ""

        /** Sort order for lists: Bluetooth call devices first, the phone's own hardware last. */
        internal fun rank(type: Int): Int = when (type) {
            in BLUETOOTH_CALL_TYPES -> 0
            in WIRED_TYPES -> 1
            in BLUETOOTH_TYPES -> 2
            AudioDeviceInfo.TYPE_BUILTIN_MIC, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> 3
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> 4
            else -> 5
        }

        private fun labelFor(info: AudioDeviceInfo): String {
            val kind = kindName(info.type, info.isSource)
            val name = info.productName?.toString()?.trim().orEmpty()
            val address = addressOf(info)
            return when {
                info.type in NAMED_TYPES && name.isNotEmpty() -> "$kind · $name"
                info.type == AudioDeviceInfo.TYPE_BUILTIN_MIC && address.isNotEmpty() -> "$kind ($address)"
                else -> kind
            }
        }

        private fun kindName(type: Int, isInput: Boolean): String = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Phone microphone"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Phone earpiece"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone loudspeaker"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> if (isInput) "Wired headset mic" else "Wired earphones (with mic)"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired earphones"
            AudioDeviceInfo.TYPE_USB_HEADSET -> if (isInput) "USB headset mic" else "USB / USB-C earphones"
            AudioDeviceInfo.TYPE_USB_DEVICE -> if (isInput) "USB audio input" else "USB audio output"
            AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB accessory"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> if (isInput) "Bluetooth headset mic" else "Bluetooth headset (call audio)"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth (media audio)"
            AudioDeviceInfo.TYPE_BLE_HEADSET -> if (isInput) "Bluetooth LE headset mic" else "Bluetooth LE headset"
            AudioDeviceInfo.TYPE_BLE_SPEAKER -> "Bluetooth LE speaker"
            AudioDeviceInfo.TYPE_HEARING_AID -> "Hearing aid"
            AudioDeviceInfo.TYPE_LINE_ANALOG -> if (isInput) "Line in" else "Line out"
            AudioDeviceInfo.TYPE_AUX_LINE -> "Aux line out"
            else -> "Audio device (type $type)"
        }
    }
}

internal val BLUETOOTH_CALL_TYPES = setOf(
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_BLE_HEADSET,
)

internal val BLUETOOTH_TYPES = BLUETOOTH_CALL_TYPES + setOf(
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    AudioDeviceInfo.TYPE_BLE_SPEAKER,
    AudioDeviceInfo.TYPE_HEARING_AID,
)

internal val WIRED_TYPES = setOf(
    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_USB_HEADSET,
    AudioDeviceInfo.TYPE_USB_DEVICE,
    AudioDeviceInfo.TYPE_USB_ACCESSORY,
    AudioDeviceInfo.TYPE_LINE_ANALOG,
    AudioDeviceInfo.TYPE_AUX_LINE,
)

/** Device types that show a useful product name (Bluetooth / USB gadgets). */
private val NAMED_TYPES = BLUETOOTH_TYPES + setOf(
    AudioDeviceInfo.TYPE_USB_HEADSET,
    AudioDeviceInfo.TYPE_USB_DEVICE,
    AudioDeviceInfo.TYPE_USB_ACCESSORY,
)

internal val INPUT_TYPES = setOf(
    AudioDeviceInfo.TYPE_BUILTIN_MIC,
    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_USB_HEADSET,
    AudioDeviceInfo.TYPE_USB_DEVICE,
    AudioDeviceInfo.TYPE_USB_ACCESSORY,
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_LINE_ANALOG,
)

internal val OUTPUT_TYPES = setOf(
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_USB_HEADSET,
    AudioDeviceInfo.TYPE_USB_DEVICE,
    AudioDeviceInfo.TYPE_USB_ACCESSORY,
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_BLE_SPEAKER,
    AudioDeviceInfo.TYPE_HEARING_AID,
    AudioDeviceInfo.TYPE_LINE_ANALOG,
    AudioDeviceInfo.TYPE_AUX_LINE,
)

private val CALL_CAPABLE_OUTPUT_TYPES = setOf(
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_USB_HEADSET,
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_BLE_SPEAKER,
    AudioDeviceInfo.TYPE_HEARING_AID,
)
