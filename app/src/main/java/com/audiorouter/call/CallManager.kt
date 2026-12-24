package com.audiorouter.call

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.audiorouter.APP_NAME
import com.audiorouter.Graph
import com.audiorouter.data.CallSignaling
import com.audiorouter.data.CallStates
import com.audiorouter.data.CallView
import com.audiorouter.data.Person
import com.audiorouter.data.ServerApi
import com.audiorouter.data.ServerError
import com.audiorouter.lab.LabAudioService
import com.audiorouter.lab.LabPhase
import com.audiorouter.lab.LabState
import com.audiorouter.ride.RidePlan
import com.audiorouter.ui.CallActivity
import java.io.File
import java.io.IOException
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.SessionDescription

/**
 * Runs calls: rings, answers, connects the two phones with WebRTC, routes the audio, recovers
 * from network switches and hangs up. One call at a time. Main thread only, except the entry
 * points called from push messages, which hop to the main thread themselves.
 *
 * Call setup goes through our Cloudflare server (see [CallSignaling]), which also rings the other
 * phone through Firebase Cloud Messaging. The audio goes straight between the phones when the
 * networks allow it, else through the Cloudflare TURN relay.
 */
class CallManager(private val app: Application) {
    private val _log = MutableStateFlow<List<String>>(emptyList()) // first: everything below may log
    val logLines: StateFlow<List<String>> = _log.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** Shared with group calls and rides (one at a time). */
    internal val engine = CallEngine(app, Graph.sound, ::log)
    internal val router = CallAudioRouter(app, Graph.routePrefs, engine, ::log)
    private val ringer = IncomingRinger(app)
    private val ringback = RingbackPlayer()
    private val network = NetworkWatcher(app) { onNetworkChanged() }
    private val disposer = Executors.newSingleThreadExecutor()

    private val _state = MutableStateFlow<CallState?>(null)
    /** The current call, or null. Stays on ENDED for a moment so the screen can say why. */
    val state: StateFlow<CallState?> = _state.asStateFlow()

    /** Where the call's audio goes (mic / sound), with what the phone really used. */
    val route: StateFlow<RouteStatus> get() = router.status

    private var session: Session? = null
    private val seenCalls = ArrayDeque<String>()

    init {
        // While a call rings, the helmet's button answers it.
        scope.launch {
            state.map { it?.ringsHere == true }
                .distinctUntilChanged()
                .collect { Graph.helmet.ringing(it) }
        }
    }

    /** Everything about one call. Only touched on the main thread. */
    private inner class Session(
        val callId: String,
        val peerId: String,
        val peerName: String,
        val direction: CallDirection,
    ) {
        val signaling = CallSignaling(callId, Graph.server, scope, ::log)
        val negotiation = Mutex()
        /** The first state the server sent for this call. */
        val firstView = CompletableDeferred<CallView>()
        /** Outgoing: the call may exist on the server (so the other phone may be ringing). */
        var createAttempted = false
        /** Outgoing: the request creating it has finished, either way. */
        val createDone = CompletableDeferred<Unit>()
        var peer: PeerConnection? = null
        var micSource: AudioSource? = null
        var micTrack: AudioTrack? = null
        val remoteQueue = mutableListOf<IceCandidate>()
        val localQueue = mutableListOf<IceCandidate>()
        var remoteSet = false
        var sendCandidates = false
        var offerRev = 0
        var answerRev = 0
        var lastRestartAt = 0L
        var statsStarted = false
        val meter = QualityMeter()
        val jobs = mutableListOf<Job>()
        var ringTimeout: Job? = null
        var connectTimeout: Job? = null
        var restartLoop: Job? = null
        var giveUp: Job? = null
        /** Riding: the countdown to answering by itself. */
        var autoAnswer: Job? = null
        /** The side channel to the other phone: mute, riding, recording consent. */
        var control: CallControl? = null
        var helloSent = false
        /** Asking to record, or being asked: gives up after a while. */
        var recordAsk: Job? = null
        /** Your recording of this call, while it runs. */
        var recordFile: File? = null
        var recordStartedAt = 0L
        /** Their recording is noted in the chat (once per call). */
        var peerRecordNoted = false
        /** "Use less data", fixed when the call starts. */
        val lowData = Graph.sound.current.lowData
        var ended = false

        init {
            signaling.onView = { onView(this, it) }
            signaling.onCandidate = { onRemoteCandidate(this, it) }
            signaling.onGone = { onGone(this) }
        }

        fun launch(block: suspend CoroutineScope.() -> Unit): Job {
            jobs.removeAll { it.isCompleted }
            return scope.launch(block = block).also { jobs += it }
        }
    }

    // ---------------------------------------------------------------- outgoing

    /** Starts a call to [person]. Returns null on success, else why it couldn't start. */
    fun startOutgoing(person: Person): String? {
        if (session != null) return "You're already on a call."
        if (Graph.rooms.active) return "You're in a group ${Graph.rooms.kindName}. Leave it first."
        if (!Graph.callingReady) return "Calling isn't set up in this build of the app."
        if (Graph.account.uid == null) return "You're not signed in."

        val s = Session(CallSignaling.newCallId(), person.uid, person.name, CallDirection.OUTGOING)
        rememberCall(s.callId)
        session = s
        _state.value = CallState(s.callId, person.uid, person.name, CallDirection.OUTGOING, CallPhase.RINGING, lowData = s.lowData)
        if (!CallService.start(app)) {
            session = null
            _state.value = null
            return "Android didn't let the call start. Try again with the app open."
        }
        log("Calling ${person.name}")
        network.start()
        // Armed first, so the call can't hang on "Calling…" whatever the network does.
        s.ringTimeout = s.launch {
            delay(OUTGOING_RING_MS)
            noAnswer(s)
        }
        s.launch {
            stopLabTest()
            if (s.ended) return@launch
            router.start()
            ringback.start(router)
            watchRoute(s)
            placeCall(s)
        }
        return null
    }

