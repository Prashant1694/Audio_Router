package com.audiorouter.live

import android.app.Application
import android.content.Context
import android.os.BatteryManager
import android.util.Log
import androidx.core.content.edit
import com.audiorouter.Graph
import com.audiorouter.call.NetworkWatcher
import com.audiorouter.chat.ChatMessage
import com.audiorouter.data.E2e
import com.audiorouter.data.LiveFollower
import com.audiorouter.data.LiveView
import com.audiorouter.data.ServerError
import com.audiorouter.data.str
import com.audiorouter.ride.track.Recording
import com.audiorouter.ride.track.RideEvent
import com.audiorouter.ride.track.RideRecorder
import com.audiorouter.ride.track.TrackPoint
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Rides shared live: yours with the people you choose, and your friends' with you.
 *
 * Your phone sends the line of your ride, sealed with a key made for this ride only. The people
 * you choose get the key in an end-to-end encrypted message, so the server passes on (and keeps
 * for people who join later) what it can't read. When the ride ends it forgets all of it.
 * Main thread only.
 */
class LiveRides(private val app: Application) {
    private val scope = Graph.appScope
    private val prefs = app.getSharedPreferences("live", Context.MODE_PRIVATE)

    private val _sharing = MutableStateFlow<Sharing?>(null)
    /** Your ride as others can follow it right now. Null: you share none. */
    val sharing: StateFlow<Sharing?> = _sharing.asStateFlow()

    private val _offers = MutableStateFlow<List<LiveOffer>?>(null)
    /** The rides you can follow right now, the newest first. Null until loaded. */
    val offers: StateFlow<List<LiveOffer>?> = _offers.asStateFlow()

    private var mine: Mine? = null
    private val changing = Mutex()
    /** The people whose watching was said aloud on this ride. */
    private val told = HashSet<String>()
    /** The ride that was (or is being) shared by itself, so that stopping it lasts. */
    private var startedFor: String? = null
    private var starting: Job? = null
    private var ending: Job? = null
    private val follows = LinkedHashMap<String, LiveFollow>()

    private val network = NetworkWatcher(app) {
        mine?.share?.reconnect()
        follows.values.forEach { it.reconnect() }
    }

    private class Mine(val saved: Saved, val share: LiveShare, val recording: Recording) {
        var watch: Job? = null
    }

    /** What has to outlast the app being closed on the way. */
    private data class Saved(val id: String, val key: String, val ride: String, val startedAt: Long, val to: List<String>) {
        fun toJson(): JSONObject = JSONObject().put("id", id).put("key", key).put("ride", ride).put("at", startedAt).put("to", JSONArray(to))

        companion object {
            fun parse(text: String): Saved? = runCatching {
                val j = JSONObject(text)
                val to = j.getJSONArray("to")
                Saved(j.getString("id"), j.getString("key"), j.getString("ride"), j.getLong("at"), List(to.length()) { to.getString(it) })
            }.getOrNull()
        }
    }

    init {
        scope.launch {
            Graph.chats.changes.onStart { emit("") }.conflate().collect {
                loadOffers()
                delay(300) // (Several changes in a row are one.)
            }
        }
    }

    // ---------------------------------------------------------------- your ride

