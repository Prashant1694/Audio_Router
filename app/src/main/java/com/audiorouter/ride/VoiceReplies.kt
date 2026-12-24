package com.audiorouter.ride

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.audiorouter.Graph
import com.audiorouter.audio.AudioPorts
import com.audiorouter.audio.fx.NoiseReducer
import com.audiorouter.audio.fx.VoiceActivityDetector
import com.audiorouter.call.CallPhase
import com.audiorouter.media.HelmetButton
import com.audiorouter.media.SpeechGate
import com.audiorouter.media.VoiceRecorder
import com.audiorouter.ride.track.RideEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Hands-free voice replies while riding: "Reply to Rahul after the tone", a beep, then whatever
 * you say (until you stop talking) goes back as a voice message. Saying nothing sends nothing.
 * Uses the helmet mic with noise reduction, so wind and engine noise don't count as talking.
 * Main thread.
 */
class VoiceReplies(private val context: Context) {
    private val recorder = VoiceRecorder(context) { Graph.ride.log(it) }
    private var job: Job? = null
    private val lastOffered = HashMap<String, Long>()

    /** A reply is being prompted for or recorded. */
    val busy: Boolean get() = job?.isActive == true

    /** Android lets the app record now (ride mode holds the background mic, the permission is granted, no call). */
    fun canListen(): Boolean {
        val call = Graph.calls.state.value
        return Graph.ride.state.value.micReady &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            (call == null || call.phase == CallPhase.ENDED) &&
            !Graph.rooms.active &&
            AudioPorts.helmetConnected(context)
    }

    /** Offers a reply to [peer] (at most once a minute per person, one at a time). */
    fun offer(peer: String, name: String) {
        if (busy || !canListen()) return
        val now = SystemClock.elapsedRealtime()
        if (now - (lastOffered[peer] ?: 0L) < OFFER_GAP_MS) return
        lastOffered[peer] = now
        start(peer, name)
    }

    /** You asked to reply (the helmet's button): right away, whenever the last one was. */
    fun replyNow(peer: String, name: String) {
        if (busy) return
        if (!canListen()) {
            Graph.speaker.say("Can't record a reply right now.", urgent = true)
            return
        }
        lastOffered[peer] = SystemClock.elapsedRealtime()
        start(peer, name)
    }

    private fun start(peer: String, name: String) {
        job = Graph.appScope.launch {
            // Meanwhile the helmet's button sends the reply (press) or drops it (press twice).
            Graph.helmet.hold(HelmetButton.Hold.RECORDING)
            try {
                record(peer, name)
            } catch (e: CancellationException) {
                recorder.cancel()
                throw e
            } finally {
                Graph.helmet.release(HelmetButton.Hold.RECORDING)
            }
        }
    }

    /** Ends the recording now and sends what was said (e.g. from the helmet button). */
    fun finish() = recorder.stop()

    fun cancel() {
        recorder.cancel()
        job?.cancel()
    }

    private suspend fun record(peer: String, name: String) {
        if (!Graph.speaker.sayAndWait("Reply to $name after the tone.")) return
        if (!canListen()) return
        val file = Graph.chats.newMediaFile("reply", "m4a")
        val detector = VoiceActivityDetector(VoiceRecorder.RATE, hangoverMs = 300, marginDb = 10.0)
        val cleaner = NoiseReducer().apply {
            configure(VoiceRecorder.RATE)
            adaptive = true
            strength = 0.8f
        }
        var frames = 0
        val gate = SpeechGate { frame, count ->
            // The first moment holds the beep: don't take it for talking.
            frames++
            detector.process(frame, count) && frames > IGNORE_FRAMES
        }
        val result = recorder.record(
            file,
            VoiceRecorder.Options(
                input = AudioPorts.preferredMic(context),
                maxMs = MAX_REPLY_MS,
                speech = gate,
                noSpeechMs = NO_SPEECH_MS,
                endSilenceMs = END_SILENCE_MS,
                process = { block, n -> cleaner.process(block, n) },
                onStarted = ::beep,
            ),
        )
        if (result == null) {
            Graph.speaker.say("Nothing sent.")
            return
        }
        Graph.chats.sendVoice(peer, result.file, result.durationMs)
        Graph.ride.log("Voice reply to $name (${result.durationMs / 1000} s)")
        Graph.ride.recorder.note(RideEvent.Kind.REPLY, name)
        Graph.speaker.say("Sent to $name.")
    }

    /** On the recording thread: must not block it. */
    private fun beep() {
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 70)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
            Handler(Looper.getMainLooper()).postDelayed({ runCatching { tone.release() } }, 400)
        }
    }

    private companion object {
        const val OFFER_GAP_MS = 60_000L
        const val MAX_REPLY_MS = 60_000L
        const val NO_SPEECH_MS = 5_000L
        const val END_SILENCE_MS = 2_000L
        const val IGNORE_FRAMES = 20 // 400 ms
    }
}
