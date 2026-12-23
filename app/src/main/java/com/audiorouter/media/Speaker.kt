package com.audiorouter.media

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.audiorouter.Graph
import com.audiorouter.call.CallPhase
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Speaks short texts into your earphones (or whatever output the Audio tab picked): who's
 * calling, messages read aloud while riding, alerts. Uses the phone's own text-to-speech
 * (free, works offline with the installed voices). One at a time, in order; skipped during a
 * call so it never talks over the other person.
 */
class Speaker(private val context: Context) {
    /** Something to say ([text]) or a voice note to play ([file]), in turn. */
    private class Item(
        val text: String?,
        val file: File?,
        val id: String?,
        val urgent: Boolean,
        val done: CompletableDeferred<Boolean>?,
        /** Asked for by the user: fine on the loudspeaker too. */
        val anyOutput: Boolean = false,
    )

    private val queue = Channel<Item>(capacity = 12, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private var tts: TextToSpeech? = null
    private var ready: CompletableDeferred<Boolean>? = null
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val counter = AtomicInteger()

    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    /** False if the phone has no text-to-speech at all (then nothing is spoken). */
    @Volatile var available: Boolean = true
        private set

    init {
        Graph.appScope.launch {
            for (item in queue) {
                val spoken = runCatching { speakNow(item) }.getOrDefault(false)
                item.done?.complete(spoken)
            }
        }
    }

    /**
     * Queues [text]. [urgent] ones (e.g. a crash alert) are spoken even during a call. Others only
     * into earphones or a headset, unless [anyOutput] (the user asked, e.g. "Read aloud").
     */
    fun say(text: String, urgent: Boolean = false, anyOutput: Boolean = false) {
        if (text.isBlank()) return
        queue.trySend(Item(text, null, null, urgent, null, anyOutput))
    }

    /** Speaks [text] and waits until it's finished. True if it was spoken. */
    suspend fun sayAndWait(text: String, urgent: Boolean = false): Boolean {
        val done = CompletableDeferred<Boolean>()
        if (queue.trySend(Item(text, null, null, urgent, done)).isFailure) return false
        return done.await()
    }

    /** Plays a voice note ([id]: its message) after what's queued before it. [onDone]: true if it played to the end. */
    fun play(id: String, file: File, onDone: (Boolean) -> Unit = {}) {
        val done = CompletableDeferred<Boolean>()
        if (queue.trySend(Item(null, file, id, false, done)).isFailure) return
        Graph.appScope.launch { onDone(done.await()) }
    }

    /** Stops what's being said and drops the queue. */
    fun stopAll() {
        while (queue.tryReceive().isSuccess) Unit
        if (_speaking.value) Graph.player.stop()
    }

    private suspend fun speakNow(item: Item): Boolean {
        val call = Graph.calls.state.value
        if (!item.urgent && call != null && call.phase != CallPhase.ENDED) return false
        // Nor over a group call or ride.
        if (!item.urgent && Graph.rooms.active) return false
        // Never read your messages out of the phone's loudspeaker: only into earphones or a headset.
        if (!item.urgent && !item.anyOutput && !privateOutputConnected()) return false
        if (item.file != null) return playNow(item.id ?: item.file.name, item.file)
        val text = item.text ?: return false
        val engine = engine() ?: return false
        val id = "say-${counter.incrementAndGet()}"
        val file = File(context.cacheDir, "$id.wav")
        val synthesized = CompletableDeferred<Boolean>()
        pending[id] = synthesized
        val result = engine.synthesizeToFile(text, Bundle(), file, id)
        if (result != TextToSpeech.SUCCESS) {
            pending.remove(id)
            return false
        }
        val ok = withTimeoutOrNull(SYNTH_TIMEOUT_MS) { synthesized.await() } ?: false
        pending.remove(id)
        if (!ok || !file.exists()) {
            file.delete()
            return false
        }
        val played = CompletableDeferred<Boolean>()
        _speaking.value = true
        val started = Graph.player.play(id, file, VoicePlayer.Kind.ANNOUNCEMENT, onDone = { played.complete(it) })
        val finished = if (started) withTimeoutOrNull(PLAY_TIMEOUT_MS) { played.await() } ?: false else false
        _speaking.value = false
        file.delete()
        return finished
    }

    private suspend fun playNow(id: String, file: File): Boolean {
        if (!file.exists()) return false
        val played = CompletableDeferred<Boolean>()
        _speaking.value = true
        val started = Graph.player.play(id, file, VoicePlayer.Kind.VOICE_NOTE, onDone = { played.complete(it) })
        val finished = if (started) withTimeoutOrNull(NOTE_TIMEOUT_MS) { played.await() } ?: false else false
        _speaking.value = false
        return finished
    }

    private fun privateOutputConnected(): Boolean {
        val audio = context.getSystemService(AudioManager::class.java) ?: return false
        return audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in PRIVATE_OUTPUTS }
    }

    /** The text-to-speech engine, started on first use. Null if the phone has none. */
    private suspend fun engine(): TextToSpeech? {
        tts?.let { existing ->
            return if (ready?.await() == true) existing else null
        }
        val waiting = CompletableDeferred<Boolean>()
        ready = waiting
        val engine = TextToSpeech(context.applicationContext) { status -> waiting.complete(status == TextToSpeech.SUCCESS) }
        tts = engine
        val ok = withTimeoutOrNull(INIT_TIMEOUT_MS) { waiting.await() } ?: false
        if (!ok) {
            Log.w(TAG, "No text-to-speech on this phone")
            available = false
            return null
        }
        val language = engine.isLanguageAvailable(Locale.getDefault())
        engine.language = if (language >= TextToSpeech.LANG_AVAILABLE) Locale.getDefault() else Locale.UK
        engine.setSpeechRate(1.05f)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit

            override fun onDone(utteranceId: String?) {
                utteranceId?.let { pending[it]?.complete(true) }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                utteranceId?.let { pending[it]?.complete(false) }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                utteranceId?.let { pending[it]?.complete(false) }
            }
        })
        return engine
    }

    private companion object {
        const val TAG = "AudioRouter"
        const val INIT_TIMEOUT_MS = 8_000L
        const val SYNTH_TIMEOUT_MS = 10_000L
        const val PLAY_TIMEOUT_MS = 60_000L
        const val NOTE_TIMEOUT_MS = 15 * 60_000L
        val PRIVATE_OUTPUTS = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_HEARING_AID,
            26, // TYPE_BLE_HEADSET
            30, // TYPE_BLE_BROADCAST
        )
    }
}