    /**
     * Lets the people with these uids follow the ride you're on, from its start. Adds them if it's
     * shared already. Null if that worked, else why not.
     */
    suspend fun share(uids: List<String>): String? = changing.withLock {
        if (uids.isEmpty()) return "Choose at least one person."
        if (!Graph.serverReady || !Graph.account.isSignedIn) return "Sign in first."
        if (!Graph.ride.state.value.active) return "Start ride mode first."
        serverProblem()?.let { return it }
        try {
            mine?.let { return add(it, uids) }
            // The line of the ride is needed, also if your rides aren't kept otherwise.
            Graph.ride.wantLine(true)
            val recording = withTimeoutOrNull(LINE_MS) { Graph.ride.recorder.current.first { it != null } }
            if (recording == null) {
                Graph.ride.wantLine(false)
                return NO_LOCATION
            }
            val id = RideRecorder.newId()
            val key = E2e.newFileKey()
            val view = Graph.server.createLive(id, uids)
            val saved = Saved(id, key, recording.id, recording.startedAt, view.followers.map { it.uid })
            if (saved.to.isEmpty()) {
                end(saved, null)
                return "They aren't your contacts any more."
            }
            save(saved)
            startedFor = recording.id
            begin(saved, recording, view)
            saved.to.forEach { Graph.chats.sendLive(it, id, key, recording.startedAt) }
            Graph.ride.prefs.update { it.copy(liveWith = saved.to) }
            Graph.ride.log("Shared live with ${view.followers.joinToString { it.name }}")
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (mine == null) Graph.ride.wantLine(false)
            Log.w(TAG, "Couldn't share the ride", e)
            Graph.chats.friendly(e)
        }
    }

    private suspend fun add(m: Mine, uids: List<String>): String? {
        val new = uids - m.saved.to.toSet()
        if (new.isEmpty()) return null
        val view = Graph.server.addToLive(m.saved.id, new)
        val saved = m.saved.copy(to = (m.saved.to + view.followers.map { it.uid }).distinct())
        // The connection goes on; only the list of people is another one.
        val next = Mine(saved, m.share, m.recording).also { it.watch = m.watch }
        mine = next
        save(saved)
        next.share.update(view)
        (saved.to - m.saved.to.toSet()).forEach { Graph.chats.sendLive(it, saved.id, saved.key, saved.startedAt) }
        Graph.ride.prefs.update { it.copy(liveWith = (it.liveWith + new).distinct()) }
        return null
    }

    /** Someone may not follow any more. Null if that worked, else why not. */
    suspend fun remove(uid: String): String? = changing.withLock {
        val m = mine ?: return null
        try {
            val view = Graph.server.removeFromLive(m.saved.id, uid)
            val saved = m.saved.copy(to = m.saved.to - uid)
            mine = Mine(saved, m.share, m.recording).also { it.watch = m.watch }
            save(saved)
            m.share.update(view)
            Graph.chats.liveEnded(saved.id, listOf(uid), 0, 0)
            Graph.ride.prefs.update { it.copy(liveWith = it.liveWith - uid) }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Graph.chats.friendly(e)
        }
    }

    /** Stops sharing; the ride itself goes on. */
    fun stop() {
        starting?.cancel()
        scope.launch {
            changing.withLock {
                val m = mine ?: return@withLock
                Graph.ride.log("No longer shared live")
                end(m.saved, m.recording)
            }
        }
    }

    /**
     * The ride's line is being recorded, maybe again after the app was closed: goes on sharing it.
     * Or starts to, if you share every ride.
     */
    internal fun onRecording(recording: Recording) {
        if (mine?.recording?.id == recording.id) return
        val saved = load()
        if (saved != null) {
            if (saved.ride == recording.id) {
                startedFor = recording.id
                Graph.ride.wantLine(true)
                begin(saved, recording, null)
                return
            }
            scope.launch { end(saved, null) } // of an earlier ride that was cut off
        }
        val s = Graph.ride.prefs.current
        if (!s.liveEveryRide || s.liveWith.isEmpty() || startedFor == recording.id) return
        startedFor = recording.id
        starting?.cancel()
        starting = scope.launch {
            repeat(MAX_TRIES) { n ->
                val problem = share(Graph.ride.prefs.current.liveWith)
                val people = _sharing.value?.followers?.map { it.name }.orEmpty()
                if (problem == null) {
                    Graph.speaker.say("Your ride is shown live to ${people.spoken()}.")
                    return@launch
                }
                Graph.ride.log("Not shared live: $problem")
                delay((TRY_AGAIN_MS * (n + 1)).coerceAtMost(60_000))
            }
        }
    }

