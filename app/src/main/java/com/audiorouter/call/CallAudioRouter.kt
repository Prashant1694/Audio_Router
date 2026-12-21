package com.audiorouter.call

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.audiorouter.audio.AudioEndpoint
import com.audiorouter.audio.AudioEndpointCatalog
import com.audiorouter.audio.CallAudioLink
import com.audiorouter.audio.RoutePreferences
import com.audiorouter.audio.callOutputs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Sends call audio where you want it, e.g. helmet mic in, earphones out. Same recipe as the
 * Routing Lab's "Call mode": open the phone's Bluetooth call link (needed for a headset mic),
 * then pin the mic stream and the playback stream to their own devices. Follows devices being
 * plugged in or switched off mid-call. Main thread only.
 */
class CallAudioRouter(
    context: Context,
    private val prefs: RoutePreferences,
    private val engine: CallEngine,
    private val log: (String) -> Unit,
) {
    private val audioManager = context.applicationContext.getSystemService(AudioManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val link = CallAudioLink(context, log)

    private var running = false
    private var input: AudioDeviceInfo? = null
    @Volatile private var output: AudioDeviceInfo? = null // also read on WebRTC's audio thread
    private var linkTargetKey: String? = null
    private var linkWasActive = false
    private var linkRetries = 0
    private var linkRetryAt = 0L // when to ask again after the phone refused the link; 0 = not waiting
    private val extraTracks = mutableSetOf<android.media.AudioTrack>()

    private val _status = MutableStateFlow(RouteStatus())
    val status: StateFlow<RouteStatus> = _status.asStateFlow()

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            if (running) apply("device connected")
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (running) apply("device disconnected")
        }
    }

    init {
        link.onLinkChanged = { if (running) onLinkChanged() }
    }

    /** What a call would use right now, for the home screen. */
    fun preview(): Pair<AudioEndpoint?, AudioEndpoint?> {
        val inputs = AudioEndpointCatalog.list(audioManager, inputs = true)
        val outputs = AudioEndpointCatalog.list(audioManager, inputs = false).callOutputs()
        return prefs.pickMic(inputs) to prefs.pickSound(outputs)
    }

    /** Puts the phone in call mode and routes audio. Call as soon as a call starts or is answered. */
    fun start() {
        if (running) return
        running = true
        linkWasActive = false
        linkRetries = 0
        linkRetryAt = 0L
        link.enterMode(callMode = true)
        audioManager.registerAudioDeviceCallback(deviceCallback, mainHandler)
        engine.onPlayoutStarted = {
            // Runs on WebRTC's audio thread right after call playback starts: pin it before much plays.
            pinPlayout()
            mainHandler.post { refreshActual() }
        }
        apply("call started")
    }

    fun stop() {
        if (!running) return
        running = false
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        engine.onPlayoutStarted = null
        engine.setPreferredInput(null)
        link.release()
        input = null
        output = null
        linkTargetKey = null
        linkRetryAt = 0L
        extraTracks.clear()
        _status.value = RouteStatus()
    }

    fun chooseInput(key: String) {
        val endpoint = _status.value.inputs.firstOrNull { it.key == key } ?: return
        prefs.chooseMic(endpoint)
        if (running) apply("you picked ${endpoint.label}")
    }

    fun chooseOutput(key: String) {
        val endpoint = _status.value.outputs.firstOrNull { it.key == key } ?: return
        prefs.chooseSound(endpoint)
        if (running) apply("you picked ${endpoint.label}")
    }

    /** Pins one of our own playback streams (e.g. the ringback tone) to the call output. */
    fun pin(track: android.media.AudioTrack) {
        extraTracks += track
        runCatching { track.setPreferredDevice(output) }
    }

    fun unpin(track: android.media.AudioTrack) {
        extraTracks -= track
    }

    /** Reads where the phone really sent each stream (shown with ✓ in the call screen). Call every second or so. */
    fun refreshActual() {
        if (!running) return
        if (linkRetryAt != 0L && SystemClock.elapsedRealtime() >= linkRetryAt) {
            linkRetryAt = 0L
            apply("asking again for the call-audio link")
        }
        val actualIn = runCatching { engine.recordStream()?.routedDevice }.getOrNull()?.let(AudioEndpoint::from)
        val actualOut = runCatching { engine.playoutTrack()?.routedDevice }.getOrNull()?.let(AudioEndpoint::from)
        val current = _status.value
        if (current.actualInput != actualIn || current.actualOutput != actualOut) {
            _status.value = current.copy(actualInput = actualIn, actualOutput = actualOut)
        }
    }

    private fun apply(reason: String) {
        val inputs = AudioEndpointCatalog.list(audioManager, inputs = true)
        val outputs = AudioEndpointCatalog.list(audioManager, inputs = false).callOutputs()
        val wantIn = prefs.pickMic(inputs)
        val wantOut = prefs.pickSound(outputs)
        val inDevice = wantIn?.let { AudioEndpointCatalog.resolve(audioManager, it.key) }
        val outDevice = wantOut?.let { AudioEndpointCatalog.resolve(audioManager, it.key) }

        // A Bluetooth headset's mic (or speaker) only works while the phone's Bluetooth call link is open.
        // Without Bluetooth, point the phone's call route at the output so its own default agrees with us.
        val linkTarget = when {
            wantIn?.isBluetoothCallAudio == true -> inDevice
            wantOut?.isBluetoothCallAudio == true -> outDevice
            wantOut?.canCarryCalls == true -> outDevice
            else -> null
        }
        val targetKey = linkTarget?.let { "${it.type}|${AudioEndpoint.addressOf(it)}" }
        if (targetKey != linkTargetKey) {
            linkWasActive = false
            linkRetryAt = 0L
            if (linkTarget == null) {
                link.clearRequest()
                linkTargetKey = null
            } else if (link.request(linkTarget)) {
                linkTargetKey = targetKey
                linkRetries = 0
            } else {
                // Refused (e.g. the headset is still connecting): forget it so it's asked again.
                linkTargetKey = null
                if (linkRetries < MAX_LINK_RETRIES) {
                    linkRetries++
                    linkRetryAt = SystemClock.elapsedRealtime() + LINK_RETRY_MS
                }
            }
        }

        if (inDevice?.id != input?.id) {
            input = inDevice
            engine.setPreferredInput(inDevice)
        }
        output = outDevice
        pinOutputs()

        log("Route ($reason): mic ${wantIn?.label ?: "phone default"} → sound ${wantOut?.label ?: "phone default"}")
        _status.value = _status.value.copy(inputs = inputs, outputs = outputs, input = wantIn, output = wantOut)
    }

    private fun onLinkChanged() {
        val active = link.isActive()
        if (active && !linkWasActive && input != null && engine.recordStream() != null) {
            // Some phones only deliver Bluetooth mic audio to a stream routed after the link is up.
            engine.repinInput()
            log("Bluetooth call link is up – re-pinned the mic")
        }
        linkWasActive = active
        refreshActual()
    }

    private fun pinOutputs() {
        pinPlayout()
        val out = output
        extraTracks.forEach { runCatching { it.setPreferredDevice(out) } }
    }

    private fun pinPlayout() {
        val out = output
        engine.playoutTrack()?.let { track ->
            runCatching { if (track.preferredDevice?.id != out?.id) track.setPreferredDevice(out) }
        }
    }

    private companion object {
        const val MAX_LINK_RETRIES = 5
        const val LINK_RETRY_MS = 3_000L
    }
}
