package com.audiorouter.lab

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Process
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.audiorouter.audio.AudioEndpoint
import com.audiorouter.audio.CallAudioLink
import com.audiorouter.audio.RouteMethod
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The routing test: plays whatever [input] hears straight into [output], live.
 * If you hear the helmet mic in your wired earphones, this phone can do split routing.
 *
 * Runs on its own audio thread. Call [stop] to end it; [onFinished] runs (on that thread)
 * once both streams and the call link have been released.
 */
class SplitLoopback(
    context: Context,
    private val input: AudioDeviceInfo,
    private val output: AudioDeviceInfo,
    private val method: RouteMethod,
    private val onFinished: () -> Unit,
) {
    private val appContext = context.applicationContext
    private val link = CallAudioLink(appContext) { LabState.log(it) }
    private val inputEndpoint = AudioEndpoint.from(input)
    private val outputEndpoint = AudioEndpoint.from(output)

    @Volatile private var running = false
    private var thread: Thread? = null

    // Touched only on the audio thread.
    private var record: AudioRecord? = null
    private var track: AudioTrack? = null
    private var lastRoutedInputId = -1
    private var lastRoutedOutputId = -1
    private var lastLinkState: LinkState? = null

    fun start() {
        check(thread == null) { "Test already started" }
        running = true
        thread = Thread({ runTest() }, "split-loopback").also { it.start() }
    }

    fun stop() {
        running = false
    }

    private fun runTest() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        try {
            check(
                ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED,
            ) { "Microphone permission is not granted" }

            LabState.log("Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            LabState.log("Method: ${method.title}")
            LabState.log("Mic: ${inputEndpoint.label}  →  Sound: ${outputEndpoint.label}")

            // A Bluetooth headset's mic only works while the phone's Bluetooth call link is open.
            val bluetoothTarget = when {
                inputEndpoint.isBluetoothCallAudio -> input
                outputEndpoint.isBluetoothCallAudio -> output
                else -> null
            }
            if (inputEndpoint.isBluetoothCallAudio && outputEndpoint.isBluetoothCallAudio &&
                !inputEndpoint.sameDeviceAs(outputEndpoint)
            ) {
                LabState.log("Only one Bluetooth call link can run at a time; opening it on the mic's device.")
            }
            // With no Bluetooth involved, point the phone's call route at the output so its default agrees with us.
            val routeTarget = bluetoothTarget
                ?: output.takeIf { outputEndpoint.canCarryCalls && method.usesCallMode }

            link.enterMode(callMode = method.usesCallMode)
            LabState.update {
                it.copy(
                    linkState = if (bluetoothTarget != null) LinkState.CONNECTING else LinkState.NOT_NEEDED,
                    linkDevice = bluetoothTarget?.let { device -> AudioEndpoint.from(device).label }.orEmpty(),
                )
            }

            var linkRequestedAt = 0L
            if (routeTarget != null && method.usesCallMode) {
                link.request(routeTarget)
                linkRequestedAt = SystemClock.elapsedRealtime()
                if (bluetoothTarget != null) waitForLink()
            }

            record = openRecord().also { it.startRecording() }
            track = openTrack().also { it.play() }
            var micOpenedOnLink = bluetoothTarget == null || link.isActive()

            if (routeTarget != null && !method.usesCallMode) {
                // Outside call mode the phone honours the request only while we are recording/playing.
                link.request(routeTarget)
                linkRequestedAt = SystemClock.elapsedRealtime()
            }

            LabState.update { it.copy(phase = LabPhase.RUNNING) }
            LabState.log("Running – speak into the selected mic")

            val frame = ShortArray(FRAME_SAMPLES)
            var peak = 0f
            var lastLevelAt = 0L
            var lastRouteAt = 0L
            while (running) {
                val rec = record ?: break
                val trk = track ?: break

                val read = rec.read(frame, 0, frame.size)
                when {
                    read == AudioRecord.ERROR_DEAD_OBJECT -> {
                        LabState.log("Mic stream was lost (device change?) – reopening it")
                        reopenRecord()
                        continue
                    }
                    read < 0 -> error("Reading the mic failed (code $read)")
                    read == 0 -> continue
                }
                peak = max(peak, levelOf(frame, read))

                val written = trk.write(frame, 0, read)
                if (written == AudioTrack.ERROR_DEAD_OBJECT) {
                    LabState.log("Sound stream was lost (device change?) – reopening it")
                    reopenTrack()
                } else if (written < 0) {
                    error("Playing the sound failed (code $written)")
                }

                val now = SystemClock.elapsedRealtime()
                if (now - lastLevelAt >= LEVEL_INTERVAL_MS) {
                    val shown = peak
                    LabState.update { it.copy(level = shown) }
                    peak = 0f
                    lastLevelAt = now
                }
                if (now - lastRouteAt >= ROUTE_INTERVAL_MS) {
                    lastRouteAt = now
                    val linkUp = bluetoothTarget == null || link.isActive()
                    if (linkUp && !micOpenedOnLink && inputEndpoint.isBluetoothCallAudio) {
                        // Some phones only deliver Bluetooth mic audio to streams opened after the link is up.
                        LabState.log("Bluetooth call link is up – reopening the mic on it")
                        reopenRecord()
                        micOpenedOnLink = true
                    }
                    val linkState = when {
                        bluetoothTarget == null -> LinkState.NOT_NEEDED
                        linkUp -> LinkState.ACTIVE
                        linkRequestedAt > 0 && now - linkRequestedAt > LINK_TIMEOUT_MS -> LinkState.NOT_CONNECTED
                        else -> LinkState.CONNECTING
                    }
                    publishRouting(linkState)
                }
            }
        } catch (t: Throwable) {
            val message = t.message ?: t.javaClass.simpleName
            LabState.log("Test failed: $message")
            LabState.update { it.copy(error = message) }
        } finally {
            releaseStreams()
            runCatching { link.release() }
            LabState.update { it.copy(phase = LabPhase.IDLE, level = 0f) }
            LabState.log("Test stopped")
            onFinished()
        }
    }

    private fun waitForLink() {
        val startedAt = SystemClock.elapsedRealtime()
        while (running && !link.isActive()) {
            if (SystemClock.elapsedRealtime() - startedAt > LINK_TIMEOUT_MS) {
                LabState.log("Bluetooth call link didn't come up within ${LINK_TIMEOUT_MS / 1000} s – continuing anyway")
                return
            }
            Thread.sleep(100)
        }
        if (running) LabState.log("Bluetooth call link is up after ${SystemClock.elapsedRealtime() - startedAt} ms")
    }

    /** Reports where the phone really routed each stream, which can differ from what we asked for. */
    private fun publishRouting(linkState: LinkState) {
        val routedIn = record?.routedDevice
        val routedOut = track?.routedDevice
        val inEndpoint = routedIn?.let { AudioEndpoint.from(it) }
        val outEndpoint = routedOut?.let { AudioEndpoint.from(it) }
        if ((routedIn?.id ?: 0) != lastRoutedInputId) {
            lastRoutedInputId = routedIn?.id ?: 0
            LabState.log("Mic is actually using: ${inEndpoint?.label ?: "unknown"}")
        }
        if ((routedOut?.id ?: 0) != lastRoutedOutputId) {
            lastRoutedOutputId = routedOut?.id ?: 0
            LabState.log("Sound is actually going to: ${outEndpoint?.label ?: "unknown"}")
        }
        if (linkState != lastLinkState) {
            lastLinkState = linkState
            if (linkState == LinkState.NOT_CONNECTED) LabState.log("Bluetooth call link is still not up")
        }
        LabState.update { it.copy(actualInput = inEndpoint, actualOutput = outEndpoint, linkState = linkState) }
    }

    @SuppressLint("MissingPermission") // Checked at the start of runTest().
    private fun openRecord(): AudioRecord {
        val minBytes = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord.Builder()
            // VOICE_COMMUNICATION is what calling apps use; it also turns on the phone's echo/noise cancelling.
            .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
            )
            .setBufferSizeInBytes(max(minBytes, FRAME_BYTES * 8))
            .build()
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            error("Couldn't open the microphone. Is another app using it?")
        }
        val pinned = rec.setPreferredDevice(input)
        LabState.log("Mic stream pinned to ${inputEndpoint.label}: ${if (pinned) "accepted" else "REJECTED"}")
        return rec
    }

    private fun openTrack(): AudioTrack {
        val minBytes = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val trk = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(method.playbackUsage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(max(minBytes, FRAME_BYTES * 8))
            .build()
        if (trk.state != AudioTrack.STATE_INITIALIZED) {
            trk.release()
            error("Couldn't open the audio output.")
        }
        val pinned = trk.setPreferredDevice(output)
        LabState.log("Sound stream pinned to ${outputEndpoint.label}: ${if (pinned) "accepted" else "REJECTED"}")
        return trk
    }

    private fun reopenRecord() {
        record?.let { runCatching { it.stop() }; it.release() }
        record = null
        record = openRecord().also { it.startRecording() }
        lastRoutedInputId = -1
    }

    private fun reopenTrack() {
        track?.let { runCatching { it.stop() }; it.release() }
        track = null
        track = openTrack().also { it.play() }
        lastRoutedOutputId = -1
    }

    private fun releaseStreams() {
        record?.let { runCatching { it.stop() }; it.release() }
        record = null
        track?.let {
            runCatching {
                it.pause()
                it.flush()
                it.stop()
            }
            it.release()
        }
        track = null
    }

    /** Loudness of one frame on a 0..1 scale (-60 dBFS .. 0 dBFS). */
    private fun levelOf(buffer: ShortArray, count: Int): Float {
        var sum = 0.0
        for (i in 0 until count) {
            val sample = buffer[i].toDouble()
            sum += sample * sample
        }
        val rms = sqrt(sum / count) / Short.MAX_VALUE
        if (rms <= 0.0) return 0f
        return ((20 * log10(rms) + 60) / 60).coerceIn(0.0, 1.0).toFloat()
    }

    private companion object {
        const val SAMPLE_RATE = 16_000 // Bluetooth call audio is 8 or 16 kHz anyway
        const val FRAME_SAMPLES = SAMPLE_RATE / 100 // 10 ms
        const val FRAME_BYTES = FRAME_SAMPLES * 2
        const val LINK_TIMEOUT_MS = 5_000L // stays inside Android's 6 s call-mode grace period
        const val LEVEL_INTERVAL_MS = 100L
        const val ROUTE_INTERVAL_MS = 500L
    }
}
