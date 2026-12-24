package com.audiorouter.ride

import android.app.Application
import android.os.SystemClock
import android.util.Log
import com.audiorouter.APP_NAME
import com.audiorouter.AudioRouterApp
import com.audiorouter.Graph
import com.audiorouter.chat.ChatMessage
import com.audiorouter.chat.Chats
import com.audiorouter.chat.Contact
import com.audiorouter.chat.MsgType
import com.audiorouter.ride.track.RideEvent
import com.audiorouter.ride.track.RideHistory
import com.audiorouter.ride.track.RideRecorder
import com.audiorouter.ride.track.RideStore
import com.audiorouter.ride.track.RideText
import com.audiorouter.ui.CrashAlertActivity
import com.audiorouter.ui.toast
import com.audiorouter.world.PlaceNames
import java.io.File
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** How ride mode started. [eligible]: Android lets the app use the mic and location in the background then. */
enum class StartedBy(val eligible: Boolean) {
    /** The Start button in the app. */
    APP(true),
    /** "Start ride" on the helmet notification. */
    NOTIFICATION(true),
    /** The helmet connected (automatic start). */
    HELMET(false),
    /** Android restarted ride mode after the app was closed. */
    RESTART(false),
}

data class RideState(
    val active: Boolean = false,
    /** System.currentTimeMillis() when the ride started. */
    val startedAt: Long = 0L,
    val startedBy: StartedBy? = null,
    /** Calls can be answered by themselves with the screen off (Android allows the mic in the background). */
    val micReady: Boolean = false,
    /** Android lets ride mode use the location in the background (crash location, arrival). */
    val locationReady: Boolean = false,
    /** The crash detector is running. */
    val crashWatch: Boolean = false,
    /** GPS is on for this ride. */
    val gpsOn: Boolean = false,
    val lastFix: Locator.Fix? = null,
    val distanceM: Double = 0.0,
    val helmetConnected: Boolean = false,
)

/** A help alert: counting down (cancel with "I'm OK"), being sent, or sent. */
data class HelpAlert(
    val id: Long,
    val kind: Kind,
    /** SystemClock.elapsedRealtime() when it goes out. */
    val sendAt: Long,
    val phase: Phase = Phase.COUNTDOWN,
    val peakG: Float? = null,
    /** Names and uids of the contacts it was sent to. */
    val sentTo: List<String> = emptyList(),
    val sentUids: List<String> = emptyList(),
    /** Phone numbers without the app: [smsText] is ready for them, sent from the messaging app. */
    val smsTo: List<String> = emptyList(),
    /** The text for [smsTo], with where you are (null in a test). */
    val smsText: String? = null,
    /** The text was opened in the messaging app (whether Send was tapped there, the app can't know). */
    val smsOpened: Boolean = false,
    val withLocation: Boolean = false,
    /** When it went out (elapsed realtime). */
    val sentAt: Long? = null,
    val problem: String? = null,
    /** How long the countdown is in all (for the ring that runs down). */
    val countdownMs: Long = 0L,
) {
    enum class Kind { CRASH, MANUAL, TEST }
    enum class Phase { COUNTDOWN, SENDING, SENT }

    val counting: Boolean get() = phase == Phase.COUNTDOWN
}

/** What to do with an incoming call while riding. */
sealed interface RidePlan {
    /** As usual. */
    data object Ring : RidePlan

    /** Ring, and say who it is. */
    data class RingAndSay(val text: String) : RidePlan

    /** Answer after [delayMs] (if Android lets the mic work), saying [text] first. */
    data class AutoAnswer(val delayMs: Long, val text: String?) : RidePlan

    /** Don't ring: send [reply] as a message and say [text]. */
    data class Decline(val reply: String, val text: String?) : RidePlan
}

/**
 * Ride mode: while it's on, messages are read aloud in your earphones, calls can be answered
 * by themselves, contacts see "riding", a crash (or the "I need help" button) sends a help
 * alert after a countdown, and reaching a saved place tells the people you chose. The
 * foreground part (sensors, GPS, notification) is [RideService]. Main thread only.
 */
class RideManager(private val app: Application) {
    val prefs = RidePrefs(app)
    val settings: StateFlow<RideSettings> get() = prefs.settings

    private val _state = MutableStateFlow(RideState())
    val state: StateFlow<RideState> = _state.asStateFlow()

    private val _alert = MutableStateFlow<HelpAlert?>(null)
    val alert: StateFlow<HelpAlert?> = _alert.asStateFlow()

    private val _log = MutableStateFlow<List<String>>(emptyList())
    /** What ride mode did (impacts, alerts, announcements), for testing and the report. */
    val logLines: StateFlow<List<String>> = _log.asStateFlow()

