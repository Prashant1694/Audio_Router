package com.audiorouter.chat

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.core.content.edit
import com.audiorouter.Graph
import com.audiorouter.data.E2e
import com.audiorouter.data.FriendCode
import com.audiorouter.data.Person
import com.audiorouter.data.ServerApi
import com.audiorouter.data.ServerError
import com.audiorouter.live.LiveNotifications
import com.audiorouter.media.Photos
import com.audiorouter.stickers.Sticker
import com.audiorouter.stickers.StickerFile
import com.audiorouter.stickers.Stickers
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** A contact with the latest line of your conversation, for the chats list. */
data class ChatSummary(val contact: Contact, val last: ChatMessage?) {
    val activityAt: Long get() = maxOf(contact.lastAt ?: 0L, last?.sortAt ?: 0L)
}

/**
 * Contacts and messages. Messages are sealed end to end on this phone ([E2e]), stored by our
 * server only until the other phone has collected them, and kept in [ChatDb] here.
 *
 * Sending goes through an outbox, one message at a time and in order, so nothing is lost
 * without a connection: the outbox is retried when the network comes back ([OutboxJob]).
 * Receiving: a push carries the sealed message itself (or says "fetch" when it's too big); the
 * phone opens it, saves it, acknowledges it (the server deletes it) and tells the sender it
 * arrived (a receipt, itself a sealed message).
 *
 * Wire format of a sealed message (JSON, then sealed): {"t": type, "at": sent at, "text"?, ...}
 * with type text, voice (dur, blob, fk, size), photo (w, h, blob, fk, size), video (see
 * [VideoLanes]), sticker (w, h, loop, emoji, hash, gif, and blob, fk, size or own: one of the app's
 * own stickers by name), auto, sos (lat, lng, acc, reason), arrived (place, lat, lng), loc (lat, lng,
 * acc) or live (live: a ride's id, lk: its key, since). [fk] is the file's own key. Kinds that
 * older versions don't know carry a "text" for them to show.
 * A receipt: {"t": "rcpt", "d": [ids delivered], "r": [read], "p": [voice notes played],
 * "x": [couldn't open: please send again], "drop": [files uploaded for you that you won't need],
 * "le": [live rides that are over: "id|metres|milliseconds"]}.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Chats(private val app: Application) {
    val db = ChatDb(app)
    private val prefs = app.getSharedPreferences("chats", Context.MODE_PRIVATE)

    // One worker thread at a time for the chat state (database writes stay in order); network
    // calls suspend without holding it.
    private val io = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + io)
    private val processLock = Mutex()
    private val fetchLock = Mutex()
    private val sendLock = Mutex()
    private val downloadLock = Mutex()
    private val contactsLock = Mutex()
    private val sendTrigger = Channel<Unit>(Channel.CONFLATED)
    private val receipts = mutableMapOf<String, MutableMap<String, MutableSet<String>>>() // peer → type → ids
    private val random = SecureRandom()
    @Volatile private var contactsPulledAt = 0L
    @Volatile private var startedAt = 0L
    private var adopted = false
    /** Signing out: nothing is sent or collected any more, until the next sign-in. */
    @Volatile private var wiped = false

    /** Voice notes, photos and videos, sent and received. */
    val mediaDir: File get() = File(app.filesDir, "chat").apply { mkdirs() }

    /** Videos have lanes of their own: they take long. */
    val videos = VideoLanes(app, this, scope)

    private val _changes = MutableSharedFlow<String>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Something changed in a conversation (the peer's uid), or [ALL] (contacts). */
    val changes: SharedFlow<String> = _changes.asSharedFlow()

    private val _incoming = MutableSharedFlow<ChatMessage>(extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Each new message from someone as it arrives (e.g. to read it aloud while riding). */
    val incoming: SharedFlow<ChatMessage> = _incoming.asSharedFlow()

    private val _downloaded = MutableSharedFlow<ChatMessage>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** A received voice note or photo whose file has just downloaded (e.g. to play it while riding). */
    val downloaded: SharedFlow<ChatMessage> = _downloaded.asSharedFlow()

    private val _summaries = MutableStateFlow<List<ChatSummary>?>(null)
    /** Your contacts with their latest message, most recent first. Null until loaded. */
    val summaries: StateFlow<List<ChatSummary>?> = _summaries.asStateFlow()

    data class Sync(
        val refreshing: Boolean = false,
        /** The contact list has come from the server at least once on this phone. */
        val loadedOnce: Boolean = false,
        /** The last refresh failed: why. */
        val problem: String? = null,
        /** The server's version, once known. Below [MIN_SERVER] it has no contacts or messages. */
        val serverVersion: Int? = null,
    ) {
        val serverTooOld: Boolean get() = serverVersion != null && serverVersion < MIN_SERVER
    }

    private val _sync = MutableStateFlow(Sync(loadedOnce = prefs.getBoolean(KEY_LOADED, false)))
    val sync: StateFlow<Sync> = _sync.asStateFlow()

    private val _readReceipts = MutableStateFlow(prefs.getBoolean(KEY_READ_RECEIPTS, true))
    /** Tell people when you've read (or listened to) their messages. Off: only "delivered". */
    val readReceipts: StateFlow<Boolean> = _readReceipts.asStateFlow()

    /** The conversation on screen right now: its messages count as read and don't notify. */
    @Volatile var openPeer: String? = null
        private set

    init {
        scope.launch {
            for (trigger in sendTrigger) {
                try {
                    sendAll()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Sending failed", e)
                }
            }
        }
        scope.launch { reloadSummaries() }
        scope.launch { changes.conflate().collect { reloadSummaries() } }
    }

    internal val ready: Boolean
        get() = Graph.serverReady && Graph.account.isSignedIn && !_sync.value.serverTooOld && !wiped

    // ---------------------------------------------------------------- catching up

    /** When the app starts or comes to the front: check the server, contacts, inbox and outbox. */
    fun start(force: Boolean = false) {
        if (!Graph.serverReady || !Graph.account.isSignedIn) return
        wiped = false
        val now = SystemClock.elapsedRealtime()
        if (!force && startedAt != 0L && now - startedAt < START_GAP_MS) return
        startedAt = now
        scope.launch {
            checkServer()
            if (!ready) return@launch
            runCatching { pullContacts() }
                .onSuccess { _sync.update { it.copy(problem = null, loadedOnce = true) } }
                .onFailure { e -> if (e !is CancellationException) _sync.update { it.copy(problem = friendly(e)) } }
            if (!syncNow()) OutboxJob.schedule(app)
            cleanUpMedia()
            videos.tidy()
        }
    }

    private suspend fun checkServer() {
        try {
            val health = Graph.server.health()
            _sync.update { it.copy(serverVersion = health.version) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Offline: find out on the next request.
        }
    }

    /** Collects what's waiting, sends the outbox and downloads files. True if nothing needs retrying. */
    suspend fun syncNow(): Boolean {
        if (!ready) return true
        val fetched = try {
            fetchInbox()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't fetch messages: ${e.message}")
            false
        }
        val sent = sendAll()
        adoptOlder()
        val downloaded = downloadPending()
        startVideos()
        return fetched && sent && downloaded
    }

    /** Lets the videos go on by themselves; nothing waits for them here. */
    private suspend fun startVideos() = withContext(io) {
        adoptOlder()
        videos.work()
    }

    /** Once after a start: messages that came while this phone's version couldn't show them. */
    private suspend fun adoptOlder() = withContext(io) {
        if (adopted) return@withContext
        adopted = true
        val videosToo = db.adoptVideos()
        if (adoptStickers() || videosToo) changed(ALL)
    }

    /** Stickers that came while this phone's version didn't know them (or not these). */
    private fun adoptStickers(): Boolean {
        var any = false
        for (m in db.keptAsText(MsgType.STICKER)) {
            val name = m.data.optString("own")
            val file = when {
                name.isNotEmpty() -> Graph.stickers.own(name)?.path ?: continue
                m.media != null -> runCatching { Graph.stickers.keep(File(m.media).readBytes()) }.getOrNull()?.path ?: continue
                m.data.has("blob") -> null // (downloads next)
                else -> continue
            }
            db.adopt(m.id, MsgType.STICKER, m.data.apply { remove("t") }, file)
            m.media?.let(::deleteMedia)
            any = true
        }
        return any
    }

    // ---------------------------------------------------------------- contacts

    /** Reloads the contact list from the server; [sync] shows the outcome. */
    fun refreshContacts() {
        if (!Graph.serverReady || !Graph.account.isSignedIn) return
        scope.launch {
            _sync.update { it.copy(refreshing = true) }
            if (_sync.value.serverVersion == null) checkServer()
            try {
                pullContacts()
                _sync.update { it.copy(refreshing = false, loadedOnce = true, problem = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _sync.update { it.copy(refreshing = false, problem = friendly(e)) }
            }
        }
    }

    private suspend fun pullContacts() = contactsLock.withLock {
        val list = Graph.server.people()
        withContext(io) {
            db.syncContacts(list.people)
            prefs.edit { putBoolean(KEY_LOADED, true) }
        }
        Graph.account.saveCode(list.code)
        contactsPulledAt = SystemClock.elapsedRealtime()
        changed(ALL)
    }

    sealed interface AddResult {
        data class Added(val person: Person, val isNew: Boolean) : AddResult
        data class Failed(val message: String) : AddResult
    }

    /** Adds the person whose friend code (or share link) is [input]; you become each other's contacts. */
    suspend fun addContact(input: String): AddResult {
        val code = FriendCode.normalize(input)
            ?: return AddResult.Failed("That isn't a friend code. Codes have 8 letters and numbers, like ABCD-2345.")
        return try {
            val (person, added) = Graph.server.addContact(code)
            withContext(io) { db.upsertContact(person) }
            changed(ALL)
            AddResult.Added(person, added)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ServerError) {
            AddResult.Failed(
                when (e.code) {
                    "unknown_code" -> "No one has that code. Check it, or ask them for their current code."
                    "own_code" -> "That's your own code. Send it to the person you want to add."
                    "too_many_contacts" -> "One of you already has the most contacts allowed (${MAX_CONTACTS})."
                    "bad_code" -> "That isn't a friend code."
                    else -> friendly(e)
                },
            )
        } catch (e: Exception) {
            AddResult.Failed(friendly(e))
        }
    }

    /** Removes [uid] from your contacts (and you from theirs). Returns why it failed, or null. */
    suspend fun removeContact(uid: String): String? = try {
        Graph.server.removeContact(uid)
        withContext(io) { db.markRemoved(uid) }
        changed(ALL)
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        friendly(e)
    }

    fun setFavourite(uid: String, on: Boolean) = setFlag(uid, "favourite", on)

    fun setSosContact(uid: String, on: Boolean) = setFlag(uid, "sos", on)

    fun setArrivalContact(uid: String, on: Boolean) = setFlag(uid, "arrival", on)

    private fun setFlag(uid: String, column: String, on: Boolean) {
        scope.launch {
            db.setContactFlag(uid, column, on)
            changed(ALL)
            changed(uid)
        }
    }

    fun setReadReceipts(on: Boolean) {
        prefs.edit { putBoolean(KEY_READ_RECEIPTS, on) }
        _readReceipts.value = on
    }

    suspend fun contactNow(uid: String): Contact? = withContext(io) { db.contact(uid) }

    suspend fun contactsNow(): List<Contact> = withContext(io) { db.contacts() }

    fun contact(uid: String): Flow<Contact?> =
        changes.filter { it == uid || it == ALL }
            .onStart { emit(uid) }
            .conflate()
            .map { db.contact(uid) }
            .flowOn(Dispatchers.IO)

    // ---------------------------------------------------------------- conversations

    /** The conversation with [peer], updated live, oldest first. */
    fun conversation(peer: String, limit: Int = 500): Flow<List<ChatMessage>> =
        changes.filter { it == peer || it == ALL }
            .onStart { emit(peer) }
            .conflate()
            .map { db.conversation(peer, limit) }
            .flowOn(Dispatchers.IO)

    /** [peer]'s conversation is on screen (null: none is). */
    fun setOpenPeer(peer: String?) {
        openPeer = peer
        if (peer != null) markRead(peer)
    }

    fun markRead(peer: String) {
        scope.launch {
            val seen = db.markSeen(peer)
            ChatNotifications.cancelConversation(app, peer)
            if (seen.isEmpty()) return@launch
            if (_readReceipts.value) seen.filter { it.type !in LOCAL_TYPES }.forEach { queueReceipt(peer, "r", it.id) }
            changed(peer)
            sendTrigger.trySend(Unit)
        }
    }

    /** An incoming voice note was played: tells the sender (if read receipts are on). */
    fun markPlayed(id: String) {
        scope.launch {
            val m = db.message(id) ?: return@launch
            if (m.played) return@launch
            db.updateData(id, JSONObject(m.data.toString()).put("played", true))
            if (!m.outgoing && _readReceipts.value) {
                queueReceipt(m.peer, "p", id)
                sendTrigger.trySend(Unit)
            }
            changed(m.peer)
        }
    }

    /** Deletes a message from this phone only. */
    fun deleteMessage(id: String) {
        scope.launch {
            val m = db.message(id) ?: return@launch
            db.deleteMessage(id)
            videos.stop(id)
            forgetFiles(m)
            db.removeOutbox(id)
            changed(m.peer)
            flushBlobAcks()
        }
    }

    /** Deletes your whole conversation with [peer] from this phone. */
    fun clearConversation(peer: String) {
        scope.launch {
            val all = db.conversation(peer, Int.MAX_VALUE)
            db.clearConversation(peer)
            all.forEach { m ->
                videos.stop(m.id)
                forgetFiles(m)
                // (Texts on their way still go. A video can't: its file is gone.)
                if (m.type == MsgType.VIDEO) db.removeOutbox(m.id)
            }
            changed(peer)
            changed(ALL)
            flushBlobAcks()
        }
    }

    /** After deleting [m] here: its files on this phone, and what waits on the server for it. */
    private fun forgetFiles(m: ChatMessage) {
        m.media?.let(::deleteMedia)
        mediaDir.listFiles { file -> file.nameWithoutExtension == m.id }?.forEach(File::delete)
        if (m.outgoing) {
            db.outboxItem(m.id)?.let(::dropUploads)
        } else {
            m.data.optString("blob").takeIf { it.isNotEmpty() }?.let(::addBlobAck)
            m.data.optJSONArray("parts")?.strings()?.forEach(::addBlobAck)
        }
    }

    /** Pieces of a video that won't be sent after all: asks [item]'s receiver to clear them off the server. */
    private fun dropUploads(item: OutboxItem) {
        val pieces = (item.blob?.optJSONArray("parts") ?: item.payload.optJSONArray("parts"))?.strings().orEmpty()
        if (pieces.isEmpty()) return
        pieces.forEach { queueReceipt(item.peer, "drop", it) }
        sendTrigger.trySend(Unit)
    }

    private fun JSONArray.strings(): List<String> = (0 until length()).mapNotNull { i -> optString(i).takeIf { it.isNotEmpty() } }

    // ---------------------------------------------------------------- sending

    /** Queues a text message. False if there's nothing to send. */
    fun sendText(peer: String, text: String): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false
        enqueue(peer, MsgType.TEXT, clean.take(MAX_TEXT), JSONObject(), null)
        return true
    }

    fun sendVoice(peer: String, file: File, durationMs: Long): String =
        enqueue(peer, MsgType.VOICE, null, JSONObject().put("dur", durationMs), file)

    fun sendPhoto(peer: String, photo: Photos.Prepared, caption: String?): String =
        enqueue(
            peer,
            MsgType.PHOTO,
            caption?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_CAPTION),
            JSONObject().put("w", photo.width).put("h", photo.height),
            photo.file,
        )

    /**
     * Sends the photo or video at [uri], as picked from the phone's gallery. Goes on when you leave
     * the chat. [onProblem] says why it can't be sent (main thread).
     */
    fun sendPicked(peer: String, uri: Uri, onProblem: (String) -> Unit) {
        scope.launch {
            val problem = try {
                val type = withContext(Dispatchers.IO) { app.contentResolver.getType(uri) }.orEmpty()
                if (type.startsWith("video/")) {
                    videos.send(peer, uri)
                } else {
                    when (val photo = withContext(Dispatchers.IO) { Photos.prepare(app, uri, newMediaFile("photo", "jpg")) }) {
                        null -> "Couldn't read that photo."
                        else -> null.also { sendPhoto(peer, photo, null) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't send what was picked", e)
                "Couldn't read that file."
            }
            if (problem != null) withContext(Dispatchers.Main) { onProblem(problem) }
        }
    }

    /** Sends [sticker]. The app's own ones go by their name: every phone with the app has them. */
    fun sendSticker(peer: String, sticker: Sticker): String {
        val data = JSONObject().put("w", sticker.width).put("h", sticker.height).put("hash", sticker.hash)
        if (sticker.moving) data.put("loop", sticker.loopMs)
        sticker.emoji?.let { data.put("emoji", it) }
        sticker.own?.let { data.put("own", it) }
        if (sticker.gif) data.put("gif", true)
        data.put("text", ChatText.stickerForOldVersions(sticker))
        return enqueue(peer, MsgType.STICKER, null, data, File(sticker.path), upload = sticker.own == null)
    }

    /**
     * Sends a sticker or GIF chosen on the keyboard. A whole picture (a screenshot, say) doesn't go
     * out by one tap there: [onPicture] gets a copy, to ask first and then [sendPicked]. [onProblem]
     * says why something can't be sent. (Both on the main thread.)
     */
    fun sendFromKeyboard(peer: String, uri: Uri, onPicture: (Uri) -> Unit, onProblem: (String) -> Unit) {
        scope.launch {
            val chosen = try {
                withContext(Dispatchers.IO) { fromKeyboard(uri) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't read what the keyboard gave", e)
                Chosen.Problem("Couldn't read that picture.")
            }
            when (chosen) {
                is Chosen.OfStickers -> {
                    sendSticker(peer, chosen.sticker)
                    if (!chosen.sticker.gif) Graph.stickers.used(chosen.sticker) // (GIFs aren't collected.)
                }
                is Chosen.Picture -> withContext(Dispatchers.Main) { onPicture(Uri.fromFile(chosen.copy)) }
                is Chosen.Problem -> withContext(Dispatchers.Main) { onProblem(chosen.why) }
            }
        }
    }

    /** What something chosen on the keyboard turned out to be. */
    internal sealed interface Chosen {
        data class OfStickers(val sticker: Sticker) : Chosen
        data class Picture(val copy: File) : Chosen
        data class Problem(val why: String) : Chosen
    }

    internal fun fromKeyboard(uri: Uri, stickers: Stickers = Graph.stickers): Chosen {
        // A copy: the keyboard lets go of its picture soon.
        val folder = File(app.cacheDir, "keyboard").apply { mkdirs() }
        val now = System.currentTimeMillis()
        folder.listFiles()?.filter { it.lastModified() < now - 60 * 60_000L }?.forEach(File::delete)
        val copy = File(folder, "$now-${random.nextInt(1_000_000)}")
        val from = app.contentResolver.openInputStream(uri) ?: return Chosen.Problem("Couldn't read that picture.")
        from.use { copy.outputStream().use(it::copyTo) }
        val tooBig = Chosen.Problem("That one is too big to send. Try another.")
        if (copy.length() > MAX_CHOSEN_BYTES) return tooBig
        val bytes = copy.readBytes()
        val about = StickerFile.read(bytes)
        val fits = bytes.size <= Stickers.MAX_BYTES
        val file = Uri.fromFile(copy)
        val sticker = when {
            about == null || about.format == StickerFile.Format.JPEG -> null
            about.moving -> if (fits) stickers.keep(bytes) else return tooBig
            // Big and nothing cut out of it: no sticker.
            maxOf(about.width, about.height) > MAX_STICKER_SIDE && !stickers.cutOut(file) -> null
            about.format == StickerFile.Format.WEBP && fits -> stickers.keep(bytes)
            else -> stickers.fromPicture(file)?.let { stickers.keep(it) }
        }
        return if (sticker != null) Chosen.OfStickers(sticker) else Chosen.Picture(copy)
    }

    fun sendLocation(peer: String, lat: Double, lng: Double, accuracyM: Float?): String =
        enqueue(peer, MsgType.LOCATION, null, location(lat, lng, accuracyM), null)

    /** An automatic reply (e.g. while riding). */
    fun sendAuto(peer: String, text: String): String = enqueue(peer, MsgType.AUTO, text.take(MAX_TEXT), JSONObject(), null)

    /** A call for help. [reason]: "crash" or "manual". */
    fun sendSos(peer: String, text: String, lat: Double?, lng: Double?, accuracyM: Float?, reason: String): String {
        val extra = if (lat != null && lng != null) location(lat, lng, accuracyM) else JSONObject()
        return enqueue(peer, MsgType.SOS, text.take(MAX_TEXT), extra.put("reason", reason), null)
    }

    /** "Reached [place] safely". */
    fun sendArrived(peer: String, text: String, place: String?, lat: Double?, lng: Double?): String {
        val extra = if (lat != null && lng != null) location(lat, lng, null) else JSONObject()
        if (!place.isNullOrBlank()) extra.put("place", place)
        return enqueue(peer, MsgType.ARRIVED, text.take(MAX_TEXT), extra, null)
    }

    private fun location(lat: Double, lng: Double, accuracyM: Float?) = JSONObject()
        .put("lat", lat)
        .put("lng", lng)
        .apply { if (accuracyM != null) put("acc", accuracyM.toDouble()) }

    /** Lets [peer] follow your ride [liveId]: [key] opens what your phone sends of it. */
    fun sendLive(peer: String, liveId: String, key: String, startedAt: Long): String =
        enqueue(
            peer,
            MsgType.LIVE,
            null,
            JSONObject().put("live", liveId).put("lk", key).put("since", startedAt).put("text", LIVE_FALLBACK),
            null,
        )

    /** Your live ride is over for the people in [to]: their phones are told, too. */
    fun liveEnded(liveId: String, to: List<String>, metres: Int, ms: Long) {
        scope.launch {
            for (peer in to) {
                if (closeLive(liveId, peer, metres, ms)) changed(peer)
                queueReceipt(peer, "le", "$liveId|$metres|$ms")
            }
            sendTrigger.trySend(Unit)
        }
    }

    /** A ride of [peer] turned out to be over. */
    internal fun liveOver(liveId: String, peer: String) {
        LiveNotifications.cancel(app, liveId)
        scope.launch { if (closeLive(liveId, peer, 0, 0)) changed(peer) }
    }

    /** How long a friend's live ride was in the end, in metres and milliseconds. Null until their phone has said so. */
    internal suspend fun liveTotals(liveId: String, peer: String): Pair<Int, Long>? = withContext(io) {
        db.liveMessages(peer).firstOrNull { it.data.optString("live") == liveId && it.data.optInt("m") > 0 }?.data?.let { it.optInt("m") to it.optLong("ms") }
    }

    private fun closeLive(liveId: String, peer: String, metres: Int, ms: Long): Boolean {
        val messages = db.liveMessages(peer).filter { it.data.optString("live") == liveId }
        for (m in messages) {
            db.editData(m.id) {
                remove("lk")
                put("over", true)
                if (metres > 0) put("m", metres).put("ms", ms)
            }
        }
        return messages.isNotEmpty()
    }

    /** The rides you can still follow that began after [since], each with the rider's name. */
    internal suspend fun liveOffers(since: Long): List<Pair<ChatMessage, String>> = withContext(io) {
        db.liveOffers(since).mapNotNull { m -> db.contact(m.peer)?.takeIf { !it.removed }?.let { m to it.name } }
    }

    /** Sends a failed message again. */
    fun retry(id: String) {
        scope.launch {
            val m = db.message(id) ?: return@launch
            if (m.outgoing && m.state == MsgState.FAILED) requeue(m)
        }
    }

    /** Sends whatever is waiting (e.g. the network came back). */
    fun flushOutbox() {
        sendTrigger.trySend(Unit)
    }

    /** [upload] off: the file is only for showing the message here. */
    private fun enqueue(peer: String, type: MsgType, text: String?, extra: JSONObject, media: File?, upload: Boolean = true): String {
        val id = newId()
        val now = System.currentTimeMillis()
        scope.launch {
            val message = ChatMessage(id, peer, true, type, text, JSONObject(extra.toString()), media?.path, MsgState.PENDING, now, now)
            db.insertMessage(message)
            db.touchContact(peer, now, 0)
            db.queue(OutboxItem(id, peer, KIND_MSG, payloadOf(type, text, extra, now), media?.path?.takeIf { upload }, null, 0))
            changed(peer)
            sendTrigger.trySend(Unit)
        }
        return id
    }

    private fun payloadOf(type: MsgType, text: String?, extra: JSONObject, at: Long): JSONObject {
        val payload = JSONObject(extra.toString())
        LOCAL_KEYS.forEach(payload::remove)
        payload.put("t", type.code).put("at", at)
        if (text != null) payload.put("text", text)
        return payload
    }

    private fun requeue(m: ChatMessage) {
        val data = JSONObject(m.data.toString()).apply { remove("error") }
        db.updateData(m.id, data)
        db.setState(m.id, MsgState.PENDING)
        if (m.type == MsgType.VIDEO) {
            videos.queue(m.id, m.peer)
        } else {
            val file = m.media?.takeIf { !data.has("own") } // (the app's own stickers go by name)
            db.queue(OutboxItem(m.id, m.peer, KIND_MSG, payloadOf(m.type, m.text, data, m.createdAt), file, null, 0))
            sendTrigger.trySend(Unit)
        }
        changed(m.peer)
    }

    /** Sends the outbox in order. True if it's empty now; false: try again later. */
    private suspend fun sendAll(): Boolean = sendLock.withLock {
        withContext(io) {
            if (!ready) return@withContext false
            flushReceipts()
            var ok = true
            while (ok) {
                val item = db.nextOutbox() ?: break
                ok = sendOne(item)
            }
            if (!ok) OutboxJob.schedule(app)
            ok
        }
    }

    /** True when done with [item] (sent, or given up on); false to try again later. */
    private suspend fun sendOne(item: OutboxItem): Boolean {
        val me = Graph.account.uid ?: return false
        if (item.tries >= MAX_TRIES) {
            drop(item, "gave_up")
            return true
        }
        var contact = db.contact(item.peer)
        if ((contact == null || contact.key == null) && SystemClock.elapsedRealtime() - contactsPulledAt > CONTACTS_GAP_MS) {
            try {
                pullContacts()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return false
            }
            contact = db.contact(item.peer)
        }
        if (contact == null || contact.removed) {
            drop(item, "not_contact")
            return true
        }
        val theirKey = contact.key ?: run {
            drop(item, "no_key")
            return true
        }
        try {
            var payload = item.payload
            var blobId: String? = null
            if (item.media != null) {
                val blob = item.blob ?: upload(item) ?: return true
                blobId = blob.getString("id")
                payload = JSONObject(payload.toString())
                    .put("blob", blobId)
                    .put("fk", blob.getString("fk"))
                    .put("size", blob.optLong("size"))
            }
            val (myKey, myPublic) = Graph.account.e2eKeys()
            val sealed = E2e.seal(myKey, myPublic, theirKey, me, item.peer, "${item.id}|${item.kind}", payload.toString().toByteArray())
            Graph.server.sendMessage(item.peer, item.id, item.kind, sealed, blobId)
            db.removeOutbox(item.id)
            if (item.kind == KIND_MSG && db.raiseState(listOf(item.id), MsgState.SENT) > 0) changed(item.peer)
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: ServerError) {
            return when {
                e.retryable || e.status == 401 -> {
                    db.bumpOutbox(item.id)
                    false
                }
                e.code == "not_found" -> {
                    // The server predates messages: keep everything until it's updated.
                    _sync.update { it.copy(serverVersion = 2) }
                    false
                }
                e.code == "no_such_blob" -> {
                    // The uploaded file expired: upload it again.
                    db.setOutboxBlob(item.id, null)
                    db.bumpOutbox(item.id)
                    true
                }
                e.code == "not_contact" || e.code == "unknown_user" -> {
                    drop(item, e.code)
                    scope.launch { runCatching { pullContacts() } }
                    true
                }
                else -> {
                    drop(item, e.code)
                    true
                }
            }
        } catch (e: IOException) {
            db.bumpOutbox(item.id)
            return false
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't send ${item.id}", e)
            drop(item, "error")
            return true
        }
    }

    /** Seals and uploads the item's file. Null if the file is gone (the item is dropped). */
    private suspend fun upload(item: OutboxItem): JSONObject? {
        val file = File(item.media ?: return null)
        if (!file.exists()) {
            drop(item, "file_missing")
            return null
        }
        val bytes = file.readBytes()
        val fileKey = E2e.newFileKey()
        val id = Graph.server.uploadBlob(item.peer, E2e.sealFile(fileKey, bytes))
        val blob = JSONObject().put("id", id).put("fk", fileKey).put("size", bytes.size)
        db.setOutboxBlob(item.id, blob)
        return blob
    }

    /** Gives up on [item]: its message shows [reason] and can be sent again. */
    internal fun drop(item: OutboxItem, reason: String) {
        db.removeOutbox(item.id)
        if (item.kind == KIND_RCPT) return
        dropUploads(item)
        val m = db.message(item.id) ?: return
        Log.w(TAG, "Message ${item.id} not sent: $reason")
        db.setState(item.id, MsgState.FAILED)
        db.updateData(item.id, JSONObject(m.data.toString()).put("error", reason))
        changed(item.peer)
    }

    private fun queueReceipt(peer: String, type: String, id: String) {
        synchronized(receipts) {
            receipts.getOrPut(peer) { mutableMapOf() }.getOrPut(type) { linkedSetOf() }.add(id)
        }
    }

    /** Turns the receipts collected so far into outbox items (a few ids each). */
    private fun flushReceipts() {
        val batch = synchronized(receipts) { receipts.toMap().also { receipts.clear() } }
        for ((peer, types) in batch) {
            val entries = types.flatMap { (type, ids) -> ids.map { type to it } }
            entries.chunked(RECEIPT_IDS).forEach { chunk ->
                val payload = JSONObject().put("t", "rcpt")
                chunk.groupBy({ it.first }, { it.second }).forEach { (type, ids) -> payload.put(type, JSONArray(ids)) }
                db.queue(OutboxItem(newId(), peer, KIND_RCPT, payload, null, null, 0))
            }
        }
    }

    // ---------------------------------------------------------------- receiving

    /**
     * A push from the server: a message or receipt (its sealed body inline, or "fetch" when it was
     * too big), or a new contact. Returns once it's handled (Firebase's thread waits for that).
     */
    suspend fun handlePush(data: Map<String, String>) {
        if (!Graph.serverReady || !Graph.account.isSignedIn) return
        when (data["type"]) {
            "msg", "rcpt" -> {
                // If it can't be had right now, it's collected as soon as the connection works.
                if (!takePushed(data)) OutboxJob.schedule(app)
                sendAll()
                if (!downloadPending()) OutboxJob.schedule(app)
                startVideos()
            }
            "contact" -> {
                runCatching { pullContacts() }
                val from = data["sender"]
                val name = data["fromName"]
                if (!from.isNullOrEmpty() && !name.isNullOrEmpty()) ChatNotifications.showContactAdded(app, from, name)
            }
        }
    }

    /** Saves the message in a push, or collects it when the push only announces it. False: try again later. */
    private suspend fun takePushed(data: Map<String, String>): Boolean {
        val pushed = parsePushed(data)
        if (pushed != null) {
            val outcome = processLock.withLock { withContext(io) { process(pushed) } }
            if (outcome == Outcome.KEEP) return false
            val blobs = if (outcome == Outcome.DROPPED && pushed.blob != null) listOf(pushed.blob) else emptyList()
            val more = try {
                Graph.server.ackInbox(null, listOf(pushed.id), blobs)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false // It stays on the server until the next time, and is recognised then.
            }
            if (!more) return true
            // Something else is waiting there: its push may have got lost. Collect it now.
        }
        return try {
            fetchInbox()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't fetch messages: ${e.message}")
            false
        }
    }

    private fun parsePushed(data: Map<String, String>): ServerApi.InboxMessage? {
        if (data["fetch"] == "1") return null
        return ServerApi.InboxMessage(
            seq = data["seq"]?.toLongOrNull() ?: 0L,
            id = data["id"] ?: return null,
            from = data["sender"] ?: return null,
            kind = if (data["type"] == "rcpt") KIND_RCPT else KIND_MSG,
            body = data["body"] ?: return null,
            blob = data["blob"],
            ts = data["ts"]?.toLongOrNull() ?: System.currentTimeMillis(),
        )
    }

    /** Collects everything waiting on the server, in order. True if the inbox is empty now. */
    suspend fun fetchInbox(): Boolean = fetchLock.withLock {
        if (!ready) return@withLock false
        var pages = 0
        while (pages++ < MAX_PAGES) {
            val page = try {
                Graph.server.inbox()
            } catch (e: ServerError) {
                if (e.code == "not_found") _sync.update { it.copy(serverVersion = 2) }
                throw e
            }
            if (page.messages.isEmpty()) break
            var upTo = 0L
            val blobs = mutableListOf<String>()
            var kept = false
            for (m in page.messages) {
                val outcome = processLock.withLock { withContext(io) { process(m) } }
                if (outcome == Outcome.KEEP) {
                    kept = true
                    break
                }
                upTo = m.seq
                if (outcome == Outcome.DROPPED && m.blob != null) blobs += m.blob
            }
            if (upTo > 0 || blobs.isNotEmpty()) Graph.server.ackInbox(upTo, emptyList(), blobs)
            if (kept) return@withLock false
            if (!page.more) break
        }
        flushBlobAcks()
        true
    }

    private enum class Outcome {
        /** Saved (or seen before). */
        HANDLED,
        /** Can't be used (not from a contact, can't be opened): delete it from the server anyway. */
        DROPPED,
        /** Can't be handled right now (e.g. offline): leave it on the server. */
        KEEP,
    }

    private suspend fun process(m: ServerApi.InboxMessage): Outcome {
        if (db.hasMessage(m.id)) return Outcome.HANDLED
        val me = Graph.account.uid ?: return Outcome.KEEP
        var contact = db.contact(m.from)
        val sealedBy = E2e.sealedBy(m.body)
        if (contact == null || contact.removed || contact.key == null || keyIdOf(contact.key) != sealedBy) {
            // Someone new, or their key changed (they reinstalled): get the latest from the server.
            if (SystemClock.elapsedRealtime() - contactsPulledAt > RECHECK_GAP_MS) {
                try {
                    pullContacts()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return Outcome.KEEP
                }
            }
            contact = db.contact(m.from)
        }
        if (contact == null || contact.removed) return Outcome.DROPPED
        val theirKey = contact.key ?: return Outcome.DROPPED
        val (myKey, myPublic) = Graph.account.e2eKeys()
        val plain = try {
            E2e.open(myKey, myPublic, theirKey, me, m.from, "${m.id}|${m.kind}", m.body)
        } catch (e: E2e.OpenError) {
            Log.w(TAG, "Couldn't open ${m.kind} ${m.id} from ${contact.name}: ${e.message}")
            // Usually sealed for this phone's previous key (before a reinstall): ask for it again.
            // Not remembered as handled, so the copy they send again (same id) is taken.
            if (m.kind == KIND_MSG) queueReceipt(m.from, "x", m.id)
            return Outcome.DROPPED
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't open ${m.id}: ${e.message}")
            return Outcome.DROPPED
        }
        val json = runCatching { JSONObject(String(plain, Charsets.UTF_8)) }.getOrNull() ?: return Outcome.DROPPED
        if (m.kind == KIND_RCPT) {
            applyReceipt(m.from, json)
            db.markHandled(m.id)
        } else {
            storeIncoming(m, contact, json)
        }
        return Outcome.HANDLED
    }

    private fun keyIdOf(publicText: String): String? = runCatching { E2e.keyId(publicText) }.getOrNull()

    private fun storeIncoming(m: ServerApi.InboxMessage, contact: Contact, json: JSONObject) {
        val code = json.optString("t")
        var type = MsgType.of(code)
        var text = if (json.isNull("text")) null else json.optString("text")
        // (A sticker of the app's own that this version doesn't have yet counts as unknown, too.)
        val own = json.optString("own").takeIf { type == MsgType.STICKER && it.isNotEmpty() }?.let { Graph.stickers.own(it) }
        val unknown = type.code != code || type in LOCAL_TYPES || (type == MsgType.STICKER && json.has("own") && own == null)
        if (unknown) {
            // From a newer version of the app: show something rather than nothing.
            type = MsgType.TEXT
            text = text ?: "(A kind of message this version can't show. Update the app to see it.)"
        } else if (type == MsgType.LIVE || type == MsgType.STICKER) {
            text = null // (that's for older versions)
        }
        val data = JSONObject(json.toString()).apply {
            if (!unknown) remove("t") // (else kept, for after the update)
            remove("text")
            remove("at")
            LOCAL_STATE_KEYS.forEach(::remove)
        }
        // A sticker that's on this phone already isn't downloaded again.
        val sticker = own?.path ?: data.optString("hash").takeIf { type == MsgType.STICKER }?.let { Graph.stickers.find(it)?.path }
        if (sticker != null) {
            data.optString("blob").takeIf { it.isNotEmpty() }?.let(::addBlobAck)
            data.remove("blob")
            data.remove("fk")
        }
        val now = System.currentTimeMillis()
        val sentAt = json.optLong("at", 0L).takeIf { it > 0 } ?: m.ts
        val open = openPeer == m.from
        val message = ChatMessage(
            id = m.id,
            peer = m.from,
            outgoing = false,
            type = type,
            text = text,
            data = data,
            media = sticker,
            state = if (open) MsgState.SEEN else MsgState.RECEIVED,
            createdAt = sentAt,
            sortAt = if (m.ts > 0) m.ts else now,
        )
        if (!db.insertMessage(message)) return
        db.touchContact(m.from, message.sortAt, if (open) 0 else 1)
        queueReceipt(m.from, "d", m.id)
        if (open && _readReceipts.value) queueReceipt(m.from, "r", m.id)
        changed(m.from)
        _incoming.tryEmit(message)
        if (type == MsgType.SOS) {
            ChatNotifications.showSos(app, contact, message)
        } else if (type == MsgType.LIVE && data.has("lk")) {
            if (!open) LiveNotifications.showStarted(app, contact, data.optString("live"))
        } else if (!open) {
            ChatNotifications.showConversation(app, contact, db.unseen(m.from))
        }
    }

    private fun applyReceipt(peer: String, json: JSONObject) {
        fun ids(key: String): List<String> {
            val list = json.optJSONArray(key) ?: return emptyList()
            return (0 until list.length()).mapNotNull { i -> list.optString(i).takeIf { it.isNotEmpty() } }
                .filter { id -> db.message(id)?.let { it.peer == peer && it.outgoing } == true }
        }
        val unneeded = json.optJSONArray("drop")?.strings().orEmpty()
        if (unneeded.isNotEmpty()) {
            unneeded.take(MAX_DROP).forEach(::addBlobAck)
            scope.launch { flushBlobAcks() }
        }
        var any = db.raiseState(ids("d"), MsgState.DELIVERED) > 0
        any = db.raiseState(ids("r"), MsgState.READ) > 0 || any
        for (id in ids("p")) {
            val m = db.message(id) ?: continue
            db.updateData(id, JSONObject(m.data.toString()).put("heard", true))
            any = true
        }
        for (over in json.optJSONArray("le")?.strings().orEmpty().take(MAX_LIVE_ENDS)) {
            val (liveId, metres, ms) = (over.split('|') + listOf("", "")).take(3)
            LiveNotifications.cancel(app, liveId)
            any = closeLive(liveId, peer, metres.toIntOrNull() ?: 0, ms.toLongOrNull() ?: 0) || any
        }
        for (id in ids("x")) {
            val m = db.message(id) ?: continue
            if (m.data.optBoolean("resent")) continue // once only: don't loop with a broken phone
            db.updateData(id, JSONObject(m.data.toString()).put("resent", true))
            // They couldn't open it, probably with a new key after a reinstall: fetch it, then send again.
            scope.launch {
                runCatching { pullContacts() }
                db.message(id)?.let(::requeue)
            }
            any = true
        }
        if (any) changed(peer)
    }

    // ---------------------------------------------------------------- files

    /** Downloads (and opens) the voice notes and photos sent to you that aren't here yet. False: try again later. */
    private suspend fun downloadPending(): Boolean {
        if (!ready) return true
        return downloadLock.withLock {
            withContext(io) {
                var ok = true
                for (m in db.pendingMedia()) {
                    val blobId = m.data.optString("blob")
                    val fileKey = m.data.optString("fk")
                    try {
                        val sealed = Graph.server.downloadBlob(blobId)
                        if (sealed == null) {
                            markLost(m, "gone")
                            continue
                        }
                        val plain = E2e.openFile(fileKey, sealed)
                        val file = if (m.type == MsgType.STICKER) {
                            Graph.stickers.keep(plain)?.let { File(it.path) } ?: throw E2e.OpenError("not a sticker")
                        } else {
                            File(mediaDir, "${m.id}.${extensionFor(m.type)}").apply { writeBytes(plain) }
                        }
                        val data = JSONObject(m.data.toString()).apply {
                            remove("blob")
                            remove("fk")
                        }
                        db.updateData(m.id, data, media = file.path)
                        addBlobAck(blobId)
                        changed(m.peer)
                        _downloaded.tryEmit(m.copy(data = data, media = file.path))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: IOException) {
                        ok = false // offline
                        break
                    } catch (e: E2e.OpenError) {
                        markLost(m, "damaged")
                        addBlobAck(blobId)
                    } catch (e: ServerError) {
                        if (e.retryable || e.status == 401) {
                            ok = false
                            break
                        }
                        markLost(m, e.code)
                    }
                }
                flushBlobAcks()
                ok
            }
        }
    }

    internal fun markLost(m: ChatMessage, reason: String) {
        m.data.optJSONArray("parts")?.let(::release)
        val data = JSONObject(m.data.toString()).apply {
            remove("blob")
            remove("parts")
            remove("fk")
            put("lost", reason)
        }
        db.updateData(m.id, data)
        changed(m.peer)
    }

    /** Has the server delete files for this phone that aren't needed any more. */
    internal fun release(files: JSONArray) {
        files.strings().forEach(::addBlobAck)
        scope.launch { flushBlobAcks() }
    }

    /** Downloaded files to delete from the server (kept here until the server confirms). */
    private fun addBlobAck(blobId: String) {
        val set = prefs.getStringSet(KEY_BLOB_ACKS, emptySet()).orEmpty() + blobId
        prefs.edit { putStringSet(KEY_BLOB_ACKS, set) }
    }

    private suspend fun flushBlobAcks() {
        val pending = prefs.getStringSet(KEY_BLOB_ACKS, emptySet()).orEmpty()
        if (pending.isEmpty()) return
        try {
            pending.chunked(100).forEach { Graph.server.ackInbox(null, emptyList(), it) }
            val left = prefs.getStringSet(KEY_BLOB_ACKS, emptySet()).orEmpty() - pending
            prefs.edit { putStringSet(KEY_BLOB_ACKS, left) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Next time.
        }
    }

    private fun extensionFor(type: MsgType) = when (type) {
        MsgType.VOICE -> "m4a"
        MsgType.PHOTO -> "jpg"
        MsgType.VIDEO -> "mp4"
        else -> "bin"
    }

    /** A new file in the chat folder, e.g. for a voice note being recorded. */
    fun newMediaFile(prefix: String, extension: String): File =
        File(mediaDir, "$prefix-${System.currentTimeMillis()}-${random.nextInt(1_000_000)}.$extension")

    private fun deleteMedia(path: String) {
        val file = File(path)
        if (file.parentFile == mediaDir) file.delete()
    }

    /** Deletes files no message points at any more (left over from a cancelled recording, say). */
    private suspend fun cleanUpMedia() {
        val used = db.mediaFiles()
        val cutoff = System.currentTimeMillis() - 60 * 60 * 1000L
        mediaDir.listFiles()?.forEach { file ->
            // A video's picture, and what's here of one still coming, are named after its message.
            if (file.path !in used && file.lastModified() < cutoff && !db.hasMessage(file.nameWithoutExtension)) file.delete()
        }
        Graph.stickers.tidy(used)
    }

    // ---------------------------------------------------------------- calls in the history

    /**
     * Notes a call in the conversation. [outcome]: ended, missed, declined, no_answer, cancelled,
     * busy or failed. [durationMs] for calls that connected.
     */
    fun logCall(peer: String, outgoing: Boolean, outcome: String, durationMs: Long?) {
        scope.launch {
            if (db.contact(peer) == null) return@launch
            val now = System.currentTimeMillis()
            val data = JSONObject().put("outcome", outcome)
            if (durationMs != null) data.put("dur", durationMs)
            val missed = !outgoing && outcome == "missed"
            val state = when {
                outgoing -> MsgState.SENT
                missed && openPeer != peer -> MsgState.RECEIVED
                else -> MsgState.SEEN
            }
            db.insertMessage(ChatMessage(newId(), peer, outgoing, MsgType.CALL, null, data, null, state, now, now))
            db.touchContact(peer, now, if (state == MsgState.RECEIVED) 1 else 0)
            changed(peer)
        }
    }

    /** A note from the app in the conversation (local only), e.g. that a call was recorded. */
    fun note(peer: String, text: String) {
        scope.launch {
            if (db.contact(peer) == null) return@launch
            val now = System.currentTimeMillis()
            db.insertMessage(ChatMessage(newId(), peer, false, MsgType.SYSTEM, text, JSONObject(), null, MsgState.SEEN, now, now))
            db.touchContact(peer, now, 0)
            changed(peer)
        }
    }

    // ---------------------------------------------------------------- moving phones

    /** Forgets all chats on this phone (after the account moved to another phone). */
    suspend fun wipe() = withContext(io) {
        wiped = true
        startedAt = 0L
        videos.stopAll()
        db.close()
        app.deleteDatabase("chats.db")
        mediaDir.deleteRecursively()
        prefs.edit { clear() }
        synchronized(receipts) { receipts.clear() }
        _sync.value = Sync()
        changed(ALL)
    }

    // ---------------------------------------------------------------- helpers

    private fun reloadSummaries() {
        val contacts = db.contacts()
        val last = db.lastMessages()
        _summaries.value = contacts.map { ChatSummary(it, last[it.uid]) }
            .sortedWith(compareByDescending<ChatSummary> { it.activityAt }.thenBy { it.contact.name.lowercase() })
    }

    internal fun changed(peer: String) {
        _changes.tryEmit(peer)
    }

    internal fun newId(): String = E2e.b64(ByteArray(16).also(random::nextBytes))

    internal fun friendly(e: Throwable): String = when (e) {
        is IOException -> "No connection to the server."
        is ServerError -> when (e.code) {
            "not_found" -> "The server needs updating for this. Deploy the latest server (npx wrangler deploy in server/worker)."
            else -> "The server said ${e.code} (HTTP ${e.status})."
        }
        else -> e.message ?: "Something went wrong."
    }

    companion object {
        const val ALL = "*"
        /** Server version with contacts, messages and group rooms. */
        const val MIN_SERVER = 3
        const val MAX_TEXT = 1800
        const val MAX_CAPTION = 600
        /** What's taken from the keyboard: a picture may be big (it's made smaller), a sticker isn't. */
        private const val MAX_CHOSEN_BYTES = 30_000_000L
        private const val MAX_STICKER_SIDE = 640
        const val MAX_CONTACTS = 500
        const val KIND_MSG = "msg"
        const val KIND_RCPT = "rcpt"
        /** In the outbox only: a video still to be converted and uploaded. Becomes [KIND_MSG] after that. */
        const val KIND_VIDEO = "video"
        internal const val MAX_TRIES = 60
        private const val TAG = "AudioRouter"
        private const val MAX_PAGES = 30
        private const val RECEIPT_IDS = 120
        private const val MAX_DROP = 200
        private const val MAX_LIVE_ENDS = 20
        private const val LIVE_FALLBACK = "🏍 I'm sharing my ride live. Update the app to follow it on the map."
        private const val START_GAP_MS = 20_000L
        private const val CONTACTS_GAP_MS = 60_000L
        private const val RECHECK_GAP_MS = 5_000L
        private const val KEY_LOADED = "loaded"
        private const val KEY_READ_RECEIPTS = "readReceipts"
        private const val KEY_BLOB_ACKS = "blobAcks"
        /** Never sent: calls and the app's own notes. */
        val LOCAL_TYPES = setOf(MsgType.CALL, MsgType.SYSTEM)
        /** Kept only on this phone, never sent along. */
        private val LOCAL_KEYS = listOf("error", "played", "heard", "resent", "lost", "blob", "fk", "size")
        /** Ones a sender could set to fake local state. */
        private val LOCAL_STATE_KEYS = listOf("error", "played", "heard", "resent", "lost") + VideoLanes.STATE_KEYS
    }
}
