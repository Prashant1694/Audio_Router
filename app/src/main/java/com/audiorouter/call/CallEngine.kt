package com.audiorouter.call

import android.content.Context
import android.media.AudioDeviceInfo
import com.audiorouter.audio.AudioEndpoint
import com.audiorouter.audio.fx.CallNoiseReducer
import com.audiorouter.audio.fx.IncomingVoiceProcessor
import com.audiorouter.audio.fx.NoiseProfiles
import com.audiorouter.audio.fx.OutgoingVoiceProcessor
import com.audiorouter.audio.fx.SoundSettings
import com.audiorouter.audio.fx.WindFilter
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.ExternalAudioProcessingFactory
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RTCStats
import org.webrtc.RTCStatsReport
import org.webrtc.audio.JavaAudioDeviceModule
import kotlin.math.roundToInt

/**
 * WebRTC set up for voice calls: one factory per process, with our sound processing plugged
 * into WebRTC's audio pipeline and access to its audio streams so they can be pinned to the
 * chosen mic and output (the same split the Routing Lab proved on the phone).
 */
class CallEngine(context: Context, sound: SoundSettings, private val log: (String) -> Unit) {
    private val appContext = context.applicationContext
    private val incoming = IncomingVoiceProcessor(sound)
    private val outgoing = OutgoingVoiceProcessor(sound)
    private val wind = WindFilter(sound)

    /** Learned noise reduction on your mic. */
    val cleaner = CallNoiseReducer(sound, NoiseProfiles(context.applicationContext))

    /** Records the call (both voices) when both people agree. */
    val recorder = CallRecorder(log).also {
        outgoing.tap = it::onMine
        incoming.tap = it::onTheirs
    }

    private var factory: PeerConnectionFactory? = null
    @Volatile private var adm: JavaAudioDeviceModule? = null
    private var processing: ExternalAudioProcessingFactory? = null
    /** Remembered so a mic chosen before WebRTC is loaded still applies once it is. */
    @Volatile private var preferredInput: AudioDeviceInfo? = null

    /** Called on WebRTC's audio thread when call playback starts, so it can be pinned to the output. */
    @Volatile var onPlayoutStarted: (() -> Unit)? = null

    /** Created on first use (loads WebRTC's native library, so call it off the main thread first). */
    @Synchronized
    fun factory(): PeerConnectionFactory = factory ?: create()

    private fun create(): PeerConnectionFactory {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(appContext).createInitializationOptions(),
        )
        val module = JavaAudioDeviceModule.builder(appContext)
            .setUseLowLatency(true)
            .setAudioBufferCallback { buffer, format, channels, rate, bytes, captureTimeNs ->
                wind.process(buffer, format, channels, rate, bytes)
                cleaner.process(buffer, format, channels, rate, bytes)
                captureTimeNs
            }
            .setAudioTrackStateCallback(object : JavaAudioDeviceModule.AudioTrackStateCallback {
                override fun onWebRtcAudioTrackStart() {
                    onPlayoutStarted?.invoke()
                }

                override fun onWebRtcAudioTrackStop() = Unit
            })
            .setAudioRecordErrorCallback(object : JavaAudioDeviceModule.AudioRecordErrorCallback {
                override fun onWebRtcAudioRecordInitError(message: String?) = log("Mic init error: $message")
                override fun onWebRtcAudioRecordStartError(
                    code: JavaAudioDeviceModule.AudioRecordStartErrorCode?,
                    message: String?,
                ) = log("Mic start error: $message")

                override fun onWebRtcAudioRecordError(message: String?) = log("Mic error: $message")
            })
            .setAudioTrackErrorCallback(object : JavaAudioDeviceModule.AudioTrackErrorCallback {
                override fun onWebRtcAudioTrackInitError(message: String?) = log("Playback init error: $message")
                override fun onWebRtcAudioTrackStartError(
                    code: JavaAudioDeviceModule.AudioTrackStartErrorCode?,
                    message: String?,
                ) = log("Playback start error: $message")

                override fun onWebRtcAudioTrackError(message: String?) = log("Playback error: $message")
            })
            .createAudioDeviceModule()

        val audioProcessing = ExternalAudioProcessingFactory()
        val created = PeerConnectionFactory.builder()
            .setAudioDeviceModule(module)
            .setAudioProcessingFactory(audioProcessing)
            .createPeerConnectionFactory()
        audioProcessing.setRenderPreProcessing(incoming)
        audioProcessing.setCapturePostProcessing(outgoing)

