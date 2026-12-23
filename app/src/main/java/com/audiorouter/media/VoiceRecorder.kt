package com.audiorouter.media

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.os.SystemClock
import com.audiorouter.Graph
import com.audiorouter.audio.CallAudioLink
import com.audiorouter.audio.fx.Biquad
import java.io.File
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** Decides, 20 ms at a time, whether someone is talking (for hands-free voice replies). */
fun interface SpeechGate {
    fun isSpeech(frame: FloatArray, count: Int): Boolean
}

/**
 * Records a voice note from the chosen mic (also a Bluetooth helmet's: it opens the phone's
 * Bluetooth call link for that) into a small AAC file: 16 kHz mono, 32 kbps, about 240 KB a
 * minute. Applies the wind filter like calls do. One recording at a time.
 */
class VoiceRecorder(private val context: Context, private val log: (String) -> Unit) {

    enum class Ended { MANUAL, SILENCE, NO_SPEECH, MAX_LENGTH, CANCELLED, FAILED }

    data class Result(val file: File, val durationMs: Long, val ended: Ended)

    data class Options(
        /** The mic; null = the phone's default. */
        val input: AudioDeviceInfo? = null,
        val maxMs: Long = MAX_MS,
        /** Hands-free: stops after [endSilenceMs] of quiet once speech was heard. */
        val speech: SpeechGate? = null,
        /** Hands-free: gives up (no note) if nobody spoke within this long. */
        val noSpeechMs: Long = 6_000,
        val endSilenceMs: Long = 1_800,
        /** Extra processing on the samples (16-bit range floats), e.g. noise reduction. */
        val process: ((FloatArray, Int) -> Unit)? = null,
        /** Called (on the recording thread) once the mic is recording, e.g. to play a "speak now" tone. */
        val onStarted: (() -> Unit)? = null,
    )

    private val _level = MutableStateFlow(0f)
    /** Loudness 0..1 of the last 20 ms, for a level meter. */
    val level: StateFlow<Float> = _level.asStateFlow()

    private val _elapsedMs = MutableStateFlow(0L)
    val elapsedMs: StateFlow<Long> = _elapsedMs.asStateFlow()

    private val _recording = MutableStateFlow(false)
    val recording: StateFlow<Boolean> = _recording.asStateFlow()

    @Volatile private var stopWith: Ended? = null

    fun stop() {
        stopWith = Ended.MANUAL
    }

    fun cancel() {
        stopWith = Ended.CANCELLED
    }

    /**
     * Records into [file] until [stop], [cancel], silence (hands-free) or the time limit.
     * Answers the finished note, or null if there is none (cancelled, too short, nobody spoke, failed).
     */
    @SuppressLint("MissingPermission") // callers check RECORD_AUDIO
    suspend fun record(file: File, options: Options = Options()): Result? {
        if (_recording.value) return null
        _recording.value = true
        stopWith = null
        _elapsedMs.value = 0
        _level.value = 0f
        val link = openLinkIfNeeded(options.input)
        try {
            val ended = withContext(Dispatchers.IO) { loop(file, options) }
            val durationMs = _elapsedMs.value
            val keep = ended != Ended.CANCELLED && ended != Ended.NO_SPEECH && ended != Ended.FAILED && durationMs >= MIN_MS
            if (!keep) {
                file.delete()
                log("Voice note discarded (${ended.name.lowercase()}, ${durationMs} ms)")
                return null
            }
            return Result(file, durationMs, ended)
        } finally {
            withContext(Dispatchers.Main) { link?.release() }
            _recording.value = false
            _level.value = 0f
        }
    }

    /** A Bluetooth headset's mic only works with the phone's Bluetooth call link open. */
    private suspend fun openLinkIfNeeded(input: AudioDeviceInfo?): CallAudioLink? {
        if (input == null || input.type !in BLUETOOTH_MICS) return null
        val call = Graph.calls.state.value
        if (call != null && call.phase != com.audiorouter.call.CallPhase.ENDED) return null // the call has it open already
        return withContext(Dispatchers.Main) {
            val link = CallAudioLink(context, log)
            link.enterMode(callMode = true)
            if (!link.request(input)) log("The phone refused the Bluetooth link for the voice note")
            link
        }.also { link ->
            val until = SystemClock.elapsedRealtime() + LINK_WAIT_MS
            while (!link.isActive() && SystemClock.elapsedRealtime() < until) delay(100)
            log(if (link.isActive()) "Bluetooth mic ready for the voice note" else "Bluetooth link not up yet; recording anyway")
        }
    }