    private suspend fun placeCall(s: Session) {
        try {
            val pc = createPeer(s)
            val offer = s.negotiation.withLock {
                val created = pc.createOfferAwait()
                val tuned = SessionDescription(created.type, Sdp.tuneOpus(created.description, s.lowData))
                pc.setLocalAwait(tuned)
                s.offerRev = 1
                tuned
            }

            // Finish creating the call even if the caller hangs up meanwhile, so the hang-up can
            // then cancel it and stop the other phone ringing.
            s.createAttempted = true
            val ring = try {
                withContext(NonCancellable) { createCall(s, offer.description) }
            } finally {
                s.createDone.complete(Unit)
            }
            if (s.ended) return
            when (ring) {
                ServerApi.RingResult.Sent -> {
                    log("Ring sent to ${s.peerName}'s phone")
                    s.signaling.connect()
                    flushLocal(s)
                }
                ServerApi.RingResult.Unreachable -> {
                    log("${s.peerName}'s phone isn't registered for calls")
                    finish(s, "${s.peerName} can't get calls right now. They need to open the app once, with internet.")
                }
                is ServerApi.RingResult.Failed -> {
                    log("Couldn't ring ${s.peerName}'s phone: ${ring.reason}")
                    finish(s, "Couldn't ring ${s.peerName}'s phone: ${ringProblem(ring.reason)}")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("Couldn't start the call: ${e.message}")
            if (!s.ended) {
                finish(s, "Couldn't start the call: ${friendly(e)}")
                stopRinging(s, "cancel")
            }
        }
    }

    /** Creates the call on the server, retrying through network trouble (safe: same call id). */
    private suspend fun createCall(s: Session, sdp: String): ServerApi.RingResult {
        var attempt = 0
        while (true) {
            try {
                return Graph.server.createCall(s.callId, s.peerId, sdp)
            } catch (e: ServerError) {
                if (!e.retryable || attempt >= CREATE_RETRIES || s.ended) throw e
            } catch (e: IOException) {
                if (attempt >= CREATE_RETRIES || s.ended) throw e
            }
            attempt++
            log("Couldn't reach the server; trying again")
            delay(1_000L * attempt)
        }
    }

    private fun noAnswer(s: Session) {
        if (s.ended || phaseOf(s) != CallPhase.RINGING) return
        finish(s, "No answer")
        stopRinging(s, "missed")
    }

    /** Outgoing call not answered: makes sure the other phone stops ringing ([type]: cancel or missed). */
    private fun stopRinging(s: Session, type: String): Job? {
        if (!s.createAttempted) return null
        return scope.launch {
            withTimeoutOrNull(CREATE_WAIT_MS) { s.createDone.await() }
            CallSignaling.finish(Graph.server, s.callId, type, ::log)
        }
    }

    // ---------------------------------------------------------------- incoming

    /** A "ring" push arrived (any thread). */
    fun onIncomingCall(callId: String, callerId: String, callerName: String, sentAtMs: Long?) {
        scope.launch { handleIncoming(callId, callerId, callerName.ifBlank { "Someone" }, sentAtMs) }
    }

    /** A "cancel" push arrived (any thread): the caller gave up before you answered. */
    fun onCallCancelled(callId: String, callerId: String, callerName: String) {
        scope.launch {
            val s = session
            if (s != null && s.callId == callId) {
                if (s.direction == CallDirection.INCOMING && phaseOf(s) == CallPhase.RINGING) missed(s, mark = false)
                return@launch
            }
            // The ring never arrived (or arrived late): still tell the user someone called.
            if (rememberCall(callId) && callerName.isNotBlank()) {
                CallNotifications.showMissed(app, callerName, callerId, callId)
                Graph.chats.logCall(callerId, outgoing = false, outcome = "missed", durationMs = null)
            }
        }
    }

    private suspend fun handleIncoming(callId: String, callerId: String, callerName: String, sentAtMs: Long?) {
        if (!Graph.callingReady) return
        val me = Graph.account.uid ?: run {
            log("Ignored a call: not signed in")
            return
        }
        if (callerId == me || !rememberCall(callId)) return
        val age = sentAtMs?.let { System.currentTimeMillis() - it }
        if (age != null && age > STALE_CALL_MS) {
            log("Ignored an old call from $callerName (${age / 1000} s ago)")
            return
        }
        if (session != null || Graph.rooms.active) {
            busy(callId, callerId, callerName)
            return
        }
        // Riding: it may be answered by itself, or not ring at all.
        val plan = withTimeoutOrNull(RIDE_PLAN_TIMEOUT_MS) { Graph.ride.planFor(callerId, callerName) } ?: RidePlan.Ring
        if (session != null) {
            busy(callId, callerId, callerName)
            return
        }
        if (plan is RidePlan.Decline) {
            log("$callerName called while you ride: sent them your riding message")
            CallNotifications.showMissed(app, callerName, callerId, callId)
            Graph.chats.logCall(callerId, outgoing = false, outcome = "missed", durationMs = null)
            Graph.chats.sendAuto(callerId, plan.reply)
            plan.text?.let { Graph.speaker.say(it) }
            scope.launch { CallSignaling.finish(Graph.server, callId, "decline", ::log) }
            return
        }

        val s = Session(callId, callerId, callerName, CallDirection.INCOMING)
        session = s
        _state.value = CallState(callId, callerId, callerName, CallDirection.INCOMING, CallPhase.RINGING, lowData = s.lowData)
        if (!CallService.start(app)) {
            log("Android didn't let the call ring (the app was in the background)")
            session = null
            _state.value = null
            forgetCall(callId)
            return
        }
        log("Incoming call from $callerName")
        network.start()
        when (plan) {
            is RidePlan.AutoAnswer -> startAutoAnswer(s, plan)
            is RidePlan.RingAndSay -> ringAndSay(s, plan.text)
            else -> ringer.start()
        }
        s.ringTimeout = s.launch {
            delay(INCOMING_RING_MS)
            if (phaseOf(s) == CallPhase.RINGING) missed(s, mark = true)
        }
        // Follows the call (the caller may hang up) and tells the caller's phone this one is ringing.
        s.signaling.connect()
        // Warm up while it rings, so answering connects faster.
        s.launch {
            runCatching { Graph.server.iceServers() }
            withContext(Dispatchers.Default) { runCatching { engine.factory() } }
        }
    }

    /** The caller gets "busy" while you're on another call; you get a missed call. */
    private fun busy(callId: String, callerId: String, callerName: String) {
        log("$callerName called during another call: told them you're busy")
        CallNotifications.showMissed(app, callerName, callerId, callId)
        Graph.chats.logCall(callerId, outgoing = false, outcome = "missed", durationMs = null)
        scope.launch { CallSignaling.finish(Graph.server, callId, "busy", ::log) }
    }

    /** Riding: rings, and says who's calling between rings. */
    private fun ringAndSay(s: Session, text: String) {
        s.launch {
            while (!s.ended && phaseOf(s) == CallPhase.RINGING && s.autoAnswer == null) {
                ringer.stop()
                Graph.speaker.sayAndWait(text, urgent = true)
                if (s.ended || phaseOf(s) != CallPhase.RINGING) break
                ringer.start()
                delay(ANNOUNCE_EVERY_MS)
            }
        }
    }

    /** Riding, a favourite calling: says who it is, counts down on the call screen, then answers. */
    private fun startAutoAnswer(s: Session, plan: RidePlan.AutoAnswer) {
        val at = SystemClock.elapsedRealtime() + plan.delayMs
        update(s) { it.copy(autoAnswerAt = at) }
        log("Riding: answering by itself in ${plan.delayMs / 1000} s")
        s.autoAnswer = s.launch {
            plan.text?.let { Graph.speaker.sayAndWait(it, urgent = true) }
            val wait = at - SystemClock.elapsedRealtime()
            if (wait > 0) delay(wait)
            s.autoAnswer = null
            if (s.ended || phaseOf(s) != CallPhase.RINGING) return@launch
            if (canAnswerHandsFree()) {
                log("Answered by itself (riding)")
                accept()
            } else {
                log("Couldn't answer by itself: Android doesn't allow the mic in the background yet")
                update(s) { it.copy(autoAnswerAt = null, notice = "Couldn't answer by itself. Open $APP_NAME once during a ride to allow it.") }
                ringer.start()
            }
        }
    }

    /** Stops answering by itself: the phone rings as usual. */
    fun cancelAutoAnswer() {
        val s = session ?: return
        val job = s.autoAnswer ?: return
        job.cancel()
        s.autoAnswer = null
        update(s) { it.copy(autoAnswerAt = null) }
        if (phaseOf(s) == CallPhase.RINGING) ringer.start()
        log("Answering by itself cancelled")
    }

    /** The mic works for a call answered now: the call screen is showing, or ride mode holds the background mic. */
    private fun canAnswerHandsFree(): Boolean =
        ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            (CallActivity.showing || Graph.ride.state.value.micReady)

    /** Answers the ringing call. Call from a visible screen (Android only allows the mic from there), or with ride mode's background mic. */
    fun accept() {
        val s = session ?: return
        if (s.direction != CallDirection.INCOMING || phaseOf(s) != CallPhase.RINGING) return
        ringer.stop()
        s.ringTimeout?.cancel()
        s.autoAnswer?.cancel()
        s.autoAnswer = null
        Graph.speaker.stopAll()
        update(s) { it.copy(phase = CallPhase.CONNECTING, autoAnswerAt = null) }
        log("Answering")
        // Again from the visible screen: lets Android 11–12 keep the mic on with the screen off.
        CallService.start(app)
        s.launch {
            try {
                stopLabTest()
                if (s.ended) return@launch
                router.start()
                watchRoute(s)

                val view = s.signaling.latest
                    ?: withTimeoutOrNull(ANSWER_WAIT_MS) { s.firstView.await() }
                    ?: Graph.server.getCall(s.callId)
                if (view == null || view.state != CallStates.RINGING) {
                    missed(s, mark = false) // the caller hung up just before
                    return@launch
                }
                val offer = view.offerSdp ?: error("the call has no offer")
                val pc = createPeer(s)
                val answer = s.negotiation.withLock {
                    pc.setRemoteAwait(SessionDescription(SessionDescription.Type.OFFER, remoteSdp(s, offer)))
                    s.offerRev = view.offerRev
                    s.remoteSet = true
                    flushRemote(s)
                    val created = pc.createAnswerAwait()
                    val tuned = SessionDescription(created.type, Sdp.tuneOpus(created.description, s.lowData))
                    pc.setLocalAwait(tuned)
                    s.answerRev = view.offerRev
                    tuned
                }
                when (s.signaling.accept(answer.description, view.offerRev)) {
                    CallSignaling.AcceptResult.Accepted -> {
                        if (s.ended) return@launch
                        flushLocal(s)
                        startConnectTimeout(s)
                    }
                    CallSignaling.AcceptResult.TooLate -> missed(s, mark = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Couldn't answer: ${e.message}")
                endCall(s, "Couldn't answer: ${friendly(e)}")
            }
        }
    }

    /** The helmet's button while it rings: answers if Android allows the mic right now, else says how. */
    fun answerFromButton() {
        val s = session ?: return
        if (s.direction != CallDirection.INCOMING || phaseOf(s) != CallPhase.RINGING) return
        if (canAnswerHandsFree()) {
            log("Answered with the helmet's button")
            accept()
        } else {
            log("Couldn't answer with the helmet's button: Android doesn't allow the mic in the background")
            update(s) { it.copy(notice = "To answer with the helmet's button, start ride mode from the app.") }
        }
    }

    /** Rejects the ringing call. Returns the job that tells the caller, so a receiver can wait for it. */
    fun decline(): Job? {
        val s = session ?: return null
        if (s.direction != CallDirection.INCOMING || phaseOf(s) != CallPhase.RINGING) return null
        finish(s, "Declined")
        return scope.launch { CallSignaling.finish(Graph.server, s.callId, "decline", ::log) }
    }

    private fun missed(s: Session, mark: Boolean) {
        if (s.ended) return
        CallNotifications.showMissed(app, s.peerName, s.peerId, s.callId)
        finish(s, "Missed call")
        if (mark) scope.launch { CallSignaling.finish(Graph.server, s.callId, "missed", ::log) }
    }

    // ---------------------------------------------------------------- during the call

    /** Ends, cancels or declines the current call. Returns the job that tells the other phone. */
    fun hangUp(): Job? {
        val s = session ?: return null
        val phase = phaseOf(s)
        return when {
            s.direction == CallDirection.INCOMING && phase == CallPhase.RINGING -> decline()
            s.direction == CallDirection.OUTGOING && phase == CallPhase.RINGING -> {
                finish(s, "Cancelled")
                stopRinging(s, "cancel")
            }
            else -> endCall(s, "Call ended")
        }
    }

    fun setMuted(muted: Boolean) {
        val s = session ?: return
        s.micTrack?.setEnabled(!muted)
        engine.recorder.micMuted = muted
        update(s) { it.copy(muted = muted) }
        s.control?.send(CallControl.mute(muted))
        log(if (muted) "Mic muted" else "Mic unmuted")
    }

    fun chooseInput(key: String) = router.chooseInput(key)

    fun chooseOutput(key: String) = router.chooseOutput(key)

    /** What a call would use right now (for the home and incoming-call screens). */
    fun routePreview() = router.preview()

    /** Cleans up and tells the other phone the call is over. The job completes once the server has it. */
    private fun endCall(s: Session, reason: String): Job {
        finish(s, reason)
        return scope.launch { CallSignaling.finish(Graph.server, s.callId, "end", ::log) }
    }

    // ---------------------------------------------------------------- WebRTC

    private suspend fun createPeer(s: Session): PeerConnection {
        val ice = Graph.server.iceServers()
        withContext(Dispatchers.Default) { engine.factory() } // first call loads WebRTC: keep it off the main thread
        currentCoroutineContext().ensureActive()
        if (s.ended) throw CancellationException("call ended")
        log("Network helpers: ${ice.joinToString { it.urls.firstOrNull().orEmpty() }}")
        val pc = engine.createPeer(ice, observer(s))
        s.peer = pc
        // Before the offer/answer, so the side channel is part of it.
        s.control = CallControl(pc, onMessage = { onControl(s, it) }, onOpen = { onControlOpen(s) })
        val (source, track) = engine.createMic()
        s.micSource = source
        s.micTrack = track
        val muted = _state.value?.muted == true
        track.setEnabled(!muted)
        engine.recorder.micMuted = muted
        pc.addTrack(track, listOf("audio-router"))
        return pc
    }

    /** The other phone's offer/answer as WebRTC should read it: with "Use less data", it caps what this phone sends. */
    private fun remoteSdp(s: Session, sdp: String): String = if (s.lowData) Sdp.limitSending(sdp) else sdp

    private fun observer(s: Session) = object : PeerConnection.Observer {
        override fun onSignalingChange(newState: PeerConnection.SignalingState?) = Unit

        override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
            log("Network path: ${newState?.name?.lowercase()}")
        }

        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit

        override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) = Unit

        override fun onIceCandidate(candidate: IceCandidate?) {
            if (candidate != null) scope.launch { onLocalCandidate(s, candidate) }
        }

        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit

        override fun onAddStream(stream: MediaStream?) = Unit

        override fun onRemoveStream(stream: MediaStream?) = Unit

        override fun onDataChannel(channel: DataChannel?) = Unit

        // Negotiation is driven explicitly (offer by the caller, answer by the callee).
        override fun onRenegotiationNeeded() = Unit

        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
            if (newState != null) scope.launch { onConnection(s, newState) }
        }
    }

    private fun onConnection(s: Session, connection: PeerConnection.PeerConnectionState) {
        if (s.ended || session !== s) return
        log("Connection: ${connection.name.lowercase()}")
        when (connection) {
            PeerConnection.PeerConnectionState.CONNECTED -> {
                s.connectTimeout?.cancel()
                s.restartLoop?.cancel()
                s.restartLoop = null
                s.giveUp?.cancel()
                s.giveUp = null
                ringback.stop(router)
                update(s) {
                    it.copy(
                        phase = CallPhase.ACTIVE,
                        connectedAt = it.connectedAt ?: SystemClock.elapsedRealtime(),
                        peerRinging = false,
                        notice = null,
                    )
                }
                startStats(s)
            }
            PeerConnection.PeerConnectionState.DISCONNECTED, PeerConnection.PeerConnectionState.FAILED -> {
                if (phaseOf(s) == CallPhase.ACTIVE) update(s) { it.copy(phase = CallPhase.RECONNECTING) }
                val failed = connection == PeerConnection.PeerConnectionState.FAILED
                if (s.restartLoop?.isActive != true) {
                    // The caller renews the network path; the callee answers the new offer.
                    s.restartLoop = s.launch {
                        delay(if (failed) 0 else RESTART_DELAY_MS)
                        while (isActive) {
                            restartIce(s)
                            delay(RESTART_RETRY_MS)
                        }
                    }
                }
                if (_state.value?.connectedAt != null && s.giveUp?.isActive != true) {
                    s.giveUp = s.launch {
                        delay(RECONNECT_GIVE_UP_MS)
                        endCall(s, "Connection lost")
                    }
                }
            }
            else -> Unit
        }
    }

    private fun startConnectTimeout(s: Session) {
        s.connectTimeout?.cancel()
        s.connectTimeout = s.launch {
            delay(CONNECT_TIMEOUT_MS)
            if (phaseOf(s) == CallPhase.CONNECTING) {
                log("Gave up connecting after ${CONNECT_TIMEOUT_MS / 1000} s")
                endCall(s, "Couldn't connect the audio. Check both phones' internet and try again.")
            }
        }
    }

    /** The phone switched networks (e.g. Wi-Fi ↔ mobile data) during a call. */
    private fun onNetworkChanged() {
        val s = session ?: return
        if (s.ended) return
        log("Network changed: reconnecting")
        Graph.server.dropConnections()
        s.signaling.reconnectNow()
        // The old network path is probably gone: the caller renews it now instead of waiting for WebRTC to notice.
        if (s.direction == CallDirection.OUTGOING && s.remoteSet) {
            s.lastRestartAt = 0L
            restartIce(s)
        }
    }

    /** Caller only: new ICE credentials and a fresh offer, e.g. after switching Wi-Fi ↔ mobile data. */
    private fun restartIce(s: Session) {
        if (s.ended || s.direction != CallDirection.OUTGOING || !s.remoteSet) return
        val now = SystemClock.elapsedRealtime()
        if (s.lastRestartAt != 0L && now - s.lastRestartAt < RESTART_MIN_GAP_MS) return
        s.lastRestartAt = now
        val pc = s.peer ?: return
        log("Reconnecting: looking for a new network path")
        s.launch {
            try {
                s.negotiation.withLock {
                    pc.restartIce()
                    val created = pc.createOfferAwait()
                    val tuned = SessionDescription(created.type, Sdp.tuneOpus(created.description, s.lowData))
                    pc.setLocalAwait(tuned)
                    s.offerRev += 1
                    s.signaling.sendOffer(tuned.description, s.offerRev)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Reconnect attempt failed: ${e.message}")
            }
        }
    }

    /** Callee: the caller sent a new offer (network path renewal). */
    private fun applyOffer(s: Session, view: CallView) {
        val sdp = view.offerSdp ?: return
        val rev = view.offerRev
        if (rev <= s.offerRev || s.peer == null) return
        s.launch {
            try {
                s.negotiation.withLock {
                    val pc = s.peer
                    if (rev <= s.offerRev || pc == null) return@withLock
                    pc.setRemoteAwait(SessionDescription(SessionDescription.Type.OFFER, remoteSdp(s, sdp)))
                    s.offerRev = rev
                    val created = pc.createAnswerAwait()
                    val tuned = SessionDescription(created.type, Sdp.tuneOpus(created.description, s.lowData))
                    pc.setLocalAwait(tuned)
                    s.answerRev = rev
                    s.signaling.sendAnswer(tuned.description, rev)
                    log("Reconnecting: answered the new network path")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Couldn't answer the reconnect: ${e.message}")
            }
        }
    }

    /** Caller: the callee's answer (first one, or for a network path renewal). */
    private fun applyAnswer(s: Session, view: CallView) {
        val sdp = view.answerSdp ?: return
        val rev = view.answerRev
        if (rev <= s.answerRev) return
        s.launch {
            try {
                s.negotiation.withLock {
                    val pc = s.peer
                    // Only the answer to our latest offer fits; older ones are skipped.
                    if (rev <= s.answerRev || rev != s.offerRev || pc == null) return@withLock
                    pc.setRemoteAwait(SessionDescription(SessionDescription.Type.ANSWER, remoteSdp(s, sdp)))
                    s.answerRev = rev
                    if (!s.remoteSet) {
                        s.remoteSet = true
                        flushRemote(s)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Couldn't use the answer: ${e.message}")
                if (!s.remoteSet) endCall(s, "Couldn't connect: ${friendly(e)}")
            }
        }
    }

    private fun onLocalCandidate(s: Session, candidate: IceCandidate) {
        if (s.ended) return
        if (s.sendCandidates) s.signaling.sendCandidate(candidate) else s.localQueue += candidate
    }

    private fun flushLocal(s: Session) {
        s.sendCandidates = true
        s.localQueue.forEach { s.signaling.sendCandidate(it) }
        s.localQueue.clear()
    }

    private fun onRemoteCandidate(s: Session, candidate: IceCandidate) {
        if (s.ended) return
        if (!s.remoteSet) {
            s.remoteQueue += candidate
            return
        }
        // After any offer/answer in progress: a candidate for a renewed network path must follow it.
        s.launch {
            s.negotiation.withLock {
                if (!s.ended) s.peer?.addIceCandidate(candidate)
            }
        }
    }

    /** Call with [Session.negotiation] held, right after the remote description is set. */
    private fun flushRemote(s: Session) {
        val pc = s.peer ?: return
        s.remoteQueue.forEach { pc.addIceCandidate(it) }
        s.remoteQueue.clear()
    }

    // ---------------------------------------------------------------- updates from the server

    private fun onView(s: Session, view: CallView) {
        if (s.ended || session !== s) return
        s.firstView.complete(view)
        when (view.state) {
            CallStates.RINGING -> if (
                s.direction == CallDirection.OUTGOING && view.delivered &&
                phaseOf(s) == CallPhase.RINGING && _state.value?.peerRinging != true
            ) {
                log("${s.peerName}'s phone is ringing")
                update(s) { it.copy(peerRinging = true) }
            }
            CallStates.ACCEPTED -> if (s.direction == CallDirection.OUTGOING) {
                if (phaseOf(s) == CallPhase.RINGING) {
                    log("${s.peerName} answered")
                    s.ringTimeout?.cancel()
                    ringback.stop(router)
                    update(s) { it.copy(phase = CallPhase.CONNECTING, peerRinging = false, notice = null) }
                    startConnectTimeout(s)
                }
                applyAnswer(s, view)
            } else if (phaseOf(s) != CallPhase.RINGING) {
                applyOffer(s, view)
            }
            CallStates.DECLINED -> finish(s, "${s.peerName} declined")
            CallStates.BUSY -> finish(s, "${s.peerName} is on another call")
            CallStates.MISSED, CallStates.CANCELLED ->
                if (s.direction == CallDirection.INCOMING) missed(s, mark = false) else finish(s, "No answer")
            CallStates.ENDED -> finish(s, if (view.endedBy == s.peerId) "${s.peerName} hung up" else "Call ended")
        }
    }

    /** The server no longer has the call (or won't show it to us). */
    private fun onGone(s: Session) {
        if (s.ended || session !== s) return
        if (s.direction == CallDirection.INCOMING && phaseOf(s) == CallPhase.RINGING) {
            missed(s, mark = false)
        } else {
            finish(s, "Call ended")
        }
    }

    // ---------------------------------------------------------------- background work

    private fun watchRoute(s: Session) {
        s.launch {
            while (isActive) {
                router.refreshActual()
                val route = router.status.value
                // Noise reduction stands aside on the loudspeaker, where echo cancelling needs the raw sound.
                engine.cleaner.speakerphone = (route.actualOutput ?: route.output)?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                val learned = engine.cleaner.hasProfile()
                if (_state.value?.noiseLearned != learned) update(s) { it.copy(noiseLearned = learned) }
                delay(1000)
            }
        }
    }

    private fun startStats(s: Session) {
        if (s.statsStarted) return
        s.statsStarted = true
        s.launch {
            while (isActive) {
                s.peer?.getStats { report ->
                    val quality = s.meter.read(report) // on WebRTC's thread; the meter lives there
                    scope.launch { if (!s.ended) update(s) { it.copy(quality = quality) } }
                }
                delay(STATS_INTERVAL_MS)
            }
        }
    }

    /** Releases everything the call holds. Safe to call more than once. */
    private fun finish(s: Session, reason: String) {
        if (s.ended) return
        s.ended = true
        log("Call ended: $reason")
        s.jobs.forEach { it.cancel() }
        s.signaling.close()
        if (s.recordFile != null) stopMyRecording(s, "the call ended")
        s.control?.close()
        s.control = null
        if (session === s) {
            session = null
            network.stop()
        }
        ringer.stop()
        ringback.stop(router)
        router.stop()

        val pc = s.peer
        val track = s.micTrack
        val source = s.micSource
        s.peer = null
        s.micTrack = null
        s.micSource = null
        if (pc != null || track != null || source != null) {
            // Order matters: the connection first, then the mic track, then its source.
            disposer.execute {
                runCatching { pc?.dispose() }
                runCatching { track?.dispose() }
                runCatching { source?.dispose() }
            }
        }

        val connectedAt = _state.value?.takeIf { it.callId == s.callId }?.connectedAt
        val outcome = outcomeOf(s, reason, connected = connectedAt != null)
        connectedAt?.let { Graph.ride.onCallEnded(s.peerName, SystemClock.elapsedRealtime() - it) }
        Graph.chats.logCall(
            s.peerId,
            outgoing = s.direction == CallDirection.OUTGOING,
            outcome = outcome,
            durationMs = connectedAt?.let { SystemClock.elapsedRealtime() - it },
        )
        // Not answered: offer a voice message instead (messages wait on the server until they open the app).
        val voicemail = s.direction == CallDirection.OUTGOING && connectedAt == null && canMessage(s.peerId) &&
            (outcome in VOICEMAIL_OUTCOMES || reason.startsWith("${s.peerName} can't get calls"))
        _state.update {
            if (it?.callId == s.callId) {
                it.copy(
                    phase = CallPhase.ENDED,
                    endReason = reason,
                    quality = null,
                    autoAnswerAt = null,
                    recording = RecordState.NONE,
                    recordingSince = null,
                    noiseLearning = false,
                    offerVoicemail = voicemail,
                )
            } else {
                it
            }
        }
        scope.launch {
            delay(if (voicemail) VOICEMAIL_LINGER_MS else ENDED_LINGER_MS)
            _state.update { if (it?.callId == s.callId) null else it }
        }
    }

    /** Closes the "call ended" screen now (e.g. after choosing to leave a voice message). */
    fun dismissEnded() {
        _state.update { if (it?.phase == CallPhase.ENDED) null else it }
    }

    private fun canMessage(peer: String): Boolean =
        Graph.chats.summaries.value?.firstOrNull { it.contact.uid == peer }?.contact?.let { it.key != null && !it.removed } == true

    // ---------------------------------------------------------------- the side channel

    private fun onControlOpen(s: Session) {
        if (s.ended || session !== s || s.helloSent) return
        s.helloSent = true
        val muted = _state.value?.muted == true
        s.control?.send(CallControl.hi(muted = muted, riding = Graph.ride.state.value.active))
        // Keeps them up to date when ride mode starts or stops mid-call.
        s.launch {
            Graph.ride.state.map { it.active }.distinctUntilChanged().drop(1).collect { s.control?.send(CallControl.riding(it)) }
        }
    }

    private fun onControl(s: Session, msg: JSONObject) {
        if (s.ended || session !== s) return
        when (msg.optString("t")) {
            "hi" -> {
                if (_state.value?.peerControls != true) log("${s.peerName}'s app talks over the call's side channel (v${msg.optInt("v")})")
                update(s) { it.copy(peerControls = true, peerMuted = msg.optBoolean("muted"), peerRiding = msg.optBoolean("riding")) }
            }
            "mute" -> update(s) { it.copy(peerMuted = msg.optBoolean("on")) }
            "riding" -> update(s) { it.copy(peerRiding = msg.optBoolean("on")) }
            "rec" -> onRecordMessage(s, msg.optString("a"))
        }
    }

    // ---------------------------------------------------------------- recording (only if both agree)

    /** Asks the other person to agree to recording the call. Returns why it can't, or null. */
    fun requestRecording(): String? {
        val s = session ?: return "There's no call to record."
        val st = _state.value ?: return "There's no call to record."
        if (st.phase != CallPhase.ACTIVE && st.phase != CallPhase.RECONNECTING) return "Recording can start once the call is connected."
        if (!st.peerControls) return "${s.peerName}'s app is too old to agree to recording. Ask them to update it."
        if (st.recording != RecordState.NONE) return null
        if (s.control?.send(CallControl.rec("ask")) != true) return "Couldn't reach ${s.peerName}'s phone. Try again."
        log("Asked ${s.peerName} to agree to recording")
        update(s) { it.copy(recording = RecordState.ASKING, notice = null) }
        s.recordAsk?.cancel()
        s.recordAsk = s.launch {
            delay(RECORD_ASK_MS)
            if (_state.value?.recording == RecordState.ASKING) {
                s.control?.send(CallControl.rec("stop"))
                update(s) { it.copy(recording = RecordState.NONE, notice = "${s.peerName} didn't answer, so the call isn't being recorded.") }
                log("No answer about recording")
            }
        }
        return null
    }

    /** Your answer when they asked to record. */
    fun answerRecording(allow: Boolean) {
        val s = session ?: return
        if (_state.value?.recording != RecordState.ASKED) return
        s.recordAsk?.cancel()
        s.control?.send(CallControl.rec(if (allow) "yes" else "no"))
        if (allow) {
            log("You agreed to ${s.peerName} recording the call")
            update(s) { it.copy(recording = RecordState.PEER_RECORDING, recordingSince = SystemClock.elapsedRealtime()) }
        } else {
            log("You said no to recording")
            update(s) { it.copy(recording = RecordState.NONE) }
        }
    }

    /** Stops the recording (yours, or asks them to stop theirs), or takes back your request. */
    fun stopRecording() {
        val s = session ?: return
        when (_state.value?.recording) {
            RecordState.RECORDING -> stopMyRecording(s, "you stopped it")
            RecordState.PEER_RECORDING, RecordState.ASKING -> Unit
            else -> return
        }
        s.recordAsk?.cancel()
        s.control?.send(CallControl.rec("stop"))
        update(s) { it.copy(recording = RecordState.NONE, recordingSince = null) }
    }

    private fun onRecordMessage(s: Session, action: String) {
        val now = _state.value?.recording ?: return
        when (action) {
            "ask" -> when (now) {
                RecordState.NONE -> {
                    log("${s.peerName} asks to record the call")
                    update(s) { it.copy(recording = RecordState.ASKED) }
                    s.recordAsk?.cancel()
                    // They give up after RECORD_ASK_MS and say so; this is in case that never arrives.
                    s.recordAsk = s.launch {
                        delay(RECORD_ASK_MS + 5_000)
                        if (_state.value?.recording == RecordState.ASKED) update(s) { it.copy(recording = RecordState.NONE) }
                    }
                }
                // You asked too, or you're recording already: they get their copy as well.
                RecordState.ASKING, RecordState.RECORDING -> s.control?.send(CallControl.rec("yes"))
                RecordState.ASKED, RecordState.PEER_RECORDING -> Unit
            }
            "yes" -> if (now == RecordState.ASKING) startMyRecording(s)
            "no" -> if (now == RecordState.ASKING) {
                s.recordAsk?.cancel()
                log("${s.peerName} said no to recording")
                update(s) { it.copy(recording = RecordState.NONE, notice = "${s.peerName} didn't agree to recording the call.") }
            }
            "on" -> {
                if (now == RecordState.NONE || now == RecordState.ASKED) {
                    s.recordAsk?.cancel()
                    update(s) { it.copy(recording = RecordState.PEER_RECORDING, recordingSince = SystemClock.elapsedRealtime()) }
                }
                if (!s.peerRecordNoted) {
                    s.peerRecordNoted = true
                    log("${s.peerName} is recording the call")
                    Graph.chats.note(s.peerId, "${s.peerName} recorded this call, with your OK.")
                }
            }
            "stop" -> {
                s.recordAsk?.cancel()
                when (now) {
                    RecordState.RECORDING -> {
                        stopMyRecording(s, "${s.peerName} stopped it")
                        update(s) { it.copy(recording = RecordState.NONE, recordingSince = null, notice = "${s.peerName} stopped the recording.") }
                    }
                    RecordState.NONE -> Unit
                    else -> update(s) { it.copy(recording = RecordState.NONE, recordingSince = null) }
                }
            }
        }
    }

    private fun startMyRecording(s: Session) {
        s.recordAsk?.cancel()
        val file = Recordings.newFile(app)
        if (!engine.recorder.start(file)) {
            s.control?.send(CallControl.rec("stop"))
            update(s) { it.copy(recording = RecordState.NONE, notice = "Couldn't start recording on this phone.") }
            return
        }
        s.recordFile = file
        s.recordStartedAt = System.currentTimeMillis()
        s.control?.send(CallControl.rec("on"))
        update(s) { it.copy(recording = RecordState.RECORDING, recordingSince = SystemClock.elapsedRealtime(), notice = null) }
        log("Recording the call (${s.peerName} agreed)")
    }

    /** Stops your recording and keeps it, with a note in the chat. Finishes even if the call ends meanwhile. */
    private fun stopMyRecording(s: Session, why: String) {
        val file = s.recordFile ?: return
        s.recordFile = null
        val startedAt = s.recordStartedAt
        log("Recording stopped: $why")
        scope.launch {
            val durationMs = engine.recorder.stop()
            if (durationMs == null || durationMs < MIN_RECORDING_MS) {
                withContext(Dispatchers.IO) { file.delete() }
                log("Nothing worth keeping was recorded")
                return@launch
            }
            withContext(Dispatchers.IO) { Recordings.save(Recording(file, s.peerId, s.peerName, startedAt, durationMs)) }
            Graph.chats.note(s.peerId, "You recorded this call (${clock(durationMs)}). It's in Settings, Recordings.")
            log("Recording saved (${clock(durationMs)})")
        }
    }

    // ---------------------------------------------------------------- noise reduction

    /** Listens to the noise around you for 3 s (stay quiet) and keeps it for this mic. Turns noise reduction on. */
    fun learnNoise() {
        val s = session ?: return
        if (phaseOf(s) !in LIVE_PHASES) return
        if (!Graph.sound.current.noiseReduction) Graph.sound.update { it.copy(noiseReduction = true) }
        engine.cleaner.onLearned = {
            scope.launch {
                log("Learned the noise around you")
                update(s) { it.copy(noiseLearning = false, noiseLearned = true) }
            }
        }
        engine.cleaner.learn()
        update(s) { it.copy(noiseLearning = true) }
        log("Learning the noise: stay quiet for a moment")
        s.launch {
            delay(LEARN_GIVE_UP_MS)
            if (_state.value?.noiseLearning == true) {
                update(s) { it.copy(noiseLearning = false, notice = "Couldn't hear the mic to learn the noise. Try again in a moment.") }
            }
        }
    }

    /** Drops the noise learned for this mic (it still follows the noise by itself). */
    fun forgetNoise() {
        val s = session ?: return
        engine.cleaner.forget()
        update(s) { it.copy(noiseLearned = false) }
        log("Forgot the learned noise for this mic")
    }

    // ---------------------------------------------------------------- helpers

    /** How the call went, for the chat history (see Chats.logCall), from the reason [finish] got. */
    private fun outcomeOf(s: Session, reason: String, connected: Boolean): String = when {
        connected -> "ended"
        reason == "Missed call" -> "missed"
        reason == "Declined" || reason == "${s.peerName} declined" -> "declined"
        reason == "No answer" -> "no_answer"
        reason == "Cancelled" -> "cancelled"
        reason == "${s.peerName} is on another call" -> "busy"
        else -> "failed"
    }

    private fun phaseOf(s: Session): CallPhase? = _state.value?.takeIf { it.callId == s.callId }?.phase

    private fun update(s: Session, transform: (CallState) -> CallState) {
        _state.update { if (it != null && it.callId == s.callId && it.phase != CallPhase.ENDED) transform(it) else it }
    }

    /** True the first time a call id is seen. */
    private fun rememberCall(callId: String): Boolean {
        if (callId in seenCalls) return false
        seenCalls.addLast(callId)
        while (seenCalls.size > 50) seenCalls.removeFirst()
        return true
    }

    private fun forgetCall(callId: String) {
        seenCalls.remove(callId)
    }

    /**
     * A running Routing Lab test holds the phone's call audio. Stop it and wait until it has
     * handed the audio back: its clean-up would otherwise undo the call's routing.
     */
    internal suspend fun stopLabTest() {
        if (LabState.status.value.phase == LabPhase.IDLE) return
        log("Stopping the Routing Lab test first")
        runCatching { app.startService(LabAudioService.stopIntent(app)) }
        withTimeoutOrNull(LAB_STOP_TIMEOUT_MS) { LabState.status.first { it.phase == LabPhase.IDLE } }
    }

    /** Why the server couldn't ring the other phone, from its reason code. */
    private fun ringProblem(reason: String): String = when (reason) {
        "sender_mismatch" ->
            "the server's Firebase key is from a different Firebase project than the app. See server/README.md."
        "not_configured" -> "the server's Firebase key (FIREBASE_SERVICE_ACCOUNT) isn't set up. See server/README.md."
        "fcm_auth" -> "Firebase refused the server's key. See server/README.md, troubleshooting."
        else -> "Firebase didn't take it ($reason). Try again in a moment."
    }

    private fun clock(ms: Long): String = String.format(Locale.US, "%d:%02d", ms / 60_000, ms / 1000 % 60)

    private fun friendly(e: Exception): String = when (e) {
        is ServerError -> when (e.code) {
            "unknown_user" -> "they're no longer signed up. Refresh the people list."
            else -> "the server said ${e.code}"
        }
        is IOException -> "no connection to the server"
        else -> e.message ?: e.javaClass.simpleName
    }

    fun log(message: String) {
        Log.i(TAG, message)
        val line = "${LocalTime.now().format(TIME_FORMAT)}  $message"
        _log.update { (it + line).takeLast(MAX_LOG) }
    }

    fun clearLog() {
        _log.value = emptyList()
    }

    private companion object {
        const val TAG = "AudioRouter"
        val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
        const val OUTGOING_RING_MS = 45_000L
        const val INCOMING_RING_MS = 50_000L
        const val CONNECT_TIMEOUT_MS = 25_000L
        const val RECONNECT_GIVE_UP_MS = 30_000L
        const val RESTART_DELAY_MS = 3_000L
        const val RESTART_RETRY_MS = 10_000L
        const val RESTART_MIN_GAP_MS = 5_000L
        const val STALE_CALL_MS = 60_000L
        const val RIDE_PLAN_TIMEOUT_MS = 1_500L
        const val ANNOUNCE_EVERY_MS = 9_000L
        const val ENDED_LINGER_MS = 1_500L
        const val VOICEMAIL_LINGER_MS = 10_000L
        val VOICEMAIL_OUTCOMES = setOf("no_answer", "declined", "busy")
        val LIVE_PHASES = setOf(CallPhase.CONNECTING, CallPhase.ACTIVE, CallPhase.RECONNECTING)
        const val RECORD_ASK_MS = 30_000L
        const val MIN_RECORDING_MS = 1_000L
        const val LEARN_GIVE_UP_MS = 7_000L
        const val STATS_INTERVAL_MS = 2_000L
        const val CREATE_RETRIES = 2
        const val CREATE_WAIT_MS = 15_000L
        const val ANSWER_WAIT_MS = 8_000L
        const val LAB_STOP_TIMEOUT_MS = 3_000L
        const val MAX_LOG = 300
    }
}