    /** The ride is over: sends the last of it, then the server forgets it. */
    internal suspend fun finish() {
        starting?.cancel()
        changing.withLock {
            val m = mine ?: return@withLock
            if (m.share.state.value.online) withTimeoutOrNull(LAST_PIECE_MS) { m.share.delivered() }
            end(m.saved, m.recording)
        }
    }

    /** At the app's start: a ride that was cut off and doesn't go on is over for the people who followed it. */
    internal fun tidy() {
        val saved = load()
        if (saved != null && mine == null && !Graph.ride.mayGoOn()) scope.launch { end(saved, null) } else endWaiting()
    }

    /** Signing out. */
    internal suspend fun wipe() {
        starting?.cancel()
        mine?.let { m ->
            end(m.saved, m.recording)
            withTimeoutOrNull(LAST_PIECE_MS) { ending?.join() }
        }
        follows.values.forEach { it.pause() }
        follows.clear()
        network.stop()
        prefs.edit { clear() }
        _offers.value = emptyList()
    }

    private fun begin(saved: Saved, recording: Recording, view: LiveView?) {
        val recorder = Graph.ride.recorder
        val source = object : LiveShare.Source {
            override suspend fun pieces(from: Int): List<Pair<Int, List<TrackPoint>>> = withContext(Dispatchers.IO) {
                Graph.ride.store.pieces(recording.id).filter { it.done && it.n >= from }.map { it.n to it.points }
            }
            override val current: List<TrackPoint> get() = recording.current
            override val battery: Int? get() = battery()
        }
        val share = LiveShare(
            saved.id, saved.key, scope, source,
            connect = { Graph.server.openLiveSocket(saved.id, 0, it) },
            onWatching = ::onWatching,
            onGone = { why ->
                Graph.ride.log("Live ride: ended by the server ($why)")
                scope.launch { changing.withLock { mine?.takeIf { it.saved.id == saved.id }?.let { end(it.saved, it.recording) } } }
            },
            log = Graph.ride::log,
        )
        told.clear()
        view?.let(share::update)
        recorder.onPoint = { share.moved() }
        recorder.onPiece = share::finished
        mine = Mine(saved, share, recording).also { m -> m.watch = scope.launch { share.state.collect { _sharing.value = it } } }
        share.open()
        network.start()
    }

    private fun onWatching(who: LiveFollower) {
        Graph.ride.log("${who.name} is following live")
        if (!told.add(who.uid)) return
        Graph.ride.recorder.note(RideEvent.Kind.WATCHED, who.name)
        if (Graph.ride.prefs.current.announceCallers) Graph.speaker.say("${who.name} is following your ride.")
    }

    private fun end(saved: Saved, recording: Recording?) {
        mine?.takeIf { it.saved.id == saved.id }?.let { m ->
            Graph.ride.recorder.onPoint = null
            Graph.ride.recorder.onPiece = null
            m.watch?.cancel()
            m.share.close()
            mine = null
            _sharing.value = null
            Graph.ride.wantLine(false)
            if (follows.values.none { it.state.value.connected }) network.stop()
        }
        prefs.edit {
            remove(KEY_MINE)
            putStringSet(KEY_ENDING, prefs.getStringSet(KEY_ENDING, emptySet()).orEmpty() + saved.id)
        }
        val totals = recording?.line?.totals?.value
        val last = recording?.line?.last?.t ?: 0L
        Graph.chats.liveEnded(saved.id, saved.to, totals?.distanceM?.toInt() ?: 0, (last - saved.startedAt).coerceAtLeast(0))
        endWaiting()
    }

