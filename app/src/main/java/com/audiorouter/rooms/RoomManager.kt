package com.audiorouter.rooms

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.audiorouter.APP_NAME
import com.audiorouter.Graph
import com.audiorouter.call.CallControl
import com.audiorouter.call.CallPhase
import com.audiorouter.call.NetworkWatcher
import com.audiorouter.call.Sdp
import com.audiorouter.call.createAnswerAwait
import com.audiorouter.call.createOfferAwait
import com.audiorouter.call.setLocalAwait
import com.audiorouter.call.setRemoteAwait
import com.audiorouter.data.CallSignaling
import com.audiorouter.data.RoomMember
import com.audiorouter.data.RoomView
import com.audiorouter.data.ServerError
import com.audiorouter.data.str
import com.audiorouter.ride.Locator
import com.audiorouter.ride.track.RideLine
import com.audiorouter.ride.track.TrackFilter
import com.audiorouter.ride.track.TrackPoint
import java.io.IOException
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.SessionDescription

enum class RoomPhase { JOINING, IN, ENDED }

/** The audio connection with one other person in the room. */
enum class LinkState { CONNECTING, CONNECTED, RECONNECTING }

/** Where someone is (rides), as they last sent it. [atMs]: System.currentTimeMillis() of the fix. */
data class RoomPosition(
    val lat: Double,
    val lng: Double,
    val accuracyM: Float?,
    val speedMps: Float?,
    val bearing: Float?,
    val atMs: Long,
)

/** Someone else in the group (not you). */
data class RoomPeer(
    val uid: String,
    val name: String,
    /** Their phone is in the room right now. */
    val joined: Boolean,
    /** null: no audio connection with them (they aren't in). */
    val link: LinkState? = null,
    val muted: Boolean = false,
    val talking: Boolean = false,
    val position: RoomPosition? = null,
    /** Rides: the way they rode since you both are in. */
    val line: RideLine? = null,
)

data class RoomState(
    val roomId: String,
    /** "ride" or "call" ([RoomView.KIND_RIDE], [RoomView.KIND_CALL]). */
    val kind: String,
    val name: String?,
    val createdBy: String,
    val phase: RoomPhase,
    val peers: List<RoomPeer> = emptyList(),
    val muted: Boolean = false,
    /** Rides: your position goes to the others. */
    val sharing: Boolean = false,
    val me: RoomPosition? = null,
    /** Rides: the way you rode since you're in. */
    val myLine: RideLine? = null,
    /** SystemClock.elapsedRealtime() when you got in. */
    val joinedAt: Long? = null,
    /** The connection to the server is up (the audio carries on without it for a while). */
    val online: Boolean = false,
    val lowData: Boolean = false,
    val endReason: String? = null,
) {
    val isRide: Boolean get() = kind == RoomView.KIND_RIDE
}

/** Someone asked you into a group call or ride. */
data class RoomInvite(
    val roomId: String,
    val kind: String,
    val name: String?,
    val from: String,
    val fromName: String,
    val receivedAt: Long,
) {
    val isRide: Boolean get() = kind == RoomView.KIND_RIDE
}

/**
 * Group calls and group rides: up to six phones, each connected to each of the others by
 * WebRTC (a mesh; the voices are mixed on each phone). The server only tells the phones about
 * each other ([RoomSignaling]). For each pair, the phone with the smaller account id makes the
 * offers; the other one "knocks" when it needs a connection, so offers never collide.
 *
 * On rides, each phone also sends where it is every few seconds over the connection's side
 * channel ([CallControl]), for the radar. Main thread only, except the push entry point.
 */
