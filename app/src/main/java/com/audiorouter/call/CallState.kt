package com.audiorouter.call

import com.audiorouter.audio.AudioEndpoint

enum class CallDirection { OUTGOING, INCOMING }

enum class CallPhase {
    /** Outgoing: "Calling…"/"Ringing…". Incoming: the phone is ringing. */
    RINGING,
    /** Answered; the two phones are finding each other. */
    CONNECTING,
    ACTIVE,
    /** The network dropped; trying to get the call back. */
    RECONNECTING,
    ENDED,
}

/** How the connection is doing, from WebRTC's stats. */
data class CallQuality(
    /** Network round trip in ms (two-way); the one-way delay is about half. */
    val rttMs: Int?,
    /** True when the audio goes through the TURN relay instead of directly between phones. */
    val relayed: Boolean,
    /** Packets lost recently, in percent. */
    val lossPercent: Double?,
    /** Audio WebRTC is holding back to smooth out network jitter, in ms. */
    val jitterBufferMs: Int?,
)

/** Where call audio is going: what the app picked and what the phone actually used. */
data class RouteStatus(
    val inputs: List<AudioEndpoint> = emptyList(),
    val outputs: List<AudioEndpoint> = emptyList(),
    val input: AudioEndpoint? = null,
    val output: AudioEndpoint? = null,
    val actualInput: AudioEndpoint? = null,
    val actualOutput: AudioEndpoint? = null,
)

data class CallState(
    val callId: String,
    val peerId: String,
    val peerName: String,
    val direction: CallDirection,
    val phase: CallPhase,
    /** Outgoing only: the other phone has been reached and is ringing. */
    val peerRinging: Boolean = false,
    /** SystemClock.elapsedRealtime() when the call first connected. */
    val connectedAt: Long? = null,
    val muted: Boolean = false,
    val endReason: String? = null,
    val quality: CallQuality? = null,
    /** Something worth telling the user mid-call, e.g. that ringing their phone failed. */
    val notice: String? = null,
)
