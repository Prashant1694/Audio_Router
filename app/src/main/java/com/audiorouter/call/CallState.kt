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

/** Recording the call: only with both people agreeing, asked through [CallControl]. */
enum class RecordState {
    NONE,
    /** You asked; waiting for them to agree. */
    ASKING,
    /** They asked; waiting for you to answer. */
    ASKED,
    /** You are recording (they agreed). */
    RECORDING,
    /** They are recording (you agreed). */
    PEER_RECORDING,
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
    /** Incoming while riding: SystemClock.elapsedRealtime() when it will answer by itself. */
    val autoAnswerAt: Long? = null,
    /** The other phone's app talks over the call's side channel (mute, riding, recording consent). */
    val peerControls: Boolean = false,
    val peerMuted: Boolean = false,
    val peerRiding: Boolean = false,
    val recording: RecordState = RecordState.NONE,
    /** SystemClock.elapsedRealtime() when the recording started (either side's). */
    val recordingSince: Long? = null,
    /** Ended, outgoing, not answered: offer to leave a voice message instead. */
    val offerVoicemail: Boolean = false,
    /** The call uses less mobile data (lower voice quality), chosen when it started. */
    val lowData: Boolean = false,
    /** Noise reduction is listening to the noise around you (you keep quiet a moment). */
    val noiseLearning: Boolean = false,
    /** Noise reduction has learned the noise for the mic in use. */
    val noiseLearned: Boolean = false,
) {
    /** They're calling you, and you haven't answered yet. */
    val ringsHere: Boolean get() = direction == CallDirection.INCOMING && phase == CallPhase.RINGING
}