    private val scope = Graph.appScope
    private var rideJob: Job? = null
    /** Ending a ride: the arrival check and clearing "riding" (the service waits for it). */
    private var wrappingUp = false
    private var helmetGone: Job? = null
    private var alertJob: Job? = null
    private var alertIds = 0L
    private val repliedTo = HashSet<String>()
    /** "Press your helmet's button to reply" is said once a ride. */
    private var buttonHintGiven = false
    /** Voice notes to play once downloaded: message id → sender's name. */
    private val waitingNotes = HashMap<String, String>()
    private val places = HashMap<String, PlaceWatch>()
    private var lastGoodFix: Locator.Fix? = null
    private var distanceAnchor: Locator.Fix? = null

    /** Your recorded rides (on this phone only). */
    val store by lazy { RideStore(app) }

    /** Keeps the way you ride, for the report and for the people who follow you live. */
    val recorder by lazy { RideRecorder(store, scope) }

    /** Your finished rides and their reports. */
    val history by lazy { RideHistory(store, scope, PlaceNames(Graph.mapTiles)) { prefs.current.places } }

    /** Loads [history]. */
    fun loadHistory() {
        scope.launch { history.refresh() }
    }

    private val _lineWanted = MutableStateFlow(false)
    /** The ride is shared live: its line is recorded even if your rides aren't kept otherwise. */
    internal val lineWanted: StateFlow<Boolean> = _lineWanted.asStateFlow()

    internal fun wantLine(on: Boolean) {
        _lineWanted.value = on
    }

    /** The line is only recorded for the people who follow: forgotten afterwards. */
    private var passing = false

    private val _report = MutableStateFlow<String?>(null)
    /** The id of a ride that just ended, until its report has been opened. */
    val report: StateFlow<String?> = _report.asStateFlow()

    /** The running sensors (set by [RideService]), to reset the crash detector after "I'm OK". */
    internal var sensors: RideSensors? = null

    /** Hands-free voice replies after a message is read. */
    val replies by lazy { VoiceReplies(app) }

    private class PlaceWatch(var beenAway: Boolean = false, var insideSince: Long? = null, var told: Boolean = false)

    // ---------------------------------------------------------------- start and stop

    /** Starts ride mode. Null if it started, else why not. */
    fun start(by: StartedBy = StartedBy.APP): String? {
        if (Graph.serverReady && !Graph.account.isSignedIn) return "Sign in first."
        RideNotifications.cancelAsk(app)
        return if (RideService.start(app, by)) null else "Android didn't let ride mode start. Open the app and try again."
    }

    /** Ends ride mode. [why] is said first, e.g. "The helmet disconnected." */
    fun stop(why: String? = null) {
        val ride = _state.value
        if (!ride.active) {
            maybeStopService()
            return
        }
        log("Ride ended" + (why?.let { ": $it" } ?: ""))
        rideJob?.cancel()
        rideJob = null
        replies.cancel()
        helmetGone?.cancel()
        helmetGone = null
        prefs.setActive(null)
        _state.value = RideState()
        val settings = prefs.current
        val fix = lastGoodFix
        wrappingUp = true
        scope.launch {
            try {
                finishRecording(why)
                withTimeoutOrNull(WRAP_UP_MS) {
                    launch { Graph.live.finish() }
                    if (settings.arrivalAlerts && settings.places.isNotEmpty() && ride.locationReady) {
                        val last = fix?.takeIf { it.ageNowMs < 90_000 }
                            ?: Locator.current(app, timeoutMs = 10_000, maxAgeMs = 60_000)
                        if (last != null) checkArrival(last, settings, final = true)
                    }
                    if (settings.shareRiding && Graph.serverReady) runCatching { Graph.account.setStatus(false) }
                }
            } finally {
                wrappingUp = false
                maybeStopService()
            }
        }
    }

