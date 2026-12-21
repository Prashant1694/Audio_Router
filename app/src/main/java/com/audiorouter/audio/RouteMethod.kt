package com.audiorouter.audio

import android.media.AudioAttributes

/**
 * Ways of asking the phone for a split route. Phone makers' audio drivers differ in
 * which of these they honour, so the Routing Lab lets you try each one.
 */
enum class RouteMethod(val title: String, val summary: String) {
    CALL_MODE(
        title = "Call mode (recommended)",
        summary = "The phone switches to call mode, like WhatsApp does. The mic and the sound are pinned to their devices separately.",
    ),
    CALL_MODE_MEDIA_PLAYBACK(
        title = "Call mode, voice played as media",
        summary = "Try this if the sound still comes out of the helmet with the first method.",
    ),
    NORMAL_MODE(
        title = "Normal mode",
        summary = "The phone stays out of call mode and only opens the Bluetooth link. Try this last.",
    );

    val usesCallMode: Boolean get() = this != NORMAL_MODE

    val playbackUsage: Int
        get() = if (this == CALL_MODE) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA
}
