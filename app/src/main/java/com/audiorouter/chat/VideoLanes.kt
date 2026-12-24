package com.audiorouter.chat

import android.app.Application
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.net.toUri
import com.audiorouter.Graph
import com.audiorouter.data.E2e
import com.audiorouter.data.ServerError
import com.audiorouter.media.Videos
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Videos in chats. Converting one and moving it can take minutes, so they have lanes of their
 * own, one for sending and one for collecting: messages, voice notes and help alerts never wait
 * behind a video.
 *
 * Sending: you pick a video → its message appears right away → this phone converts it
 * ([Videos]) → it's sealed and uploaded in pieces (the server takes 1.5 MB per file) → the
 * message with the pieces' ids goes out like any other. Collecting is the same backwards. Both
 * go on where they stopped after a lost connection or a restart, and [OutboxJob] keeps the app
 * running for them when you leave it.
 *
 * The message, before sealing: {"t": "video", "at", "w", "h", "dur" (ms), "th" (a tiny picture),
 * "parts": [file ids], "fk" (the key they're sealed with), "size" (bytes)}.
 *
 * Kept only on this phone, in the message's data: "src" (the video in the gallery, until it's
 * converted), "starts" (how often converting it was started), "got" and "gotBytes" (pieces saved
 * so far), "want" (you tapped to get it).
 *
 * Everything here runs on the chat's worker thread ([scope]) unless it says otherwise.
 */
class VideoLanes internal constructor(
    private val app: Application,
    private val chats: Chats,
    private val scope: CoroutineScope,
) {
    enum class Stage { PREPARING, SENDING, GETTING }

    /** What's happening to a video, and how far it is (0 to 1). */
    data class Progress(val stage: Stage, val fraction: Float)

    private val db get() = chats.db
    private val sendLock = Mutex()
    private val getLock = Mutex()
    private val sendTrigger = Channel<Unit>(Channel.CONFLATED)
    private val getTrigger = Channel<Unit>(Channel.CONFLATED)
    private val running = ConcurrentHashMap<String, Job>()

    private val _progress = MutableStateFlow<Map<String, Progress>>(emptyMap())
    /** The videos being worked on right now, by message id. */
    val progress: StateFlow<Map<String, Progress>> = _progress.asStateFlow()

    init {
        scope.launch { for (go in sendTrigger) quietly { sendAll() } }
        scope.launch { for (go in getTrigger) quietly { getAll() } }
    }

    private suspend fun quietly(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Moving videos failed", e)
        }
    }

    /** Sends and collects what's waiting, now and (with the app closed) as soon as there's a connection. */
    internal fun work() {
        sendTrigger.trySend(Unit)
        getTrigger.trySend(Unit)
        val waiting = db.pendingVideos()
        if (db.nextVideo() != null || waiting.any(::wanted)) {
            OutboxJob.scheduleVideos(app, now = true)
        } else if (waiting.isNotEmpty()) {
            OutboxJob.scheduleVideos(app, onWifi = true)
        }
    }

    /**
     * For [OutboxJob]: waits until every video that can go has gone. True if nothing is left to do.
     * The work itself goes on in the app even if this wait is cut short.
     */
    suspend fun finish(): Boolean = scope.async {
        do {
            val sent = async { runCatching { sendAll() }.getOrDefault(false) }
            val got = async { runCatching { getAll() }.getOrDefault(false) }
            if (!(sent.await() and got.await())) return@async false
            // While one lane was still busy, the other may have got something new to do.
        } while (chats.ready && (db.nextVideo() != null || db.pendingVideos().any { wanted(it) && !noRoomFor(it) }))
        true
    }.await()

    // ---------------------------------------------------------------- sending

    /** Queues the video at [uri] (from the phone's picker). Null when it's on its way, else why it can't go. */
    internal suspend fun send(peer: String, uri: Uri): String? {
        val info = withContext(Dispatchers.IO) { Videos.info(app, uri) } ?: return "Couldn't read that video."
        if (info.durationMs >= Videos.MAX_MS + 1000) {
            return "Videos can be up to 3 minutes long. Trim this one in your gallery first." // (Android shows two lines.)
        }
        val id = chats.newId()
        val tiny = withContext(Dispatchers.IO) { Videos.poster(app, uri, posterFile(id)) }
        val now = System.currentTimeMillis()
        val data = JSONObject()
            .put("src", uri.toString())
            .put("w", info.width)
            .put("h", info.height)
            .put("dur", info.durationMs)
        if (tiny != null) data.put("th", tiny)
        db.insertMessage(ChatMessage(id, peer, true, MsgType.VIDEO, null, data, null, MsgState.PENDING, now, now))
        // Converting may have to go on after a restart: keep the access the picker gave (until [tidy]).
        runCatching { app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        db.touchContact(peer, now, 0)
        queue(id, peer)
        chats.changed(peer)
        return null
    }

    /** Puts a video message (new, or one that failed) in the queue. */
    internal fun queue(id: String, peer: String) {
        db.editData(id) { remove("starts") }
        db.queue(OutboxItem(id, peer, Chats.KIND_VIDEO, JSONObject(), null, null, 0))
        work()
    }

    /** Converts and uploads the waiting videos, one by one. True if none is left; false: try again later. */
    private suspend fun sendAll(): Boolean = sendLock.withLock {
        var ok = true
        while (ok && chats.ready) {
            val item = db.nextVideo() ?: break
            ok = stoppable(item.id) { sendOne(item) }
        }
        val done = db.nextVideo() == null
        if (!done) OutboxJob.scheduleVideos(app)
        done
    }

    /** True when done with [item] (uploaded, or given up on); false to try again later. */
    private suspend fun sendOne(item: OutboxItem): Boolean {
        val m = db.message(item.id)
        if (m == null) {
            db.removeOutbox(item.id)
            return true
        }
        val contact = db.contact(item.peer)
        val hopeless = when {
            item.tries >= Chats.MAX_TRIES -> "gave_up"
            contact == null || contact.removed -> "not_contact"
            contact.key == null -> "no_key"
            else -> null
        }
        if (hopeless != null) return giveUp(item, hopeless)
        return try {
            val file = m.media?.let(::File)?.takeIf { it.exists() } ?: prepare(m)
            upload(item, file)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Videos.Failed) {
            giveUp(item, e.reason)
        } catch (e: ServerError) {
            if (e.retryable || e.status == 401 || e.code == "not_found") later(item) else giveUp(item, e.code)
        } catch (e: IOException) {
            later(item)
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't send the video ${item.id}", e)
            giveUp(item, "error")
        } finally {
            hide(item.id)
        }
    }

    private fun later(item: OutboxItem): Boolean {
        db.bumpOutbox(item.id)
        return false
    }

    private fun giveUp(item: OutboxItem, reason: String): Boolean {
        chats.drop(db.outboxItem(item.id) ?: item, reason)
        return true
    }

    /** Converts the picked video into this message's own file. */
    private suspend fun prepare(m: ChatMessage): File {
        show(m.id, Stage.PREPARING, 0f)
        val source = m.data.optString("src").takeIf { it.isNotEmpty() }?.toUri() ?: throw Videos.Failed("file_missing")
        val info = withContext(Dispatchers.IO) { Videos.info(app, source) } ?: throw Videos.Failed("file_missing")
        if (chats.mediaDir.usableSpace < Videos.MAX_BYTES * 2 + SPARE_BYTES) throw Videos.Failed("no_space")
        // Should a video ever crash the app, it mustn't do so again at every start.
        val starts = m.data.optInt("starts")
        if (starts >= MAX_STARTS) throw Videos.Failed("video_failed")
        db.editData(m.id) { put("starts", starts + 1) }
        val making = unfinishedFile(m.id)
        Videos.make(app, source, info, Graph.sound.current.lowData, making) { show(m.id, Stage.PREPARING, it) }
        val file = File(chats.mediaDir, "${m.id}.mp4")
        val (made, tiny) = withContext(Dispatchers.IO) {
            if (!making.renameTo(file)) throw Videos.Failed("video_failed")
            Videos.info(app, file) to Videos.poster(file, posterFile(m.id))
        }
        db.editData(m.id, media = file.path) {
            remove("src")
            remove("starts")
            if (made != null) put("w", made.width).put("h", made.height).put("dur", made.durationMs)
            if (tiny != null) put("th", tiny)
        }
        chats.changed(m.peer)
        return file
    }

    /** Uploads [file] piece by piece, then hands the message over to the normal queue. */
    private suspend fun upload(item: OutboxItem, file: File) {
        val size = file.length()
        val count = pieces(size)
        // Which pieces are up already, from an earlier try with this same file.
        val up = item.blob?.takeIf { it.optLong("size") == size }
            ?: JSONObject().put("fk", E2e.newFileKey()).put("size", size).put("parts", JSONArray())
        val fileKey = up.getString("fk")
        val parts = up.getJSONArray("parts")
        show(item.id, Stage.SENDING, parts.length().toFloat() / count)
        while (parts.length() < count) {
            val i = parts.length()
            val sealed = withContext(Dispatchers.IO) { E2e.sealPart(fileKey, piece(file, i), i, count) }
            val id = Graph.server.uploadBlob(item.peer, sealed) { sent ->
                show(item.id, Stage.SENDING, (i + sent.toFloat() / sealed.size) / count)
            }
            parts.put(id)
            db.saveUploaded(item.id, up)
        }
        val m = db.message(item.id) ?: return
        val payload = JSONObject()
            .put("t", MsgType.VIDEO.code)
            .put("at", m.createdAt)
            .put("w", m.data.optInt("w"))
            .put("h", m.data.optInt("h"))
            .put("dur", m.durationMs)
            .put("parts", parts)
            .put("fk", fileKey)
            .put("size", size)
        m.data.optString("th").takeIf { it.isNotEmpty() }?.let { payload.put("th", it) }
        db.queue(OutboxItem(item.id, item.peer, Chats.KIND_MSG, payload, null, null, 0))
        chats.flushOutbox()
    }

    // ---------------------------------------------------------------- collecting

    /** Gets a video you tapped, whatever "Use less data" says. */
    fun get(id: String) {
        scope.launch {
            db.editData(id) { put("want", true) }
            work()
        }
    }

    /** With "Use less data", videos wait for Wi-Fi or a tap. */
    private fun wanted(m: ChatMessage): Boolean {
        if (m.data.optBoolean("want") || !Graph.sound.current.lowData) return true
        val network = app.getSystemService(ConnectivityManager::class.java)
        return network?.isActiveNetworkMetered == false
    }

    /** Collects the videos sent to you. True if none is left to get now; false: try again later. */
    private suspend fun getAll(): Boolean = getLock.withLock {
        val tried = mutableSetOf<String>()
        var ok = true
        while (ok && chats.ready) {
            val m = db.pendingVideos().firstOrNull { it.id !in tried && wanted(it) } ?: break
            tried += m.id
            ok = stoppable(m.id) { getOne(m) }
        }
        if (!ok) OutboxJob.scheduleVideos(app)
        ok
    }

    /** True when done with [m] (saved, or it can't be had); false to try again later. */
    private suspend fun getOne(m: ChatMessage): Boolean {
        val parts = m.data.optJSONArray("parts") ?: JSONArray()
        val count = parts.length()
        val fileKey = m.data.optString("fk")
        val size = m.data.optLong("size")
        if (count !in 1..MAX_PIECES || fileKey.isEmpty()) {
            lose(m, "damaged")
            return true
        }
        if (chats.mediaDir.usableSpace < size + SPARE_BYTES) return true // (the bubble says so)
        show(m.id, Stage.GETTING, 0f)
        val unfinished = unfinishedFile(m.id)
        return try {
            var got = m.data.optInt("got")
            var bytes = m.data.optLong("gotBytes")
            if (got !in 0..count || unfinished.length() < bytes) {
                got = 0
                bytes = 0
            }
            while (got < count) {
                val i = got
                show(m.id, Stage.GETTING, i.toFloat() / count)
                val sealed = Graph.server.downloadBlob(parts.getString(i)) { here ->
                    // (Only the last piece is smaller than the others.)
                    show(m.id, Stage.GETTING, (i + (here.toFloat() / PIECE_BYTES).coerceAtMost(1f)) / count)
                }
                if (sealed == null) {
                    lose(m, "gone")
                    return true
                }
                bytes = withContext(Dispatchers.IO) { append(unfinished, bytes, E2e.openPart(fileKey, sealed, i, count)) }
                got++
                db.editData(m.id) { put("got", got).put("gotBytes", bytes) }
            }
            val file = File(chats.mediaDir, "${m.id}.mp4")
            withContext(Dispatchers.IO) {
                if (!unfinished.renameTo(file)) throw IOException("couldn't rename the video")
                Videos.poster(file, posterFile(m.id))
            }
            db.editData(m.id, media = file.path) { (listOf("parts", "fk") + STATE_KEYS).forEach(::remove) }
            chats.release(parts)
            chats.changed(m.peer)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: E2e.OpenError) {
            Log.w(TAG, "Couldn't open the video ${m.id}: ${e.message}")
            lose(m, "damaged")
            true
        } catch (e: ServerError) {
            if (e.retryable || e.status == 401) return false
            lose(m, e.code)
            true
        } catch (e: IOException) {
            false // offline: later
        } finally {
            hide(m.id)
        }
    }

    private fun lose(m: ChatMessage, reason: String) {
        unfinishedFile(m.id).delete()
        chats.markLost(m, reason)
    }

    // ---------------------------------------------------------------- files

    /** The picture to show for a video: from the video itself once it's here. */
    fun poster(m: ChatMessage): File? {
        val file = m.media?.let { File(it.substringBeforeLast('.') + ".jpg") } ?: posterFile(m.id)
        return file.takeIf { it.exists() }
    }

    /** There isn't room on this phone for the video [m]. */
    fun noRoomFor(m: ChatMessage): Boolean =
        m.mediaPending && chats.mediaDir.usableSpace < m.data.optLong("size") + SPARE_BYTES

    private fun posterFile(id: String) = File(chats.mediaDir, "$id.jpg")

    private fun unfinishedFile(id: String) = File(chats.mediaDir, "$id.part")

    /** Writes [bytes] at position [at] of [file], cutting off whatever was there after it. Returns the new length. */
    private fun append(file: File, at: Long, bytes: ByteArray): Long = RandomAccessFile(file, "rw").use { f ->
        f.setLength(at)
        f.seek(at)
        f.write(bytes)
        at + bytes.size
    }

    private fun piece(file: File, index: Int): ByteArray = RandomAccessFile(file, "r").use { f ->
        val from = index.toLong() * PIECE_BYTES
        f.seek(from)
        ByteArray(minOf(PIECE_BYTES.toLong(), f.length() - from).toInt()).also(f::readFully)
    }

    /** At each start: gives back access to videos in the gallery that nothing here needs any more. */
    internal fun tidy() {
        val needed = db.videoSources()
        // (A whole folder is WhatsApp's with the stickers, not a video: see StickerImport.)
        app.contentResolver.persistedUriPermissions.filter { !DocumentsContract.isTreeUri(it.uri) && it.uri.toString() !in needed }.forEach {
            runCatching { app.contentResolver.releasePersistableUriPermission(it.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
    }

    // ---------------------------------------------------------------- helpers

    /** Runs [work] so that [stop] can end it. True if it was stopped: on to the next one. */
    private suspend fun stoppable(id: String, work: suspend () -> Boolean): Boolean = coroutineScope {
        val job = async { work() }
        running[id] = job
        try {
            job.join()
            if (job.isCancelled) true else job.await()
        } finally {
            running.remove(id, job)
        }
    }

    /** Stops working on a video (its message is being deleted). */
    internal suspend fun stop(id: String) {
        running[id]?.cancelAndJoin()
    }

    internal suspend fun stopAll() = running.values.toList().forEach { it.cancelAndJoin() }

    /** Any thread. */
    private fun show(id: String, stage: Stage, fraction: Float) {
        _progress.update { all ->
            val old = all[id]
            val step = old == null || old.stage != stage || fraction - old.fraction >= 0.01f || fraction < old.fraction
            if (step) all + (id to Progress(stage, fraction.coerceIn(0f, 1f))) else all
        }
    }

    private fun hide(id: String) = _progress.update { it - id }

    companion object {
        private const val TAG = "AudioRouter"
        /** How much of a video goes in one upload (the server takes 1.5 MB, sealing adds a little). */
        private const val PIECE_BYTES = 1_400_000
        /** More than any video that can be sent: anything above isn't one of ours. */
        private const val MAX_PIECES = 60
        private const val MAX_STARTS = 3
        /** Room to leave free on the phone. */
        private const val SPARE_BYTES = 50_000_000L
        /** This phone's own notes in a message's data: never taken from what someone sends. */
        val STATE_KEYS = listOf("src", "starts", "got", "gotBytes", "want")

        /** How many pieces a file of [size] bytes goes in. */
        fun pieces(size: Long): Int = ((size + PIECE_BYTES - 1) / PIECE_BYTES).toInt()
    }
}