    /** Closes the recorded ride, says how far it went and offers its report. */
    private suspend fun finishRecording(why: String?) {
        val ride = try {
            endLine()?.let { id -> withContext(Dispatchers.IO) { store.ride(id) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("The ride's report couldn't be made: ${e.message}")
            null
        }
        val summary = ride?.summary
        Graph.speaker.say(listOfNotNull(why, "Ride mode off.", summary?.let(RideText::spoken)).joinToString(" "))
        if (ride == null || summary == null) return
        log("Ride report ready: ${RideText.distance(summary.distanceM)} in ${RideText.duration(summary.totalMs)}")
        history.refresh()
        _report.value = ride.id
        if ((app as? AudioRouterApp)?.inForeground != true) RideNotifications.showReport(app, ride)
    }

    /** Ends the recording. The ride's id, or null if it was too short or isn't kept. */
    private suspend fun endLine(): String? {
        val forget = passing
        val id = recorder.end() ?: return null
        if (!forget) return id
        withContext(Dispatchers.IO) { store.delete(id) }
        return null
    }

    /** The report of the last ride has been opened (or isn't wanted). */
    fun consumeReport() {
        _report.value = null
        RideNotifications.cancelReport(app)
    }

    /** Whether the ride is being recorded now (from [RideService]). */
    internal fun onRecording(on: Boolean) {
        val ride = _state.value
        if (!ride.active) return
        val keep = prefs.current.recordRides
        if (on) {
            if (keep) passing = false else if (recorder.current.value == null) passing = true
            recorder.begin(ride.startedAt, resume = ride.startedBy == StartedBy.RESTART)
            recorder.current.value?.let(Graph.live::onRecording)
        } else if (!keep && !lineWanted.value && recorder.current.value != null) {
            scope.launch { endLine() } // turned off on the way: what's there is kept
        }
    }

    /** Forgets every recorded ride (signing out). */
    suspend fun wipe() {
        Graph.live.wipe()
        recorder.drop()
        stop()
        withContext(Dispatchers.IO) { store.wipe() }
        history.refresh()
    }

    /** The ride service is in the foreground (from [RideService]); [micReady]/[locationReady]: what Android allows it. */
    internal fun onServiceRunning(by: StartedBy, micReady: Boolean, locationReady: Boolean) {
        val was = _state.value
        if (was.active) {
            _state.value = was.copy(micReady = micReady, locationReady = locationReady)
            return
        }
        val now = System.currentTimeMillis()
        val since = if (by == StartedBy.RESTART) prefs.activeSince ?: now else now
        prefs.setActive(since)
        RideNotifications.cancelAsk(app)
        repliedTo.clear()
        buttonHintGiven = false
        waitingNotes.clear()
        places.clear()
        lastGoodFix = null
        distanceAnchor = null
        wantLine(prefs.current.liveEveryRide && prefs.current.liveWith.isNotEmpty())
        _state.value = RideState(
            active = true,
            startedAt = since,
            startedBy = by,
            micReady = micReady,
            locationReady = locationReady,
            helmetConnected = Helmets.connected(app, prefs.current),
        )
        log("Ride started (${by.name.lowercase()}); mic in background: $micReady, location: $locationReady")
        rideJob = scope.launch {
            launch { Graph.chats.incoming.collect { onMessage(it) } }
            launch { Graph.chats.downloaded.collect { onDownloaded(it) } }
            launch { keepStatus() }
            launch {
                while (true) {
                    prefs.aliveAt = System.currentTimeMillis()
                    delay(ALIVE_MS)
                }
            }
        }
        scope.launch { recorder.repair(except = since) }
        if (by != StartedBy.RESTART) Graph.speaker.say(if (prefs.current.crashDetection) "Ride mode on. Crash detection is on." else "Ride mode on.")
        if (Graph.serverReady && Graph.account.isSignedIn) Graph.chats.start()
    }

    /** What the sensors are doing (from [RideService]). */
    internal fun onSensors(crashWatch: Boolean, gpsOn: Boolean) {
        _state.update { if (it.active) it.copy(crashWatch = crashWatch, gpsOn = gpsOn) else it }
    }

    /** The service stopped or couldn't start (from [RideService]). */
    internal fun onServiceGone() {
        sensors = null
        if (_state.value.active) stop()
    }

    /** True if a sticky restart should resume the ride the app was on (Android closed the app mid-ride). */
    internal fun canResume(): Boolean {
        val since = prefs.activeSince ?: return false
        return System.currentTimeMillis() - since < MAX_RIDE_MS
    }

    /** A ride is on, or was cut off so recently that it's likely still going on. */
    internal fun mayGoOn(): Boolean =
        _state.value.active || (canResume() && System.currentTimeMillis() - prefs.aliveAt < GOES_ON_MS)

    /**
     * The app is opened. If it was closed in the middle of a ride and Android didn't bring it
     * back (an empty battery, an update), the ride goes on now. After a longer time it's over,
     * and gets its report.
     */
    internal fun pickUp() {
        if (_state.value.active || wrappingUp || prefs.activeSince == null) return
        val now = System.currentTimeMillis()
        // (Not again and again, in case it was the ride itself that made the app stop.)
        if (mayGoOn() && now - prefs.pickedUpAt > PICK_UP_GAP_MS) {
            prefs.pickedUpAt = now
            if (RideService.start(app, StartedBy.RESTART)) {
                RideService.refresh(app) // with the app open, Android allows it the mic and location
                log("Going on with the ride that was cut off")
                app.toast("Your ride goes on: ride mode is on again.")
                return
            }
        }
        prefs.setActive(null)
        scope.launch {
            recorder.repair(except = null)
            history.refresh()
            Graph.live.tidy()
            if (prefs.current.shareRiding && Graph.serverReady && Graph.account.isSignedIn) runCatching { Graph.account.setStatus(false) }
        }
    }

    /** Stops the service once nothing needs it: no ride, no alert counting down or being sent, no wrap-up. */
    private fun maybeStopService() {
        val alert = _alert.value
        val alertBusy = alert != null && alert.phase != HelpAlert.Phase.SENT
        if (!_state.value.active && !alertBusy && !wrappingUp) RideService.stop(app)
    }

    /** "riding" next to your name on your contacts' phones (the server forgets it after 8 hours). */
    private suspend fun keepStatus() {
        if (!Graph.serverReady) return
        prefs.settings.map { it.shareRiding }.distinctUntilChanged().collectLatest { share ->
            if (!share) {
                runCatching { Graph.account.setStatus(false) }
                return@collectLatest
            }
            while (true) {
                val ok = try {
                    Graph.account.setStatus(true)
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false
                }
                delay(if (ok) STATUS_REFRESH_MS else STATUS_RETRY_MS)
            }
        }
    }

    // ---------------------------------------------------------------- helmet

    /** A Bluetooth headset connected (from [HelmetReceiver]). */
    fun onHelmetConnected(address: String?, name: String?) {
        val s = prefs.current
        if (!Helmets.matches(s, address)) return
        if (Graph.serverReady && !Graph.account.isSignedIn) return
        helmetGone?.cancel()
        helmetGone = null
        if (_state.value.active) {
            _state.update { it.copy(helmetConnected = true) }
            return
        }
        when (s.helmetStart) {
            HelmetStart.OFF -> Unit
            HelmetStart.ASK -> RideNotifications.showAsk(app, name)
            HelmetStart.AUTO -> if (start(StartedBy.HELMET) != null) RideNotifications.showAsk(app, name)
        }
    }

    /** A Bluetooth headset disconnected (from [HelmetReceiver]). */
    fun onHelmetDisconnected(address: String?) {
        val s = prefs.current
        if (!Helmets.matches(s, address)) return
        RideNotifications.cancelAsk(app)
        if (!_state.value.active) return
        _state.update { it.copy(helmetConnected = false) }
        if (!s.stopWithHelmet) return
        helmetGone?.cancel()
        // Bluetooth drops for a moment now and then: wait before ending the ride.
        helmetGone = scope.launch {
            delay(HELMET_GRACE_MS)
            val alert = _alert.value
            if (alert != null && alert.phase != HelpAlert.Phase.SENT) return@launch // never during an alert
            if (_state.value.active && !_state.value.helmetConnected) stop("The helmet disconnected.")
        }
    }

    // ---------------------------------------------------------------- messages

    private fun onMessage(m: ChatMessage) {
        val ride = _state.value
        if (m.outgoing || !ride.active || m.sortAt < ride.startedAt - BACKLOG_MS) return
        val s = prefs.current
        scope.launch {
            val name = runCatching { Graph.chats.contactNow(m.peer)?.name }.getOrNull() ?: "Someone"
            announce(m, name, s)
            if (s.autoReply && m.type in AUTO_REPLY_TO && repliedTo.add(m.peer)) {
                Graph.chats.sendAuto(m.peer, s.autoReplyText)
                recorder.note(RideEvent.Kind.REPLY, name)
                log("Auto-replied to $name")
            }
        }
    }

    private fun announce(m: ChatMessage, name: String, s: RideSettings) {
        val speaker = Graph.speaker
        if (s.readMessages && m.type !in Chats.LOCAL_TYPES) recorder.note(RideEvent.Kind.MESSAGE, name)
        when (m.type) {
            MsgType.SOS -> speaker.say("Emergency alert from $name. ${clip(m.text)} Check your phone.", urgent = true)
            MsgType.CALL, MsgType.SYSTEM -> Unit
            MsgType.VOICE -> if (s.readMessages) {
                speaker.say("Voice message from $name.")
                if (s.playVoiceNotes) {
                    val file = m.media?.let(::File)
                    if (file != null && file.exists()) playNote(m, name, file) else waitingNotes[m.id] = name
                } else {
                    offerReply(m.peer, name, s)
                }
            }
            MsgType.TEXT -> if (s.readMessages) {
                speaker.say("Message from $name: ${clip(m.text)}")
                offerReply(m.peer, name, s)
            }
            MsgType.PHOTO -> if (s.readMessages) {
                speaker.say(if (m.text.isNullOrBlank()) "$name sent a photo." else "$name sent a photo: ${clip(m.text)}")
                offerReply(m.peer, name, s)
            }
            MsgType.VIDEO -> if (s.readMessages) {
                speaker.say("$name sent a video.")
                offerReply(m.peer, name, s)
            }
            MsgType.LOCATION -> if (s.readMessages) speaker.say("$name shared their location.")
            MsgType.STICKER -> if (s.readMessages) speaker.say("$name sent a sticker.")
            MsgType.LIVE -> if (s.readMessages) speaker.say("$name is riding, and lets you follow live.")
            MsgType.ARRIVED -> if (s.readMessages) speaker.say("$name: ${clip(m.text ?: "Arrived safely.")}")
            MsgType.AUTO -> if (s.readMessages) speaker.say("Auto-reply from $name: ${clip(m.text)}")
        }
    }

    private fun onDownloaded(m: ChatMessage) {
        val name = waitingNotes.remove(m.id) ?: return
        if (m.type != MsgType.VOICE) return
        val file = m.media?.let(::File) ?: return
        if (_state.value.active && prefs.current.playVoiceNotes) playNote(m, name, file)
    }

    private fun playNote(m: ChatMessage, name: String, file: File) {
        Graph.speaker.play(m.id, file) { finished ->
            if (finished) {
                Graph.chats.markPlayed(m.id)
                if (_state.value.active) offerReply(m.peer, name, prefs.current)
            }
        }
    }

    private fun offerReply(peer: String, name: String, s: RideSettings) {
        if (s.voiceReplies) {
            replies.offer(peer, name)
        } else if (replies.canListen()) {
            // A press on the helmet's button in the next moments replies to them.
            Graph.helmet.offerReply(peer, name)
            if (Graph.helmet.works && !buttonHintGiven) {
                buttonHintGiven = true
                Graph.speaker.say("Press your helmet's button to reply.")
            }
        }
    }

    private fun clip(text: String?): String {
        val t = text.orEmpty().trim()
        return if (t.length <= MAX_SPOKEN) t else t.take(MAX_SPOKEN).substringBeforeLast(' ') + "… The rest is on your phone."
    }

    // ---------------------------------------------------------------- calls

    /** What to do with an incoming call from [callerId]: as usual unless riding (or after a help alert). */
    suspend fun planFor(callerId: String, callerName: String): RidePlan {
        val contact = runCatching { Graph.chats.contactNow(callerId) }.getOrNull()
        val name = contact?.name ?: callerName
        // After your help alert went out, calls from the people it told are answered by themselves.
        val alert = _alert.value
        if (alert != null && alert.phase == HelpAlert.Phase.SENT && alert.kind != HelpAlert.Kind.TEST &&
            callerId in alert.sentUids && SystemClock.elapsedRealtime() - (alert.sentAt ?: 0L) < ALERT_ANSWER_MS
        ) {
            log("Answering $name by themselves: they got your help alert")
            return RidePlan.AutoAnswer(2_000, "Call from $name. Answering.")
        }
        if (!_state.value.active) return RidePlan.Ring
        val s = prefs.current
        val favourite = contact?.favourite == true
        return when {
            favourite && s.autoAnswerFavourites ->
                RidePlan.AutoAnswer(s.autoAnswerDelaySec * 1000L, if (s.announceCallers) "Call from $name. Answering." else null)
            !favourite && s.othersCalling == OthersCalling.DECLINE_WITH_TEXT ->
                RidePlan.Decline(RideSettings.DECLINE_TEXT, if (s.announceCallers) "$name called. They got your riding message." else null)
            s.announceCallers -> RidePlan.RingAndSay("Call from $name.")
            else -> RidePlan.Ring
        }
    }

    /** A call you had with [name] ended after [durationMs] (from the call manager). */
    fun onCallEnded(name: String, durationMs: Long) {
        if (_state.value.active) recorder.note(RideEvent.Kind.CALL, "$name, ${RideText.duration(durationMs)}")
    }

    // ---------------------------------------------------------------- help alerts

    /** The crash detector fired (from [RideSensors], main thread). */
    internal fun onCrashDetected(peakG: Float, reason: String) {
        log("Crash detected: %.1f g, %s".format(peakG, reason))
        if (_alert.value != null) return
        begin(HelpAlert.Kind.CRASH, prefs.current.sosCountdownSec, peakG)
    }

    /** A strong bump the detector is watching (for the log). */
    internal fun onImpact(peakG: Float) = log("Impact %.1f g: watching".format(peakG))

    internal fun onCleared(reason: String) = log("Not a crash: $reason")

    /** "I need help": a short countdown, then the alert. */
    fun requestHelp() {
        val current = _alert.value
        if (current != null && current.phase != HelpAlert.Phase.SENT) return
        log("Help asked for")
        begin(HelpAlert.Kind.MANUAL, MANUAL_COUNTDOWN_S, null)
    }

    /** A rehearsal: countdown, sound and screen, but nothing is sent. */
    fun testAlert() {
        if (_alert.value != null) return
        log("Test alert")
        begin(HelpAlert.Kind.TEST, TEST_COUNTDOWN_S, null)
    }

    private fun begin(kind: HelpAlert.Kind, seconds: Int, peakG: Float?) {
        alertJob?.cancel()
        val sendAt = SystemClock.elapsedRealtime() + seconds * 1000L
        val alert = HelpAlert(++alertIds, kind, sendAt, peakG = peakG, countdownMs = seconds * 1000L)
        _alert.value = alert
        RideNotifications.showAlert(app, alert)
        if ((app as? AudioRouterApp)?.inForeground == true) {
            runCatching { app.startActivity(CrashAlertActivity.intent(app)) }
        }
        val speaker = Graph.speaker
        speaker.stopAll()
        speaker.say(
            when (kind) {
                HelpAlert.Kind.CRASH -> "Crash detected. If you're OK, tap I'm OK on your phone. Sending a help alert in $seconds seconds."
                HelpAlert.Kind.MANUAL -> "Sending a help alert in $seconds seconds."
                HelpAlert.Kind.TEST -> "This is a test. A real alert would be sent in $seconds seconds."
            },
            urgent = true,
        )
        alertJob = scope.launch {
            var lastSaid = seconds
            while (true) {
                val left = sendAt - SystemClock.elapsedRealtime()
                if (left <= 0) break
                delay(min(left, 250L))
                val secs = ceil((sendAt - SystemClock.elapsedRealtime()) / 1000.0).toInt()
                if (kind == HelpAlert.Kind.CRASH && secs in SPOKEN_SECONDS && secs < lastSaid) {
                    lastSaid = secs
                    speaker.say("Sending a help alert in $secs seconds.", urgent = true)
                }
            }
            send(alert.id)
        }
    }

    /** "I'm OK": cancels the countdown, or closes a sent alert. */
    fun cancelAlert() {
        val a = _alert.value ?: return
        if (a.phase == HelpAlert.Phase.SENDING) return
        alertJob?.cancel()
        alertJob = null
        _alert.value = null
        RideNotifications.cancelAlert(app)
        sensors?.reset()
        if (a.counting) {
            log("Alert cancelled")
            Graph.speaker.stopAll()
            Graph.speaker.say("Alert cancelled.", urgent = true)
        }
        maybeStopService()
    }

    /** Sends the alert now instead of waiting for the countdown. */
    fun sendAlertNow() {
        val a = _alert.value ?: return
        if (!a.counting) return
        alertJob?.cancel()
        alertJob = scope.launch { send(a.id) }
    }

    /**
     * After a sent alert: "I'm OK now" to the contacts it told, then closes it. Numbers that got
     * the text are told from the messaging app, with [okText], before this.
     */
    fun tellOk() {
        val a = _alert.value ?: return
        if (a.phase != HelpAlert.Phase.SENT) return
        if (a.kind != HelpAlert.Kind.TEST) {
            a.sentUids.forEach { Graph.chats.sendText(it, OK_TEXT) }
            Graph.chats.flushOutbox()
            log("Told ${a.sentTo.size} that you're OK")
        }
        cancelAlert()
    }

    /** The help text for the messaging app: (numbers, text), or null if there's none. */
    fun helpText(): Pair<List<String>, String>? {
        val a = _alert.value ?: return null
        val text = a.smsText ?: return null
        return if (a.smsTo.isEmpty()) null else a.smsTo to text
    }

    /** The help text was opened in the messaging app. */
    fun markTexted() {
        val a = _alert.value ?: return
        if (a.smsOpened) return
        val updated = a.copy(smsOpened = true)
        _alert.value = updated
        RideNotifications.showAlert(app, updated)
        log("Help text opened in the messaging app, for ${a.smsTo.size} numbers")
    }

    /** "I'm OK" for the messaging app, if the help text was opened there: (numbers, text), or null. */
    fun okText(): Pair<List<String>, String>? {
        val a = _alert.value ?: return null
        if (a.phase != HelpAlert.Phase.SENT || a.kind == HelpAlert.Kind.TEST || !a.smsOpened || a.smsTo.isEmpty()) return null
        return a.smsTo to OK_TEXT
    }

    private suspend fun send(id: Long) {
        val a = _alert.value?.takeIf { it.id == id && it.counting } ?: return
        val sending = a.copy(phase = HelpAlert.Phase.SENDING)
        _alert.value = sending
        RideNotifications.showAlert(app, sending)
        val s = prefs.current
        val contacts = runCatching { Graph.chats.contactsNow() }.getOrDefault(emptyList()).filter { it.sos && !it.removed }
        val fix = freshFix()
        val me = Graph.account.name.value ?: "Your contact"
        val result: HelpAlert
        if (a.kind == HelpAlert.Kind.TEST) {
            result = a.copy(
                phase = HelpAlert.Phase.SENT,
                sentTo = contacts.map { it.name },
                smsTo = if (s.sosSms) s.sosNumbers else emptyList(),
                withLocation = fix != null,
                sentAt = SystemClock.elapsedRealtime(),
                problem = noOneProblem(contacts, s),
            )
            log("Test finished: would have told ${result.sentTo.size} contacts and ${result.smsTo.size} numbers")
            Graph.speaker.say(
                if (result.sentTo.isEmpty() && result.smsTo.isEmpty()) "Test finished. No one would have been told: choose who gets your help alerts." else "Test finished. Nothing was sent.",
                urgent = true,
            )
        } else {
            val text = when (a.kind) {
                HelpAlert.Kind.CRASH -> "$me may have crashed: a hard impact, then no movement."
                else -> "$me needs help."
            }
            contacts.forEach {
                Graph.chats.sendSos(it.uid, text, fix?.lat, fix?.lng, fix?.accuracyM, if (a.kind == HelpAlert.Kind.CRASH) "crash" else "manual")
            }
            Graph.chats.flushOutbox()
            // Numbers without the app: the text is written out, for the messaging app to send.
            val numbers = if (s.sosSms) s.sosNumbers else emptyList()
            result = a.copy(
                phase = HelpAlert.Phase.SENT,
                sentTo = contacts.map { it.name },
                sentUids = contacts.map { it.uid },
                smsTo = numbers,
                smsText = if (numbers.isEmpty()) null else smsText(text, fix),
                withLocation = fix != null,
                sentAt = SystemClock.elapsedRealtime(),
                problem = noOneProblem(contacts, s) ?: if (contacts.isEmpty()) "Nothing has gone out by itself: send your text from your messaging app." else null,
            )
            recorder.note(RideEvent.Kind.HELP, contacts.joinToString(", ") { it.name }.ifEmpty { null })
            log("Help alert sent to ${contacts.size} contacts" + (if (numbers.isNotEmpty()) ", a text ready for ${numbers.size} numbers" else "") + if (fix == null) " (no location)" else "")
            val told = names(result.sentTo)
            Graph.speaker.say(
                when {
                    told.isNotEmpty() && numbers.isNotEmpty() -> "Help alert sent to $told. Your text for your emergency numbers is ready to send."
                    told.isNotEmpty() -> "Help alert sent to $told."
                    numbers.isNotEmpty() -> "Your help text is ready. Tap Text emergency numbers, then Send."
                    else -> "No one could be told. Call for help."
                },
                urgent = true,
            )
        }
        if (_alert.value?.id == id) {
            _alert.value = result
            RideNotifications.showAlert(app, result)
        }
    }

    private fun noOneProblem(contacts: List<Contact>, s: RideSettings): String? =
        if (contacts.isEmpty() && !(s.sosSms && s.sosNumbers.isNotEmpty())) {
            "No one gets your help alerts yet. In a contact's page, turn on \"Tell them if I crash\"."
        } else {
            null
        }

    private fun smsText(text: String, fix: Locator.Fix?): String {
        val where = if (fix != null) {
            val at = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
            val accuracy = fix.accuracyM?.let { " (within ${it.toInt()} m)" } ?: ""
            " Location at $at$accuracy: ${Locator.mapLink(fix.lat, fix.lng)}"
        } else {
            " Location unknown."
        }
        return "Help alert from $APP_NAME: $text$where Please call them."
    }

    /** The last GPS fix if it's recent, else a new one (null if location isn't allowed or found). */
    private suspend fun freshFix(): Locator.Fix? {
        lastGoodFix?.let { if (it.ageNowMs < FIX_FRESH_MS) return it }
        return Locator.current(app, timeoutMs = 12_000, maxAgeMs = 10 * 60_000)
    }

    // ---------------------------------------------------------------- location

    /** A GPS fix (from [RideSensors], main thread). */
    internal fun onFix(fix: Locator.Fix) {
        val ride = _state.value
        if (!ride.active) return
        recorder.onFix(fix)
        val recorded = recorder.current.value?.line?.totals?.value
        val good = (fix.accuracyM ?: 999f) <= GOOD_ACCURACY_M
        var distance = ride.distanceM
        if (good) {
            val anchor = distanceAnchor
            if (anchor == null) {
                distanceAnchor = fix
            } else {
                val d = Place.distanceM(anchor.lat, anchor.lng, fix.lat, fix.lng)
                if (d >= DISTANCE_STEP_M) {
                    if (d < MAX_JUMP_M) distance += d
                    distanceAnchor = fix
                }
            }
            lastGoodFix = fix
        }
        _state.value = ride.copy(lastFix = fix, distanceM = recorded?.distanceM ?: distance)
        if (good) checkArrival(fix, prefs.current, final = false)
    }

    /** Tells your arrival contacts when you stay at a saved place you'd been away from. */
    private fun checkArrival(fix: Locator.Fix, s: RideSettings, final: Boolean) {
        if (!s.arrivalAlerts) return
        val now = SystemClock.elapsedRealtime()
        for (place in s.places) {
            val watch = places.getOrPut("${place.name}|${place.lat}|${place.lng}") { PlaceWatch() }
            val d = place.distanceM(fix.lat, fix.lng)
            when {
                d > max(place.radiusM * 3.0, AWAY_M) -> {
                    watch.beenAway = true
                    watch.told = false
                    watch.insideSince = null
                }
                d > place.radiusM || (!final && (fix.speedMps ?: 0f) > ARRIVED_MAX_MPS) -> watch.insideSince = null
                watch.beenAway && !watch.told -> {
                    val since = watch.insideSince ?: now.also { watch.insideSince = it }
                    if (final || now - since >= ARRIVE_DWELL_MS) {
                        watch.told = true
                        watch.beenAway = false
                        tellArrival(place)
                    }
                }
            }
        }
    }

    private fun tellArrival(place: Place) {
        recorder.note(RideEvent.Kind.ARRIVED, place.name)
        scope.launch {
            val people = runCatching { Graph.chats.contactsNow() }.getOrDefault(emptyList()).filter { it.arrival && !it.removed }
            log("Reached ${place.name}: telling ${people.size}")
            if (people.isEmpty()) return@launch
            people.forEach { Graph.chats.sendArrived(it.uid, "Reached ${place.name} safely.", place.name, null, null) }
            Graph.chats.flushOutbox()
            Graph.speaker.say("Told ${names(people.map { it.name })} you reached ${place.name}.")
        }
    }

    // ---------------------------------------------------------------- helpers

    fun log(line: String) {
        Log.i(TAG, "Ride: $line")
        val time = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"))
        _log.update { (it + "$time  $line").takeLast(MAX_LOG) }
    }

    private fun names(list: List<String>): String = when (list.size) {
        0 -> ""
        1 -> list[0]
        2 -> "${list[0]} and ${list[1]}"
        else -> list.dropLast(1).joinToString(", ") + " and " + list.last()
    }

    private companion object {
        const val TAG = "AudioRouter"
        const val MAX_LOG = 200
        const val BACKLOG_MS = 2 * 60_000L
        const val MAX_SPOKEN = 400
        const val STATUS_REFRESH_MS = 4 * 60 * 60_000L
        const val STATUS_RETRY_MS = 60_000L
        const val HELMET_GRACE_MS = 90_000L
        const val WRAP_UP_MS = 20_000L
        const val MAX_RIDE_MS = 12 * 60 * 60_000L
        const val ALIVE_MS = 60_000L
        /** A ride cut off longer ago than this is over. */
        const val GOES_ON_MS = 30 * 60_000L
        const val PICK_UP_GAP_MS = 2 * 60_000L
        const val MANUAL_COUNTDOWN_S = 5
        const val TEST_COUNTDOWN_S = 10
        const val ALERT_ANSWER_MS = 2 * 60 * 60_000L
        const val FIX_FRESH_MS = 60_000L
        const val GOOD_ACCURACY_M = 40f
        const val DISTANCE_STEP_M = 15.0
        const val MAX_JUMP_M = 3_000.0
        const val AWAY_M = 1_000.0
        const val ARRIVE_DWELL_MS = 60_000L
        const val ARRIVED_MAX_MPS = 4f
        const val OK_TEXT = "I'm OK now. Sorry for the alarm."
        val SPOKEN_SECONDS = setOf(20, 10, 5)
        val AUTO_REPLY_TO = setOf(MsgType.TEXT, MsgType.VOICE, MsgType.PHOTO, MsgType.VIDEO, MsgType.STICKER, MsgType.LOCATION)
    }
}