        adm = module
        // After publishing adm: a mic picked meanwhile either sees adm or is read here.
        preferredInput?.let { module.setPreferredInputDevice(it) }
        processing = audioProcessing
        factory = created
        log("WebRTC ready")
        return created
    }

    fun createPeer(iceServers: List<PeerConnection.IceServer>, observer: PeerConnection.Observer): PeerConnection {
        val config = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            // Keep looking for network paths during the call, so a Wi-Fi ↔ mobile data switch can recover.
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            // UDP only for direct paths: lowest latency. The relay can still use TCP/TLS when UDP is blocked.
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.DISABLED
            keyType = PeerConnection.KeyType.ECDSA
            // Keep the jitter buffer short and let it catch up quickly after network hiccups.
            audioJitterBufferFastAccelerate = true
            audioJitterBufferMaxPackets = 50
        }
        return factory().createPeerConnection(config, observer) ?: error("Couldn't create the call connection")
    }

    /** Your microphone, with WebRTC's echo cancelling, noise suppression and gain control on. */
    fun createMic(): Pair<AudioSource, AudioTrack> {
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
        }
        val source = factory().createAudioSource(constraints)
        val track = factory().createAudioTrack("mic", source)
        return source to track
    }

    /** Pins WebRTC's microphone stream to [device] (null = let the phone choose). Works mid-call. */
    fun setPreferredInput(device: AudioDeviceInfo?) {
        preferredInput = device
        cleaner.setMic(device?.let { "in|${it.type}|${AudioEndpoint.addressOf(it)}" })
        val module = adm ?: return
        if (device != null) module.setPreferredInputDevice(device) else clearRecorderDevice(module)
    }

    /**
     * Pins the mic stream again (off, then back on the chosen mic). Some phones only deliver a
     * Bluetooth headset's mic to a stream routed after the Bluetooth call link came up.
     */
    fun repinInput() {
        val device = preferredInput ?: return
        val module = adm ?: return
        clearRecorderDevice(module)
        module.setPreferredInputDevice(device)
    }

    /**
     * JavaAudioDeviceModule.setPreferredInputDevice(null) crashes in this WebRTC build (it logs
     * device.id without a null check). The recorder inside it handles null, so clear it there.
     */
    private fun clearRecorderDevice(module: JavaAudioDeviceModule) {
        val recorder = readField(module, "audioInput") ?: return
        try {
            recorder.javaClass.getDeclaredMethod("setPreferredDevice", AudioDeviceInfo::class.java)
                .apply { isAccessible = true }
                .invoke(recorder, *arrayOf<Any?>(null))
        } catch (e: Exception) {
            log("Couldn't clear WebRTC's mic choice: ${e.message}")
            runCatching { recordStream()?.setPreferredDevice(null) }
        }
    }

    /** WebRTC's call playback stream, while a call is playing. */
    fun playoutTrack(): android.media.AudioTrack? =
        readField(readField(adm, "audioOutput"), "audioTrack") as? android.media.AudioTrack

    /** WebRTC's microphone stream, while a call is recording. */
    fun recordStream(): android.media.AudioRecord? =
        readField(readField(adm, "audioInput"), "audioRecord") as? android.media.AudioRecord

    private fun readField(target: Any?, name: String): Any? {
        var type: Class<*>? = target?.javaClass ?: return null
        while (type != null) {
            try {
                return type.getDeclaredField(name).apply { isAccessible = true }.get(target)
            } catch (_: NoSuchFieldException) {
                type = type.superclass
            } catch (e: Exception) {
                log("Can't reach WebRTC's $name: ${e.message}")
                return null
            }
        }
        return null
    }
}

/** Turns WebRTC's stats into the few numbers worth showing. Keeps counters between reads. */
class QualityMeter {
    private var lost = 0.0
    private var received = 0.0
    private var bufferDelay = 0.0
    private var bufferCount = 0.0

    fun read(report: RTCStatsReport): CallQuality {
        val stats = report.statsMap
        val transport = stats.values.firstOrNull { it.type == "transport" }
        val pair = (transport?.members?.get("selectedCandidatePairId") as? String)?.let { stats[it] }
            ?: stats.values.firstOrNull {
                it.type == "candidate-pair" && it.members["nominated"] == true && it.members["state"] == "succeeded"
            }
        val rtt = number(pair, "currentRoundTripTime")?.let { (it * 1000).roundToInt() }
        val local = (pair?.members?.get("localCandidateId") as? String)?.let { stats[it] }
        val remote = (pair?.members?.get("remoteCandidateId") as? String)?.let { stats[it] }
        val relayed = local?.members?.get("candidateType") == "relay" || remote?.members?.get("candidateType") == "relay"

        val inbound = stats.values.firstOrNull { it.type == "inbound-rtp" && it.members["kind"] == "audio" }
        val nowLost = number(inbound, "packetsLost") ?: lost
        val nowReceived = number(inbound, "packetsReceived") ?: received
        val newLost = (nowLost - lost).coerceAtLeast(0.0)
        val newReceived = (nowReceived - received).coerceAtLeast(0.0)
        val loss = if (newLost + newReceived > 0) 100 * newLost / (newLost + newReceived) else null

        val nowDelay = number(inbound, "jitterBufferDelay") ?: bufferDelay
        val nowCount = number(inbound, "jitterBufferEmittedCount") ?: bufferCount
        val jitterMs = if (nowCount > bufferCount) ((nowDelay - bufferDelay) / (nowCount - bufferCount) * 1000).roundToInt() else null

        lost = nowLost
        received = nowReceived
        bufferDelay = nowDelay
        bufferCount = nowCount
        return CallQuality(rtt, relayed, loss, jitterMs)
    }

    private fun number(stats: RTCStats?, key: String): Double? = (stats?.members?.get(key) as? Number)?.toDouble()
}