    /** Has the server forget the rides that are over; tries again while there's no connection. */
    private fun endWaiting() {
        if (ending?.isActive == true || !Graph.serverReady) return
        ending = scope.launch {
            repeat(MAX_TRIES) { n ->
                for (id in prefs.getStringSet(KEY_ENDING, emptySet()).orEmpty().toList()) {
                    val done = try {
                        Graph.server.endLive(id)
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: IOException) {
                        false
                    } catch (e: ServerError) {
                        !e.retryable
                    }
                    if (done) prefs.edit { putStringSet(KEY_ENDING, prefs.getStringSet(KEY_ENDING, emptySet()).orEmpty() - id) }
                }
                if (prefs.getStringSet(KEY_ENDING, emptySet()).isNullOrEmpty()) return@launch
                delay((TRY_AGAIN_MS * (n + 1)).coerceAtMost(60_000))
            }
        }
    }

    private suspend fun serverProblem(): String? {
        var version = Graph.chats.sync.value.serverVersion ?: 0
        // (It may have been updated since.)
        if (version < MIN_SERVER) {
            version = try {
                Graph.server.health().version
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return "No connection to the server. Try again in a moment."
            }
        }
        return if (version < MIN_SERVER) OLD_SERVER else null
    }

    private fun battery(): Int? =
        app.getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 1..100 }

    private fun save(saved: Saved) = prefs.edit { putString(KEY_MINE, saved.toJson().toString()) }

    private fun load(): Saved? = prefs.getString(KEY_MINE, null)?.let(Saved::parse)

    // ---------------------------------------------------------------- your friends' rides

    /** A friend's ride, to look at it. Null if it's over or was never offered to you. */
    internal suspend fun follow(liveId: String): LiveFollow? {
        follows[liveId]?.let { return it }
        if (_offers.value?.any { it.liveId == liveId } != true) loadOffers()
        val offer = _offers.value?.firstOrNull { it.liveId == liveId } ?: return null
        // The ones looked at longest ago needn't stay in memory.
        follows.values.filter { !it.state.value.connected }.sortedBy { it.usedAt }.dropLast(KEEP_FOLLOWS).forEach { follows.remove(it.offer.liveId) }
        network.start()
        return follows.getOrPut(liveId) {
            LiveFollow(
                offer, scope,
                connect = { from, listener -> Graph.server.openLiveSocket(liveId, from, listener) },
                onOver = { Graph.chats.liveOver(liveId, offer.uid) },
                log = { Log.i(TAG, it) },
            )
        }
    }

    private suspend fun loadOffers() {
        val messages = Graph.chats.liveOffers(System.currentTimeMillis() - OFFER_MS)
        val before = _offers.value.orEmpty()
        val now = messages.mapNotNull { (m, name) -> offerOf(m, name) }.distinctBy { it.uid }
        _offers.value = now
        for (gone in before) if (now.none { it.liveId == gone.liveId }) follows[gone.liveId]?.ended()
    }

    private companion object {
        const val TAG = "AudioRouter"
        const val KEY_MINE = "mine"
        const val KEY_ENDING = "ending"
        /** Server version with live rides. */
        const val MIN_SERVER = 5
        const val LINE_MS = 5_000L
        const val LAST_PIECE_MS = 6_000L
        const val TRY_AGAIN_MS = 5_000L
        const val MAX_TRIES = 60
        const val KEEP_FOLLOWS = 2
        /** A live ride lasts a day at most (the server's rule). */
        const val OFFER_MS = 24 * 60 * 60_000L
        const val OLD_SERVER = "The server needs updating for live rides. On your computer, run \"npx wrangler deploy\" in server/worker."
        const val NO_LOCATION = "Your ride has no position yet. Turn on the phone's location, and allow it for this app."

        fun offerOf(m: ChatMessage, name: String): LiveOffer? {
            return LiveOffer(
                liveId = m.data.str("live") ?: return null,
                key = m.data.str("lk") ?: return null,
                uid = m.peer,
                name = name,
                startedAt = m.data.optLong("since", m.createdAt),
            )
        }

        fun List<String>.spoken(): String = when (size) {
            0 -> "no one"
            1 -> first()
            else -> dropLast(1).joinToString(", ") + " and " + last()
        }
    }
}