class RoomManager(private val app: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val disposer = Executors.newSingleThreadExecutor()
    private val random = SecureRandom()
    private val main = Handler(Looper.getMainLooper())
    private val network = NetworkWatcher(app) { onNetworkChanged() }

    private val _state = MutableStateFlow<RoomState?>(null)
    /** The group call or ride you're in (or just left), or null. */
    val state: StateFlow<RoomState?> = _state.asStateFlow()

    private val _invites = MutableStateFlow<List<RoomInvite>>(emptyList())
    val invites: StateFlow<List<RoomInvite>> = _invites.asStateFlow()

    /** Joining or in a group call or ride. */
    val active: Boolean get() = _state.value.let { it != null && it.phase != RoomPhase.ENDED }

    /** "ride" or "call", for messages. */
    val kindName: String get() = if (_state.value?.isRide == false) "call" else "ride"

    private var room: Room? = null

    private val engine get() = Graph.calls.engine
    private val router get() = Graph.calls.router

    /** The way someone rides, from the positions that come in. */
    private class Way {
        val line = RideLine()
        private val filter = TrackFilter()

        fun add(p: RoomPosition) {
            val point = TrackPoint(
                t = p.atMs,
                lat = p.lat,
                lng = p.lng,
                speed = p.speedMps ?: Float.NaN,
                bearing = p.bearing ?: Float.NaN,
                acc = p.accuracyM ?: Float.NaN,
            )
            filter.add(point)?.let(line::append)
        }
    }

    /** Someone in the room, as far as this phone knows. */
    private class Member(
        var name: String,
        var joined: Boolean = false,
        var muted: Boolean = false,
        var talking: Boolean = false,
        var loudAt: Long = 0L,
        var position: RoomPosition? = null,
        /** The server lost them, but their voice was coming through: still counted in for a moment ([grace]). */
        var offline: Boolean = false,
        var grace: Job? = null,
    ) {
        val way = Way()
    }

    /** One stay in one room. Main thread. */
    private inner class Room(val roomId: String, val kind: String) : RoomSignaling.Listener {
        val signaling = RoomSignaling(roomId, Graph.server, scope, ::log).also { it.listener = this }
        val members = LinkedHashMap<String, Member>()
        val links = HashMap<String, Link>()
        val knocks = HashMap<String, Job>()
        var me = Graph.account.uid.orEmpty()
        var ice: List<PeerConnection.IceServer> = emptyList()
        var micSource: AudioSource? = null
        var micTrack: AudioTrack? = null
        val lowData = Graph.sound.current.lowData
        val jobs = mutableListOf<Job>()
        var welcomed = false
        var everyoneLeft: Job? = null
        var hadCompany = false
        var ended = false
        var location: LocationListener? = null
        var lastFix: RoomPosition? = null
        val way = Way()
        var lastGpsAt = 0L
        var lastPosSentAt = 0L
        /** This phone switched networks: renew every connection once the server is back. */
        var restartLinks = false
        /** The last person to go said goodbye (rather than vanishing). */
        var lastLeftOnPurpose = false

        val isRide: Boolean get() = kind == RoomView.KIND_RIDE

        fun launch(block: suspend CoroutineScope.() -> Unit): Job {
            jobs.removeAll { it.isCompleted }
            return scope.launch(block = block).also { jobs += it }
        }

        override fun onWelcome(you: String, room: RoomView, peers: List<String>) = welcome(this, you, room, peers)

        override fun onJoined(uid: String, name: String) = joined(this, uid, name)

        override fun onLeft(uid: String) = left(this, uid)

        override fun onRoom(room: RoomView) {
            if (ended) return
            mergeMembers(this, room)
            publish(this)
        }

        override fun onSignal(from: String, data: JSONObject) = signal(this, from, data)

        override fun onConnected(connected: Boolean) {
            if (!ended) _state.update { it?.takeIf { s -> s.roomId == roomId }?.copy(online = connected) ?: it }
        }

        override fun onClosed(why: RoomSignaling.Closed) {
            val what = if (isRide) "ride" else "call"
            // Over for good: its invitation is no use any more (a full room may have space later).
            if (why != RoomSignaling.Closed.FULL) dismissInvite(roomId)
            finish(
                this,
                when (why) {
                    RoomSignaling.Closed.ENDED -> "The group $what is over"
                    RoomSignaling.Closed.FULL -> "The group $what is full (6 people at most)"
                    RoomSignaling.Closed.GONE -> "This group $what is over"
                },
            )
        }
    }

    /** The audio connection with one person, made by whichever of the two has the smaller id. */
    private inner class Link(val room: Room, val uid: String, val pcId: String) {
        var pc: PeerConnection? = null
        var control: CallControl? = null
        val negotiation = Mutex()
        val remoteQueue = mutableListOf<IceCandidate>()
        val localQueue = mutableListOf<IceCandidate>()
        var remoteSet = false
        var sendCandidates = false
        var localRev = 0
        var answeredRev = 0
        var remoteRev = 0
        var state = LinkState.CONNECTING
        var connectedOnce = false
        var helloSent = false
        var repair: Job? = null
        var watchdog: Job? = null
        var lastRestartAt = 0L
        val createdAt = SystemClock.elapsedRealtime()
        var closed = false
        /** Everything that uses [pc]: cancelled before it is disposed. */
        val jobs = mutableListOf<Job>()

        /** This phone makes the offers for this pair. */
        val offerer: Boolean get() = room.me < uid

        /** Just made, or just restarted, and not connected yet: give it time before starting over. */
        val fresh: Boolean
            get() {
                if (state == LinkState.CONNECTED) return false
                val now = SystemClock.elapsedRealtime()
                return now - createdAt < IN_FLIGHT_MS || now - lastRestartAt < IN_FLIGHT_MS
            }

        fun launch(block: suspend CoroutineScope.() -> Unit): Job {
            jobs.removeAll { it.isCompleted }
            return room.launch(block).also { jobs += it }
        }
    }

    // ---------------------------------------------------------------- joining and leaving

    /** Starts a group call or ride with [invite] (uids). Returns why it couldn't, or null. */
    suspend fun create(kind: String, name: String?, invite: List<String>): String? {
        blocker()?.let { return it }
        val roomId = CallSignaling.newCallId()
        val view = try {
            Graph.server.createRoom(roomId, kind, name, invite)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("Couldn't start a group ${kindOf(kind)}: ${e.message}")
            return "Couldn't start it: ${friendly(e)}"
        }
        return join(view.roomId, view.kind, view.name, view.createdBy, view.members)
    }

    /** Joins from an invitation. Returns why it couldn't, or null. */
    fun accept(invite: RoomInvite): String? = join(invite.roomId, invite.kind, invite.name, invite.from, null)

    /** Joins the room [roomId]. Returns why it couldn't, or null. */
    fun join(roomId: String, kind: String, name: String?, createdBy: String, members: List<RoomMember>?): String? {
        val current = _state.value
        if (current != null && current.phase != RoomPhase.ENDED && current.roomId == roomId) return null
        blocker()?.let { return it }
        val me = Graph.account.uid ?: return "You're not signed in."
        // Stop the ringing; the invitation itself stays (hidden while you're in), to join again after leaving.
        RoomNotifications.cancelInvite(app, roomId)

        val r = Room(roomId, kind)
        r.me = me
        members?.filter { it.uid != me }?.forEach { r.members[it.uid] = Member(it.name, joined = it.joined) }
        room = r
        val sharing = kind == RoomView.KIND_RIDE && Locator.hasPermission(app) && Graph.ride.prefs.current.shareInGroup
        _state.value = RoomState(
            roomId, kind, name, createdBy, RoomPhase.JOINING,
            sharing = sharing, lowData = r.lowData, myLine = r.way.line.takeIf { r.isRide },
        )
        publish(r)
        if (!RoomService.start(app)) {
            room = null
            _state.value = null
            return "Android didn't let it start. Try again with the app open."
        }
        log("Joining the group ${kindOf(kind)}")
        network.start()
        r.launch {
            try {
                Graph.calls.stopLabTest()
                if (r.ended) return@launch
                router.start()
                watchRoute(r)
                r.ice = Graph.server.iceServers()
                withContext(Dispatchers.Default) { engine.factory() }
                if (r.ended) return@launch
                val (source, track) = engine.createMic()
                r.micSource = source
                r.micTrack = track
                track.setEnabled(_state.value?.muted != true)
                startTalkMeter(r)
                keepIceFresh(r)
                if (sharing) startLocation(r)
                r.signaling.connect()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Couldn't join: ${e.message}")
                finish(r, "Couldn't join: ${friendly(e)}")
            }
        }
        return null
    }

    /** Leaves the group call or ride. */
    fun leave() {
        val r = room ?: return
        // Goodbye straight to each phone, so they don't wait to see whether you're only reconnecting.
        broadcast(r, CallControl.bye())
        r.signaling.leave()
        finish(r, "You left", flushMs = BYE_FLUSH_MS)
    }

    /** Asks more people in (any member may). Returns why it couldn't, or null. */
    suspend fun invite(uids: List<String>): String? {
        val r = room ?: return "You're not in a group ride."
        if (uids.isEmpty()) return null
        return try {
            val view = Graph.server.inviteToRoom(r.roomId, uids)
            if (!r.ended) {
                mergeMembers(r, view)
                publish(r)
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Couldn't invite them: ${friendly(e)}"
        }
    }

    fun setMuted(muted: Boolean) {
        val r = room ?: return
        r.micTrack?.setEnabled(!muted)
        _state.update { it?.copy(muted = muted) }
        r.links.values.forEach { it.control?.send(CallControl.mute(muted)) }
        log(if (muted) "Mic muted" else "Mic unmuted")
    }

    /** Rides: share where you are with the group, or stop. Returns why it can't, or null. */
    fun setSharing(on: Boolean): String? {
        val r = room ?: return null
        if (on && !Locator.hasPermission(app)) return "Allow location for $APP_NAME first."
        Graph.ride.prefs.update { it.copy(shareInGroup = on) }
        _state.update { it?.copy(sharing = on, me = if (on) it.me else null) }
        if (on) {
            startLocation(r)
            RoomService.refresh(app) // so Android lets it read the location with the screen off
        } else {
            stopLocation(r)
            broadcast(r, CallControl.pos(null, null, null, null, null, 0))
        }
        return null
    }

    /** Why you can't join a room right now, or null. */
    private fun blocker(): String? {
        if (active) return "You're already in a group $kindName. Leave it first."
        val call = Graph.calls.state.value
        if (call != null && call.phase != CallPhase.ENDED) return "You're on a call. Hang up first."
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return "$APP_NAME needs the microphone for group calls and rides."
        }
        if (Graph.account.uid == null) return "You're not signed in."
        return null
    }

    /** Releases everything. Safe to call more than once. [flushMs]: time for last messages to go out first. */
    private fun finish(r: Room, reason: String, flushMs: Long = 0L) {
        if (r.ended) return
        r.ended = true
        log("Group ${kindOf(r.kind)} over: $reason")
        val links = r.links.values.toList()
        r.links.clear()
        // Marked first: a job woken by its cancellation must find its connection already gone.
        links.forEach { it.closed = true }
        // Copies: on the main thread a cancelled job can run (and finish) inside cancel().
        r.jobs.toList().forEach { it.cancel() }
        r.jobs.clear()
        r.knocks.values.toList().forEach { it.cancel() }
        r.knocks.clear()
        r.signaling.close()
        stopLocation(r)
        if (room === r) {
            room = null
            network.stop()
        }
        router.stop()

        val pcs = links.mapNotNull { link ->
            link.jobs.toList().forEach { it.cancel() }
            link.jobs.clear()
            link.repair?.cancel()
            link.watchdog?.cancel()
            // With a goodbye still to send, the side channel closes along with its connection.
            if (flushMs == 0L) link.control?.close()
            link.pc.also { link.pc = null }
        }
        r.members.values.toList().forEach { it.grace?.cancel() }
        val track = r.micTrack
        val source = r.micSource
        r.micTrack = null
        r.micSource = null
        track?.setEnabled(false)
        // Order matters: the connections first, then the mic track, then its source.
        val dispose = Runnable {
            pcs.forEach { runCatching { it.dispose() } }
            runCatching { track?.dispose() }
            runCatching { source?.dispose() }
        }
        if (flushMs > 0L) {
            main.postDelayed({
                links.forEach { it.control?.close() }
                disposer.execute(dispose)
            }, flushMs)
        } else {
            disposer.execute(dispose)
        }
        _state.update {
            if (it?.roomId != r.roomId) {
                it
            } else {
                it.copy(phase = RoomPhase.ENDED, endReason = reason, peers = it.peers.map { p -> p.copy(link = null, talking = false) })
            }
        }
        scope.launch {
            delay(ENDED_LINGER_MS)
            _state.update { if (it?.roomId == r.roomId && it.phase == RoomPhase.ENDED) null else it }
        }
    }

    // ---------------------------------------------------------------- invitations

    /** A "room" push (any thread): someone asked you into a group call or ride. */
    fun onInvite(data: Map<String, String>) {
        val roomId = data["roomId"] ?: return
        val kind = data["kind"]?.takeIf { it == RoomView.KIND_CALL || it == RoomView.KIND_RIDE } ?: RoomView.KIND_RIDE
        val from = data["sender"].orEmpty()
        val fromName = data["fromName"].orEmpty().ifBlank { "Someone" }
        val sentAt = data["sentAt"]?.toLongOrNull()
        scope.launch {
            if (from == Graph.account.uid) return@launch
            val age = sentAt?.let { System.currentTimeMillis() - it }
            val maxAge = if (kind == RoomView.KIND_CALL) CALL_INVITE_MS else RIDE_INVITE_MS
            if (age != null && age > maxAge) return@launch
            if (active && _state.value?.roomId == roomId) return@launch
            val invite = RoomInvite(roomId, kind, data["name"]?.ifBlank { null }, from, fromName, System.currentTimeMillis())
            _invites.update { list -> (list.filter { it.roomId != roomId } + invite).takeLast(MAX_INVITES) }
            RoomNotifications.showInvite(app, invite)
            log("$fromName invited you to a group ${kindOf(kind)}")
            scope.launch {
                delay(maxAge - (age ?: 0L).coerceAtLeast(0L))
                if (_invites.value.any { it.roomId == roomId && it.receivedAt == invite.receivedAt }) dismissInvite(roomId)
            }
            if (Graph.ride.state.value.active) {
                Graph.speaker.say(
                    if (invite.isRide) "$fromName asks you to ride together. Open $APP_NAME to join." else "$fromName is calling a group.",
                    urgent = kind == RoomView.KIND_CALL,
                )
            }
        }
    }

    fun dismissInvite(roomId: String) {
        _invites.update { list -> list.filter { it.roomId != roomId } }
        RoomNotifications.cancelInvite(app, roomId)
    }

    // ---------------------------------------------------------------- the room's server messages

    private fun welcome(r: Room, you: String, view: RoomView, peers: List<String>) {
        if (r.ended) return
        if (you.isNotEmpty()) r.me = you
        mergeMembers(r, view)
        val here = peers.toSet()
        val first = !r.welcomed
        r.welcomed = true
        _state.update {
            it?.takeIf { s -> s.roomId == r.roomId }?.copy(
                phase = RoomPhase.IN,
                joinedAt = it.joinedAt ?: SystemClock.elapsedRealtime(),
                online = true,
                name = view.name,
                createdBy = view.createdBy,
            ) ?: it
        }
        if (first) {
            log("In the group ${kindOf(r.kind)}: ${peers.size} other${if (peers.size == 1) "" else "s"} here")
            cue(joined = true)
        }
        // The server's list is who can get messages now. Anyone else left while this phone was
        // away, unless their voice still came through (they may be reconnecting too).
        for ((uid, m) in r.members.toList()) {
            when {
                uid in here -> back(m)
                first -> m.joined = false // not here when this phone arrived
                m.joined -> left(r, uid)
            }
        }
        val restart = r.restartLinks
        r.restartLinks = false
        for (uid in peers) {
            val l = r.links[uid]
            if (restart && l != null && l.remoteSet) {
                // This phone switched networks: find a new path for each connection (an ICE restart).
                if (l.offerer) {
                    l.lastRestartAt = 0L
                    sendOffer(l, restart = true)
                } else {
                    r.signaling.signal(uid, JSONObject().put("type", "restart").put("pc", l.pcId))
                }
            } else {
                connectTo(r, uid)
            }
        }
        publish(r)
        checkCompany(r)
    }

    private fun joined(r: Room, uid: String, name: String) {
        if (r.ended || uid == r.me) return
        val m = r.members.getOrPut(uid) { Member(name) }
        if (name.isNotBlank()) m.name = name
        // Still counted in: only their connection to the server blinked.
        val returning = m.joined
        back(m)
        if (!returning) {
            log("${m.name} joined")
            cue(joined = true)
        }
        // They start the connection too (from their welcome); whichever comes first is used.
        val l = r.links[uid]
        if (l == null || (l.state != LinkState.CONNECTED && !l.fresh)) {
            if (r.me < uid) newOffer(r, uid) else knock(r, uid)
        }
        publish(r)
        checkCompany(r)
    }

    /** The server says [uid] is gone: really gone, or their connection to it dropped for a moment. */
    private fun left(r: Room, uid: String) {
        if (r.ended) return
        val m = r.members[uid] ?: return
        if (!m.joined) return // their goodbye came first, or this is the same news twice
        m.offline = true
        if (r.links[uid]?.connectedOnce == true) {
            // Their voice was coming through: maybe a network switch. Give them a moment.
            watchAway(r, uid, m)
            return
        }
        gone(r, uid, onPurpose = false)
    }

    /** Takes [uid] out if they're still away from the server, with no voice, after a while. */
    private fun watchAway(r: Room, uid: String, m: Member) {
        if (m.grace?.isActive == true) return
        m.grace = r.launch {
            delay(AWAY_GRACE_MS)
            m.grace = null
            if (m.offline && m.joined && r.links[uid]?.state != LinkState.CONNECTED) gone(r, uid, onPurpose = false)
        }
    }

    /** On the server's list (again). */
    private fun back(m: Member) {
        m.offline = false
        m.grace?.cancel()
        m.grace = null
        m.joined = true
    }

    /** [uid] left: [onPurpose] if they said goodbye. */
    private fun gone(r: Room, uid: String, onPurpose: Boolean) {
        val m = r.members[uid] ?: return
        m.grace?.cancel()
        m.grace = null
        if (!m.joined) return
        m.joined = false
        m.offline = false
        m.talking = false
        m.muted = false
        m.position = null
        r.lastLeftOnPurpose = onPurpose
        log("${m.name} left")
        cue(joined = false)
        closeLink(r, uid)
        r.knocks.remove(uid)?.cancel()
        publish(r)
        checkCompany(r)
    }

    private fun mergeMembers(r: Room, view: RoomView) {
        for (member in view.members) {
            if (member.uid == r.me) continue
            val m = r.members.getOrPut(member.uid) { Member(member.name) }
            if (member.name.isNotBlank()) m.name = member.name
        }
    }

    /**
     * A group call ends when everyone else has left, or when nobody came; a ride waits much
     * longer (people join on the way) before giving up.
     */
    private fun checkCompany(r: Room) {
        val company = r.members.values.any { it.joined }
        if (company) {
            r.hadCompany = true
            r.everyoneLeft?.cancel()
            r.everyoneLeft = null
            return
        }
        if (r.everyoneLeft?.isActive == true) return
        val wait = when {
            r.isRide -> RIDE_ALONE_MS
            // A goodbye: they're not coming back. Otherwise they may only be reconnecting.
            r.hadCompany -> if (r.lastLeftOnPurpose) CALL_EMPTY_MS else CALL_LOST_MS
            else -> CALL_NOBODY_MS
        }
        r.everyoneLeft = r.launch {
            delay(wait)
            if (r.members.values.none { it.joined }) {
                r.signaling.leave()
                finish(r, if (r.hadCompany) "Everyone else left" else "No one joined")
            }
        }
    }

    // ---------------------------------------------------------------- connections between phones

    /** Makes sure there's a connection with [uid] (they're in the room). */
    private fun connectTo(r: Room, uid: String) {
        if (uid == r.me) return
        val link = r.links[uid]
        if (link != null && (link.state == LinkState.CONNECTED || link.fresh)) return
        if (r.me < uid) {
            // A connection that never got its answer can't be restarted: start a fresh one.
            if (link != null && link.remoteSet) sendOffer(link, restart = true) else newOffer(r, uid)
        } else {
            knock(r, uid)
        }
    }

    /**
     * Asks [uid] (the one who makes offers for this pair) for a fresh connection, and again
     * every few seconds until their offer comes; from then on the connection's own watchdog
     * takes over.
     */
    private fun knock(r: Room, uid: String) {
        r.signaling.signal(uid, JSONObject().put("type", "knock"))
        r.knocks.remove(uid)?.cancel()
        r.knocks[uid] = r.launch {
            while (isActive) {
                delay(KNOCK_RETRY_MS)
                if (r.members[uid]?.joined != true || r.links[uid] != null) return@launch
                r.signaling.signal(uid, JSONObject().put("type", "knock"))
            }
        }
    }

    private fun signal(r: Room, from: String, data: JSONObject) {
        if (r.ended || from == r.me) return
        when (data.str("type")) {
            // One on its way already (their knock crossed our offer): let it arrive.
            "knock" -> if (r.me < from && r.links[from]?.fresh != true) newOffer(r, from)
            "restart" -> if (r.me < from) {
                val link = r.links[from]
                if (link != null && link.pcId == data.str("pc") && link.remoteSet) {
                    sendOffer(link, restart = true)
                } else if (link?.fresh != true) {
                    // Not one this phone can restart (gone, or never set up): a fresh one instead.
                    newOffer(r, from)
                }
            }
            "offer" -> onOffer(r, from, data)
            "answer" -> onAnswer(r, from, data)
            "cand" -> onRemoteCandidate(r, from, data)
        }
    }

    /** This phone offers a brand-new connection to [uid] (replacing any old one). */
    private fun newOffer(r: Room, uid: String) {
        closeLink(r, uid)
        val link = createLink(r, uid, newPcId()) ?: return
        sendOffer(link, restart = false)
    }

    private fun createLink(r: Room, uid: String, pcId: String): Link? {
        val track = r.micTrack ?: return null
        val link = Link(r, uid, pcId)
        val pc = try {
            engine.createPeer(r.ice, observer(link))
        } catch (e: Exception) {
            log("Couldn't connect to ${nameOf(r, uid)}: ${e.message}")
            return null
        }
        link.pc = pc
        // Before the offer/answer, so the side channel is part of it.
        link.control = CallControl(pc, onMessage = { onControl(link, it) }, onOpen = { onControlOpen(link) })
        pc.addTrack(track, listOf("audio-router"))
        r.links[uid] = link
        // An offer or answer lost on the way (the server connection dropped just then) would
        // leave the pair waiting forever: start over if it hasn't connected in a while.
        link.watchdog = link.launch {
            while (isActive) {
                delay(SETUP_TIMEOUT_MS)
                if (link.closed || link.connectedOnce || r.links[uid] !== link || r.members[uid]?.joined != true) return@launch
                log("Still connecting with ${nameOf(r, uid)}: starting over")
                if (link.offerer) {
                    newOffer(r, uid)
                    return@launch
                }
                knock(r, uid)
            }
        }
        publish(r)
        return link
    }

    private fun sendOffer(link: Link, restart: Boolean) {
        val r = link.room
        val pc = link.pc ?: return
        link.launch {
            try {
                link.negotiation.withLock {
                    if (link.closed) return@withLock
                    if (restart) {
                        if (!link.remoteSet) return@withLock // the first offer is still waiting for its answer
                        val now = SystemClock.elapsedRealtime()
                        if (now - link.lastRestartAt < RESTART_MIN_GAP_MS) return@withLock
                        link.lastRestartAt = now
                        log("Reconnecting with ${nameOf(r, link.uid)}")
                        pc.restartIce()
                    }
                    link.sendCandidates = false
                    val created = pc.createOfferAwait()
                    if (link.closed) return@withLock
                    val tuned = SessionDescription(created.type, Sdp.tuneOpus(created.description, r.lowData))
                    pc.setLocalAwait(tuned)
                    if (link.closed) return@withLock
                    link.localRev++
                    r.signaling.signal(
                        link.uid,
                        JSONObject().put("type", "offer").put("pc", link.pcId).put("rev", link.localRev).put("sdp", tuned.description),
                    )
                    flushLocal(link)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Couldn't make an offer for ${nameOf(r, link.uid)}: ${e.message}")
            }
        }
    }

    private fun onOffer(r: Room, from: String, data: JSONObject) {
        val pcId = data.str("pc") ?: return
        val sdp = data.str("sdp") ?: return
        val rev = data.optInt("rev")
        var link = r.links[from]
        if (link == null || link.pcId != pcId) {
            if (rev > 1) {
                // A restart of a connection this phone no longer has: it can't be picked up
                // again (its encryption was set up with the old one), so ask for a fresh one.
                closeLink(r, from)
                knock(r, from)
                return
            }
            // A new connection from them: whatever we had is gone on their side.
            closeLink(r, from)
            link = createLink(r, from, pcId) ?: return
        }
        r.knocks.remove(from)?.cancel()
        val l = link
        l.launch {
            try {
                l.negotiation.withLock {
                    val pc = l.pc
                    if (l.closed || pc == null || rev <= l.remoteRev) return@withLock
                    pc.setRemoteAwait(SessionDescription(SessionDescription.Type.OFFER, remoteSdp(r, sdp)))
                    if (l.closed) return@withLock
                    l.remoteRev = rev
                    l.remoteSet = true
                    flushRemote(l)
                    l.sendCandidates = false
                    val created = pc.createAnswerAwait()
                    if (l.closed) return@withLock
                    val tuned = SessionDescription(created.type, Sdp.tuneOpus(created.description, r.lowData))
                    pc.setLocalAwait(tuned)
                    if (l.closed) return@withLock
                    r.signaling.signal(from, JSONObject().put("type", "answer").put("pc", pcId).put("rev", rev).put("sdp", tuned.description))
                    flushLocal(l)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Couldn't answer ${nameOf(r, from)}: ${e.message}")
            }
        }
    }

    private fun onAnswer(r: Room, from: String, data: JSONObject) {
        val l = r.links[from] ?: return
        if (l.pcId != data.str("pc")) return
        val sdp = data.str("sdp") ?: return
        val rev = data.optInt("rev")
        l.launch {
            try {
                l.negotiation.withLock {
                    val pc = l.pc
                    // Only the answer to our latest offer fits.
                    if (l.closed || pc == null || rev != l.localRev || rev <= l.answeredRev) return@withLock
                    pc.setRemoteAwait(SessionDescription(SessionDescription.Type.ANSWER, remoteSdp(r, sdp)))
                    if (l.closed) return@withLock
                    l.answeredRev = rev
                    if (!l.remoteSet) {
                        l.remoteSet = true
                        flushRemote(l)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Couldn't use ${nameOf(r, from)}'s answer: ${e.message}")
            }
        }
    }

    private fun onRemoteCandidate(r: Room, from: String, data: JSONObject) {
        val l = r.links[from] ?: return
        if (l.pcId != data.str("pc")) return
        val candidate = IceCandidate(data.str("mid").orEmpty(), data.optInt("idx"), data.str("c") ?: return)
        if (!l.remoteSet) {
            l.remoteQueue += candidate
            return
        }
        l.launch {
            l.negotiation.withLock { if (!l.closed) l.pc?.addIceCandidate(candidate) }
        }
    }

    private fun onLocalCandidate(l: Link, candidate: IceCandidate) {
        if (l.closed) return
        if (l.sendCandidates) sendCandidate(l, candidate) else l.localQueue += candidate
    }

    private fun sendCandidate(l: Link, candidate: IceCandidate) {
        l.room.signaling.signal(
            l.uid,
            JSONObject()
                .put("type", "cand")
                .put("pc", l.pcId)
                .put("mid", candidate.sdpMid.orEmpty())
                .put("idx", candidate.sdpMLineIndex)
                .put("c", candidate.sdp),
        )
    }

    /** After this phone's offer/answer went out: its network candidates may follow. */
    private fun flushLocal(l: Link) {
        l.sendCandidates = true
        l.localQueue.forEach { sendCandidate(l, it) }
        l.localQueue.clear()
    }

    /** Call with [Link.negotiation] held, right after the remote description is set. */
    private fun flushRemote(l: Link) {
        val pc = l.pc ?: return
        l.remoteQueue.forEach { pc.addIceCandidate(it) }
        l.remoteQueue.clear()
    }

    private fun remoteSdp(r: Room, sdp: String): String = if (r.lowData) Sdp.limitSending(sdp) else sdp

    private fun observer(l: Link) = object : PeerConnection.Observer {
        override fun onSignalingChange(newState: PeerConnection.SignalingState?) = Unit

        override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) = Unit

        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit

        override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) = Unit

        override fun onIceCandidate(candidate: IceCandidate?) {
            if (candidate != null) scope.launch { onLocalCandidate(l, candidate) }
        }

        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit

        override fun onAddStream(stream: MediaStream?) = Unit

        override fun onRemoveStream(stream: MediaStream?) = Unit

        override fun onDataChannel(channel: DataChannel?) = Unit

        override fun onRenegotiationNeeded() = Unit

        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
            if (newState != null) scope.launch { onLinkState(l, newState) }
        }
    }

    private fun onLinkState(l: Link, connection: PeerConnection.PeerConnectionState) {
        val r = l.room
        if (l.closed || r.ended || r.links[l.uid] !== l) return
        when (connection) {
            PeerConnection.PeerConnectionState.CONNECTED -> {
                if (l.state != LinkState.CONNECTED) log("Connected with ${nameOf(r, l.uid)}")
                l.state = LinkState.CONNECTED
                l.connectedOnce = true
                l.watchdog?.cancel()
                l.watchdog = null
                l.repair?.cancel()
                l.repair = null
                r.knocks.remove(l.uid)?.cancel()
                publish(r)
            }
            PeerConnection.PeerConnectionState.DISCONNECTED, PeerConnection.PeerConnectionState.FAILED -> {
                l.state = if (l.connectedOnce) LinkState.RECONNECTING else LinkState.CONNECTING
                publish(r)
                // Gone from the server too: give them a moment, then take them out.
                r.members[l.uid]?.let { m -> if (m.offline && m.joined) watchAway(r, l.uid, m) }
                // Not set up yet: the watchdog starts over if it doesn't come.
                if (!l.connectedOnce || l.repair?.isActive == true) return
                val failed = connection == PeerConnection.PeerConnectionState.FAILED
                l.repair = l.launch {
                    delay(if (failed) 0 else RESTART_DELAY_MS)
                    var tries = 0
                    while (isActive && !l.closed && l.state != LinkState.CONNECTED) {
                        when {
                            l.offerer && tries < RESTARTS_BEFORE_NEW -> sendOffer(l, restart = true)
                            l.offerer -> {
                                // New network paths didn't help: a whole new connection.
                                newOffer(r, l.uid)
                                return@launch
                            }
                            tries == 0 -> r.signaling.signal(l.uid, JSONObject().put("type", "restart").put("pc", l.pcId))
                            // They haven't fixed it: ask for a fresh connection instead.
                            else -> r.signaling.signal(l.uid, JSONObject().put("type", "knock"))
                        }
                        tries++
                        delay(RESTART_RETRY_MS)
                    }
                }
            }
            else -> Unit
        }
    }

    private fun closeLink(r: Room, uid: String) {
        val l = r.links.remove(uid) ?: return
        l.closed = true
        // Nothing may touch the connection once it's being disposed (its jobs never resume after this).
        l.jobs.toList().forEach { it.cancel() }
        l.jobs.clear()
        l.repair?.cancel()
        l.watchdog?.cancel()
        l.control?.close()
        val pc = l.pc
        l.pc = null
        if (pc != null) disposer.execute { runCatching { pc.dispose() } }
        publish(r)
    }

    /**
     * This phone switched networks: reconnect to the server, then (in [welcome], once messages
     * can get through again) find a new path for every connection.
     */
    private fun onNetworkChanged() {
        val r = room ?: return
        if (r.ended) return
        log("Network changed: reconnecting the group")
        Graph.server.dropConnections()
        r.restartLinks = true
        r.signaling.reconnectNow()
    }

    // ---------------------------------------------------------------- the side channel

    private fun onControlOpen(l: Link) {
        val r = l.room
        if (l.closed || r.ended || l.helloSent) return
        l.helloSent = true
        l.control?.send(CallControl.hi(muted = _state.value?.muted == true, riding = Graph.ride.state.value.active))
        val fix = r.lastFix
        if (r.isRide && _state.value?.sharing == true && fix != null) {
            l.control?.send(CallControl.pos(fix.lat, fix.lng, fix.accuracyM, fix.speedMps, fix.bearing, fix.atMs))
        }
    }

    private fun onControl(l: Link, msg: JSONObject) {
        val r = l.room
        if (l.closed || r.ended) return
        val m = r.members[l.uid] ?: return
        when (msg.str("t")) {
            "bye" -> {
                gone(r, l.uid, onPurpose = true)
                return
            }
            "hi" -> m.muted = msg.optBoolean("muted")
            "mute" -> m.muted = msg.optBoolean("on")
            "pos" -> m.position = if (msg.optBoolean("off") || !msg.has("lat")) {
                null
            } else {
                RoomPosition(
                    lat = msg.optDouble("lat"),
                    lng = msg.optDouble("lng"),
                    accuracyM = msg.optDouble("acc").takeIf { !it.isNaN() }?.toFloat(),
                    speedMps = msg.optDouble("spd").takeIf { !it.isNaN() }?.toFloat(),
                    bearing = msg.optDouble("brg").takeIf { !it.isNaN() }?.toFloat(),
                    atMs = msg.optLong("at", System.currentTimeMillis()),
                ).takeIf { it.lat in -90.0..90.0 && it.lng in -180.0..180.0 }?.also(m.way::add)
            }
            else -> return
        }
        publish(r)
    }

    private fun broadcast(r: Room, json: JSONObject) {
        r.links.values.forEach { it.control?.send(json) }
    }

    // ---------------------------------------------------------------- location (rides)

    @SuppressLint("MissingPermission")
    private fun startLocation(r: Room) {
        if (r.location != null || !r.isRide || !Locator.hasPermission(app)) return
        val manager = app.getSystemService(LocationManager::class.java) ?: return
        // An object, not a lambda: before Android 11 the other three methods have no default.
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) = onFix(r, location)

            override fun onProviderEnabled(provider: String) = Unit

            override fun onProviderDisabled(provider: String) = Unit

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        r.location = listener
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            if (runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false)) {
                runCatching { manager.requestLocationUpdates(provider, LOCATION_EVERY_MS, 0f, listener, Looper.getMainLooper()) }
            }
        }
        Locator.lastKnown(app)?.let { fix ->
            if (fix.ageNowMs < MAX_START_FIX_AGE_MS) {
                setMyPosition(r, RoomPosition(fix.lat, fix.lng, fix.accuracyM, fix.speedMps, fix.bearing, fix.atMs))
            }
        }
    }

    private fun stopLocation(r: Room) {
        val listener = r.location ?: return
        r.location = null
        runCatching { app.getSystemService(LocationManager::class.java)?.removeUpdates(listener) }
    }

    private fun onFix(r: Room, location: Location) {
        if (r.ended || r.location == null) return
        val now = SystemClock.elapsedRealtime()
        if (location.provider == LocationManager.GPS_PROVIDER) {
            r.lastGpsAt = now
        } else if (now - r.lastGpsAt < PREFER_GPS_MS) {
            return // a rough network fix while the GPS is working: keep the GPS one
        }
        val fix = Locator.toFix(location)
        setMyPosition(r, RoomPosition(fix.lat, fix.lng, fix.accuracyM, fix.speedMps, fix.bearing, fix.atMs))
    }

    private fun setMyPosition(r: Room, pos: RoomPosition) {
        r.lastFix = pos
        r.way.add(pos)
        _state.update { it?.takeIf { s -> s.roomId == r.roomId && s.sharing }?.copy(me = pos) ?: it }
        val now = SystemClock.elapsedRealtime()
        if (now - r.lastPosSentAt >= SEND_POSITION_EVERY_MS) {
            r.lastPosSentAt = now
            broadcast(r, CallControl.pos(pos.lat, pos.lng, pos.accuracyM, pos.speedMps, pos.bearing, pos.atMs))
        }
    }

    // ---------------------------------------------------------------- background work

    private fun watchRoute(r: Room) {
        r.launch {
            while (isActive) {
                router.refreshActual()
                val route = router.status.value
                engine.cleaner.speakerphone =
                    (route.actualOutput ?: route.output)?.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                delay(1000)
            }
        }
    }

    /** New connections later in a long ride need fresh relay credentials. */
    private fun keepIceFresh(r: Room) {
        r.launch {
            while (isActive) {
                delay(ICE_REFRESH_MS)
                r.ice = runCatching { Graph.server.iceServers() }.getOrDefault(r.ice)
            }
        }
    }

    /** Who's talking, from each connection's incoming audio level. */
    private fun startTalkMeter(r: Room) {
        r.launch {
            while (isActive) {
                delay(TALK_EVERY_MS)
                for (l in r.links.values.toList()) {
                    val pc = l.pc ?: continue
                    if (l.state != LinkState.CONNECTED) continue
                    pc.getStats { report ->
                        val inbound = report.statsMap.values.firstOrNull { it.type == "inbound-rtp" && it.members["kind"] == "audio" }
                        val level = (inbound?.members?.get("audioLevel") as? Number)?.toDouble() ?: 0.0
                        scope.launch { onLevel(r, l, level) }
                    }
                }
            }
        }
    }

    private fun onLevel(r: Room, l: Link, level: Double) {
        if (r.ended || l.closed) return
        val m = r.members[l.uid] ?: return
        val now = SystemClock.elapsedRealtime()
        if (level >= TALK_LEVEL) m.loudAt = now
        val talking = now - m.loudAt < TALK_HOLD_MS
        if (talking != m.talking) {
            m.talking = talking
            publish(r)
        }
    }

    /** A short tone in your ears when someone joins or leaves (no talking over the group). */
    private fun cue(joined: Boolean) {
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_VOICE_CALL, 50)
            tone.startTone(if (joined) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_NACK, 250)
            main.postDelayed({ runCatching { tone.release() } }, 600)
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun publish(r: Room) {
        if (r.ended) return
        val peers = r.members.map { (uid, m) ->
            RoomPeer(
                uid = uid,
                name = m.name.ifBlank { "Someone" },
                joined = m.joined,
                link = r.links[uid]?.state,
                muted = m.muted,
                talking = m.talking,
                position = m.position,
                line = m.way.line.takeIf { r.isRide },
            )
        }.sortedWith(compareByDescending<RoomPeer> { it.joined }.thenBy { it.name.lowercase() })
        _state.update { it?.takeIf { s -> s.roomId == r.roomId && s.phase != RoomPhase.ENDED }?.copy(peers = peers) ?: it }
    }

    private fun nameOf(r: Room, uid: String): String = r.members[uid]?.name?.ifBlank { null } ?: "someone"

    private fun newPcId(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(9).also(random::nextBytes))

    private fun kindOf(kind: String) = if (kind == RoomView.KIND_CALL) "call" else "ride"

    private fun friendly(e: Exception): String = when (e) {
        is ServerError -> when (e.code) {
            "room_full" -> "it's full (6 people at most)."
            "no_such_room" -> "it's over."
            "not_a_member" -> "you're not invited."
            else -> "the server said ${e.code}."
        }
        is IOException -> "no connection to the server."
        else -> e.message ?: e.javaClass.simpleName
    }

    fun log(message: String) = Graph.calls.log("Group: $message")

    private companion object {
        const val ENDED_LINGER_MS = 2_000L
        const val CALL_INVITE_MS = 60_000L
        const val RIDE_INVITE_MS = 30 * 60_000L
        const val MAX_INVITES = 5
        const val CALL_NOBODY_MS = 60_000L
        const val CALL_EMPTY_MS = 3_000L
        const val CALL_LOST_MS = 20_000L
        const val RIDE_ALONE_MS = 30 * 60_000L
        const val AWAY_GRACE_MS = 10_000L
        const val BYE_FLUSH_MS = 300L
        const val KNOCK_RETRY_MS = 10_000L
        const val IN_FLIGHT_MS = 8_000L
        const val SETUP_TIMEOUT_MS = 15_000L
        const val RESTART_DELAY_MS = 3_000L
        const val RESTART_RETRY_MS = 10_000L
        const val RESTART_MIN_GAP_MS = 4_000L
        const val RESTARTS_BEFORE_NEW = 2
        const val ICE_REFRESH_MS = 20 * 60_000L
        const val TALK_EVERY_MS = 400L
        const val TALK_LEVEL = 0.03
        const val TALK_HOLD_MS = 1_200L
        const val LOCATION_EVERY_MS = 1_000L
        const val SEND_POSITION_EVERY_MS = 1_800L
        const val PREFER_GPS_MS = 15_000L
        const val MAX_START_FIX_AGE_MS = 2 * 60_000L
    }
}