    @SuppressLint("MissingPermission")
    private fun loop(file: File, options: Options): Ended {
        val minBytes = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                max(minBytes * 2, FRAME * 8),
            )
        } catch (e: Exception) {
            log("Couldn't open the mic for a voice note: ${e.message}")
            return Ended.FAILED
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            log("Couldn't open the mic for a voice note")
            return Ended.FAILED
        }
        options.input?.let { record.setPreferredDevice(it) }

        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, FRAME * 2 * 4)
        }
        file.parentFile?.mkdirs()
        val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        var muxing = false
        val info = MediaCodec.BufferInfo()
        val pcm = ShortArray(FRAME)
        val floats = FloatArray(FRAME)
        val highPass = Array(Biquad.BUTTERWORTH_4_Q.size) { i -> Biquad().apply { setHighPass(RATE, 150.0, Biquad.BUTTERWORTH_4_Q[i]) } }
        val wind = Graph.sound.current.windFilter
        var samples = 0L
        var heardSpeech = false
        var lastSpeechAt = 0L
        var ended = Ended.MANUAL

        fun drain(endOfStream: Boolean) {
            while (true) {
                val index = encoder.dequeueOutputBuffer(info, if (endOfStream) 10_000 else 0)
                when {
                    index == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!endOfStream) return
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxing = true
                    }
                    index >= 0 -> {
                        val buffer = encoder.getOutputBuffer(index)
                        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (buffer != null && muxing && !config && info.size > 0) muxer.writeSampleData(track, buffer, info)
                        encoder.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }

        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            record.startRecording()
            options.onStarted?.invoke()
            while (true) {
                val requested = stopWith
                if (requested != null) {
                    ended = requested
                    break
                }
                val elapsed = samples * 1000 / RATE
                if (elapsed >= options.maxMs) {
                    ended = Ended.MAX_LENGTH
                    break
                }
                val read = record.read(pcm, 0, FRAME)
                if (read <= 0) {
                    if (read == AudioRecord.ERROR_DEAD_OBJECT) {
                        ended = Ended.FAILED
                        break
                    }
                    continue
                }
                var sum = 0.0
                for (i in 0 until read) {
                    var x = pcm[i].toDouble()
                    if (wind) for (f in highPass) x = f.process(x)
                    floats[i] = x.toFloat()
                }
                options.process?.invoke(floats, read)
                for (i in 0 until read) {
                    val v = floats[i].coerceIn(-32768f, 32767f)
                    pcm[i] = v.toInt().toShort()
                    sum += v * v
                }
                val rms = sqrt(sum / read) / 32768.0
                _level.value = ((20 * log10(rms + 1e-9) + 60) / 60).toFloat().coerceIn(0f, 1f)

                val gate = options.speech
                if (gate != null) {
                    if (gate.isSpeech(floats, read)) {
                        heardSpeech = true
                        lastSpeechAt = elapsed
                    }
                    if (!heardSpeech && elapsed >= options.noSpeechMs) {
                        ended = Ended.NO_SPEECH
                        break
                    }
                    if (heardSpeech && elapsed - lastSpeechAt >= options.endSilenceMs) {
                        ended = Ended.SILENCE
                        break
                    }
                }

                // Feed the encoder.
                var offset = 0
                while (offset < read) {
                    val index = encoder.dequeueInputBuffer(10_000)
                    if (index < 0) {
                        drain(false)
                        continue
                    }
                    val input = encoder.getInputBuffer(index) ?: continue
                    input.clear()
                    input.order(java.nio.ByteOrder.nativeOrder()) // PCM goes in little-endian
                    val n = minOf(read - offset, input.remaining() / 2)
                    for (i in 0 until n) input.putShort(pcm[offset + i])
                    encoder.queueInputBuffer(index, 0, n * 2, samples * 1_000_000 / RATE, 0)
                    samples += n
                    offset += n
                }
                drain(false)
                _elapsedMs.value = samples * 1000 / RATE
            }
            // End of stream.
            val index = encoder.dequeueInputBuffer(10_000)
            if (index >= 0) encoder.queueInputBuffer(index, 0, 0, samples * 1_000_000 / RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drain(true)
        } catch (e: Exception) {
            log("Voice note failed: ${e.message}")
            ended = Ended.FAILED
        } finally {
            runCatching { record.stop() }
            record.release()
            runCatching { encoder.stop() }
            encoder.release()
            if (muxing) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
        _elapsedMs.value = samples * 1000 / RATE
        if (!muxing) return Ended.FAILED
        return ended
    }

    companion object {
        const val RATE = 16_000
        private const val FRAME = 320 // 20 ms
        private const val BITRATE = 32_000
        const val MAX_MS = 5 * 60 * 1000L
        private const val MIN_MS = 600L
        private const val LINK_WAIT_MS = 3_000L
        private val BLUETOOTH_MICS = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, 26 /* TYPE_BLE_HEADSET */)

        /** Peak-ish loudness of a block, for tests and meters. */
        fun peak(samples: ShortArray, n: Int): Int {
            var p = 0
            for (i in 0 until n) p = max(p, abs(samples[i].toInt()))
            return p
        }
    }
}
