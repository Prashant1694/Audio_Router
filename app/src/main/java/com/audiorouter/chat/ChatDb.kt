package com.audiorouter.chat

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.audiorouter.data.Person
import org.json.JSONObject

/** What a chat line is. Stored as [code]. */
enum class MsgType(val code: String) {
    TEXT("text"),
    VOICE("voice"),
    PHOTO("photo"),
    /** A video, sent in pieces (see [VideoLanes]). */
    VIDEO("video"),
    /** An automatic reply, e.g. "Riding right now, I'll call you back". */
    AUTO("auto"),
    /** Crash detected / help needed, with a location. */
    SOS("sos"),
    /** "Reached home safely". */
    ARRIVED("arrived"),
    LOCATION("loc"),
    /** A sticker: a small picture with a clear background, maybe moving. */
    STICKER("sticker"),
    /** A ride to follow live (see [com.audiorouter.live.LiveRides]). */
    LIVE("live"),
    /** A call (missed, incoming, outgoing): local only, never sent. */
    CALL("call"),
    /** A note from the app itself, e.g. "Couldn't read a message". Local only. */
    SYSTEM("system"),
    ;

    companion object {
        fun of(code: String?): MsgType = entries.firstOrNull { it.code == code } ?: TEXT
    }
}

/** Where a message is. Outgoing: 0..3 or FAILED. Incoming: 10.. */
object MsgState {
    const val PENDING = 0
    const val SENT = 1
    const val DELIVERED = 2
    const val READ = 3
    const val FAILED = -1
    const val RECEIVED = 10
    const val SEEN = 11
}

data class ChatMessage(
    val id: String,
    val peer: String,
    val outgoing: Boolean,
    val type: MsgType,
    val text: String?,
    val data: JSONObject,
    /** Local file (voice note, photo or video), once recorded, converted or downloaded. */
    val media: String?,
    val state: Int,
    val createdAt: Long,
    val sortAt: Long,
) {
    val durationMs: Long get() = data.optLong("dur", 0L)
    val played: Boolean get() = data.optBoolean("played", false)
    val lat: Double? get() = if (data.has("lat")) data.optDouble("lat") else null
    val lng: Double? get() = if (data.has("lng")) data.optDouble("lng") else null
    /** Waiting for its file to download. */
    val mediaPending: Boolean get() = media == null && (data.has("blob") || data.has("parts"))
}

data class Contact(
    val uid: String,
    val name: String,
    val key: String?,
    val status: String?,
    val statusAt: Long?,
    val seenAt: Long?,
    /** Answered automatically while you ride, if you choose so. */
    val favourite: Boolean,
    /** Told when you need help (crash, SOS). */
    val sos: Boolean,
    /** Told when you reach a saved place. */
    val arrival: Boolean,
    val lastAt: Long?,
    val unread: Int,
    val removed: Boolean,
) {
    fun toPerson() = Person(uid, name, seenAt, key, status, statusAt)
    val riding: Boolean get() = status == Person.STATUS_RIDING
}

/** One waiting send. [payload] is the message before sealing; [blob]: the uploaded file, once done. */
data class OutboxItem(
    val id: String,
    val peer: String,
    val kind: String,
    val payload: JSONObject,
    val media: String?,
    val blob: JSONObject?,
    val tries: Int,
)

/**
 * The phone's chat history, contact list and outbox, in plain SQLite. History never leaves the
 * phone (the server only holds messages until they are delivered).
 */
class ChatDb(context: Context) : SQLiteOpenHelper(context, "chats.db", null, 1) {

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE messages (
                id TEXT PRIMARY KEY,
                peer TEXT NOT NULL,
                outgoing INTEGER NOT NULL,
                type TEXT NOT NULL,
                body TEXT,
                data TEXT,
                media TEXT,
                state INTEGER NOT NULL,
                created_at INTEGER NOT NULL,
                sort_at INTEGER NOT NULL
            )""",
        )
        db.execSQL("CREATE INDEX messages_peer ON messages(peer, sort_at)")
        db.execSQL(
            """CREATE TABLE contacts (
                uid TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                key TEXT,
                status TEXT,
                status_at INTEGER,
                seen_at INTEGER,
                favourite INTEGER NOT NULL DEFAULT 0,
                sos INTEGER NOT NULL DEFAULT 0,
                arrival INTEGER NOT NULL DEFAULT 0,
                last_at INTEGER,
                unread INTEGER NOT NULL DEFAULT 0,
                removed INTEGER NOT NULL DEFAULT 0
            )""",
        )
        db.execSQL(
            """CREATE TABLE outbox (
                id TEXT PRIMARY KEY,
                peer TEXT NOT NULL,
                kind TEXT NOT NULL,
                payload TEXT NOT NULL,
                media TEXT,
                blob TEXT,
                tries INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL
            )""",
        )
        // Receipts and other control messages already handled (ids), so repeats are ignored.
        db.execSQL("CREATE TABLE handled (id TEXT PRIMARY KEY, at INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    // ---------------------------------------------------------------- messages

    fun insertMessage(m: ChatMessage): Boolean {
        val values = ContentValues().apply {
            put("id", m.id)
            put("peer", m.peer)
            put("outgoing", if (m.outgoing) 1 else 0)
            put("type", m.type.code)
            put("body", m.text)
            put("data", m.data.toString())
            put("media", m.media)
            put("state", m.state)
            put("created_at", m.createdAt)
            put("sort_at", m.sortAt)
        }
        return writableDatabase.insertWithOnConflict("messages", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }

    fun message(id: String): ChatMessage? =
        readableDatabase.rawQuery("SELECT * FROM messages WHERE id = ?", arrayOf(id)).use { c ->
            if (c.moveToFirst()) c.toMessage() else null
        }

    fun hasMessage(id: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM messages WHERE id = ? UNION SELECT 1 FROM handled WHERE id = ?", arrayOf(id, id))
            .use { it.moveToFirst() }

    fun markHandled(id: String) {
        writableDatabase.execSQL("INSERT OR IGNORE INTO handled (id, at) VALUES (?, ?)", arrayOf<Any>(id, System.currentTimeMillis()))
        // Keep a few weeks of ids: enough for any repeat the server could still send.
        writableDatabase.execSQL("DELETE FROM handled WHERE at < ?", arrayOf(System.currentTimeMillis() - 40L * 24 * 3600 * 1000))
    }

    /** The latest [limit] messages with [peer], oldest first. */
    fun conversation(peer: String, limit: Int = 500): List<ChatMessage> =
        readableDatabase.rawQuery(
            "SELECT * FROM (SELECT * FROM messages WHERE peer = ? ORDER BY sort_at DESC, rowid DESC LIMIT ?) ORDER BY sort_at, rowid",
            arrayOf(peer, limit.toString()),
        ).use { c -> buildList { while (c.moveToNext()) add(c.toMessage()) } }

    fun lastMessages(): Map<String, ChatMessage> =
        readableDatabase.rawQuery(
            """SELECT m.* FROM messages m JOIN (SELECT peer, MAX(sort_at) AS s FROM messages GROUP BY peer) l
               ON m.peer = l.peer AND m.sort_at = l.s""",
            null,
        ).use { c -> buildMap { while (c.moveToNext()) c.toMessage().let { put(it.peer, it) } } }

    fun setState(id: String, state: Int) {
        writableDatabase.execSQL("UPDATE messages SET state = ? WHERE id = ?", arrayOf<Any>(state, id))
    }

    /** Raises outgoing messages to [state] (never lowers: "read" stays read if "delivered" comes late). */
    fun raiseState(ids: List<String>, state: Int): Int {
        var n = 0
        writableDatabase.beginTransaction()
        try {
            for (id in ids) {
                val stmt = writableDatabase.compileStatement(
                    "UPDATE messages SET state = ? WHERE id = ? AND outgoing = 1 AND state >= 0 AND state < ?",
                )
                stmt.bindLong(1, state.toLong())
                stmt.bindString(2, id)
                stmt.bindLong(3, state.toLong())
                n += stmt.executeUpdateDelete()
            }
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
        return n
    }

    fun updateData(id: String, data: JSONObject, media: String? = null) {
        val values = ContentValues().apply {
            put("data", data.toString())
            if (media != null) put("media", media)
        }
        writableDatabase.update("messages", values, "id = ?", arrayOf(id))
    }

    /** Changes a message's data as it is now, so two changes at about the same time both count. */
    fun editData(id: String, media: String? = null, change: JSONObject.() -> Unit) {
        val m = message(id) ?: return
        updateData(id, m.data.apply(change), media)
    }

    /** The latest [limit] incoming messages from [peer] you haven't seen yet, oldest first. */
    fun unseen(peer: String, limit: Int = 8): List<ChatMessage> =
        readableDatabase.rawQuery(
            """SELECT * FROM (SELECT * FROM messages WHERE peer = ? AND outgoing = 0 AND state = ?
               ORDER BY sort_at DESC, rowid DESC LIMIT ?) ORDER BY sort_at, rowid""",
            arrayOf(peer, MsgState.RECEIVED.toString(), limit.toString()),
        ).use { c -> buildList { while (c.moveToNext()) add(c.toMessage()) } }

    /** Incoming messages from [peer] you haven't seen yet; marks them seen. */
    fun markSeen(peer: String): List<ChatMessage> {
        val unseen = readableDatabase.rawQuery(
            "SELECT * FROM messages WHERE peer = ? AND outgoing = 0 AND state = ?",
            arrayOf(peer, MsgState.RECEIVED.toString()),
        ).use { c -> buildList { while (c.moveToNext()) add(c.toMessage()) } }
        writableDatabase.execSQL(
            "UPDATE messages SET state = ? WHERE peer = ? AND outgoing = 0 AND state = ?",
            arrayOf<Any>(MsgState.SEEN, peer, MsgState.RECEIVED),
        )
        writableDatabase.execSQL("UPDATE contacts SET unread = 0 WHERE uid = ?", arrayOf(peer))
        return unseen
    }

    fun deleteMessage(id: String) {
        writableDatabase.delete("messages", "id = ?", arrayOf(id))
    }

    fun clearConversation(peer: String) {
        writableDatabase.delete("messages", "peer = ?", arrayOf(peer))
        writableDatabase.execSQL("UPDATE contacts SET unread = 0 WHERE uid = ?", arrayOf(peer))
    }

    /** The live rides in your chat with [peer], the newest first. */
    fun liveMessages(peer: String): List<ChatMessage> =
        readableDatabase.rawQuery("SELECT * FROM messages WHERE peer = ? AND type = 'live' ORDER BY sort_at DESC LIMIT 40", arrayOf(peer))
            .use { c -> buildList { while (c.moveToNext()) add(c.toMessage()) } }

    /** The rides that began after [since] and that you can still follow, the newest first. */
    fun liveOffers(since: Long): List<ChatMessage> =
        readableDatabase.rawQuery(
            "SELECT * FROM messages WHERE type = 'live' AND outgoing = 0 AND sort_at > ? AND data LIKE '%\"lk\"%' ORDER BY sort_at DESC",
            arrayOf(since.toString()),
        ).use { c -> buildList { while (c.moveToNext()) add(c.toMessage()) } }

    /** Incoming messages whose file still has to be downloaded (but videos: see [pendingVideos]). */
    fun pendingMedia(): List<ChatMessage> =
        readableDatabase.rawQuery("SELECT * FROM messages WHERE outgoing = 0 AND media IS NULL AND data LIKE '%\"blob\"%'", null)
            .use { c -> buildList { while (c.moveToNext()) add(c.toMessage()) } }
            .filter { it.data.has("blob") }

    /** Incoming videos that aren't (all) here yet, oldest first. */
    fun pendingVideos(): List<ChatMessage> =
        readableDatabase.rawQuery(
            "SELECT * FROM messages WHERE type = 'video' AND outgoing = 0 AND media IS NULL AND data LIKE '%\"parts\"%' ORDER BY sort_at",
            null,
        ).use { c -> buildList { while (c.moveToNext()) add(c.toMessage()) } }

    /** Where in the gallery the videos you're sending come from, while they still have to be converted. */
    fun videoSources(): Set<String> =
        readableDatabase.rawQuery("SELECT * FROM messages WHERE type = 'video' AND outgoing = 1 AND data LIKE '%\"src\"%'", null)
            .use { c -> buildSet { while (c.moveToNext()) add(c.toMessage().data.optString("src")) } }

    /**
     * Videos that came while this phone had a version without videos: that one kept their data
     * under a placeholder text. True if there were any.
     */
    fun adoptVideos(): Boolean {
        val values = ContentValues().apply {
            put("type", MsgType.VIDEO.code)
            putNull("body")
        }
        return writableDatabase.update(
            "messages",
            values,
            "type = 'text' AND outgoing = 0 AND data LIKE '%\"parts\"%' AND data LIKE '%\"fk\"%' AND data LIKE '%\"dur\"%'",
            null,
        ) > 0
    }

    /** Messages of [type] that came while this phone's version couldn't show them, kept as a text meanwhile. */
    fun keptAsText(type: MsgType): List<ChatMessage> =
        readableDatabase.rawQuery("SELECT * FROM messages WHERE type = 'text' AND outgoing = 0 AND data LIKE ?", arrayOf("%\"t\":\"${type.code}\"%"))
            .use { c -> buildList { while (c.moveToNext()) add(c.toMessage()) } }

    /** What was [keptAsText] becomes what it is. */
    fun adopt(id: String, type: MsgType, data: JSONObject, media: String?) {
        val values = ContentValues().apply {
            put("type", type.code)
            putNull("body")
            put("data", data.toString())
            put("media", media)
        }
        writableDatabase.update("messages", values, "id = ?", arrayOf(id))
    }

    /** All media files the history still points at (to clean up leftovers). */
    fun mediaFiles(): Set<String> =
        readableDatabase.rawQuery("SELECT media FROM messages WHERE media IS NOT NULL", null)
            .use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } } +
            readableDatabase.rawQuery("SELECT media FROM outbox WHERE media IS NOT NULL", null)
                .use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }

    private fun Cursor.toMessage() = ChatMessage(
        id = getString(getColumnIndexOrThrow("id")),
        peer = getString(getColumnIndexOrThrow("peer")),
        outgoing = getInt(getColumnIndexOrThrow("outgoing")) == 1,
        type = MsgType.of(getString(getColumnIndexOrThrow("type"))),
        text = getString(getColumnIndexOrThrow("body")),
        data = runCatching { JSONObject(getString(getColumnIndexOrThrow("data")) ?: "{}") }.getOrElse { JSONObject() },
        media = getString(getColumnIndexOrThrow("media")),
        state = getInt(getColumnIndexOrThrow("state")),
        createdAt = getLong(getColumnIndexOrThrow("created_at")),
        sortAt = getLong(getColumnIndexOrThrow("sort_at")),
    )

    // ---------------------------------------------------------------- contacts

    fun contacts(includeRemoved: Boolean = false): List<Contact> =
        readableDatabase.rawQuery(
            "SELECT * FROM contacts ${if (includeRemoved) "" else "WHERE removed = 0"} ORDER BY name COLLATE NOCASE",
            null,
        ).use { c -> buildList { while (c.moveToNext()) add(c.toContact()) } }

    fun contact(uid: String): Contact? =
        readableDatabase.rawQuery("SELECT * FROM contacts WHERE uid = ?", arrayOf(uid)).use { c ->
            if (c.moveToFirst()) c.toContact() else null
        }

    /** The server's list is the truth: add or update those, mark the rest removed. */
    fun syncContacts(people: List<Person>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val keep = people.map { it.uid }.toSet()
            for (p in people) upsertContact(db, p)
            contacts(includeRemoved = true).filter { it.uid !in keep && !it.removed }.forEach {
                db.execSQL("UPDATE contacts SET removed = 1 WHERE uid = ?", arrayOf(it.uid))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun upsertContact(p: Person) = upsertContact(writableDatabase, p)

    private fun upsertContact(db: SQLiteDatabase, p: Person) {
        val values = ContentValues().apply {
            put("uid", p.uid)
            put("name", p.name)
            put("key", p.key)
            put("status", p.status)
            if (p.statusAt != null) put("status_at", p.statusAt) else putNull("status_at")
            if (p.lastSeenMs != null) put("seen_at", p.lastSeenMs) else putNull("seen_at")
            put("removed", 0)
        }
        if (db.update("contacts", values, "uid = ?", arrayOf(p.uid)) == 0) {
            db.insert("contacts", null, values)
        }
    }

    fun setContactFlag(uid: String, column: String, on: Boolean) {
        require(column in setOf("favourite", "sos", "arrival"))
        writableDatabase.execSQL("UPDATE contacts SET $column = ? WHERE uid = ?", arrayOf<Any>(if (on) 1 else 0, uid))
    }

    fun touchContact(uid: String, at: Long, unreadDelta: Int) {
        writableDatabase.execSQL(
            "UPDATE contacts SET last_at = MAX(COALESCE(last_at, 0), ?), unread = unread + ? WHERE uid = ?",
            arrayOf<Any>(at, unreadDelta, uid),
        )
    }

    fun markRemoved(uid: String) {
        writableDatabase.execSQL("UPDATE contacts SET removed = 1 WHERE uid = ?", arrayOf(uid))
    }

    private fun Cursor.toContact() = Contact(
        uid = getString(getColumnIndexOrThrow("uid")),
        name = getString(getColumnIndexOrThrow("name")),
        key = getString(getColumnIndexOrThrow("key")),
        status = getString(getColumnIndexOrThrow("status")),
        statusAt = longOrNull("status_at"),
        seenAt = longOrNull("seen_at"),
        favourite = getInt(getColumnIndexOrThrow("favourite")) == 1,
        sos = getInt(getColumnIndexOrThrow("sos")) == 1,
        arrival = getInt(getColumnIndexOrThrow("arrival")) == 1,
        lastAt = longOrNull("last_at"),
        unread = getInt(getColumnIndexOrThrow("unread")),
        removed = getInt(getColumnIndexOrThrow("removed")) == 1,
    )

    private fun Cursor.longOrNull(column: String): Long? {
        val i = getColumnIndexOrThrow(column)
        return if (isNull(i)) null else getLong(i)
    }

    // ---------------------------------------------------------------- outbox

    fun queue(item: OutboxItem) {
        val values = ContentValues().apply {
            put("id", item.id)
            put("peer", item.peer)
            put("kind", item.kind)
            put("payload", item.payload.toString())
            put("media", item.media)
            put("blob", item.blob?.toString())
            put("tries", item.tries)
            put("created_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("outbox", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** The next message (or receipt) to send. Videos still to be uploaded aren't in this queue. */
    fun nextOutbox(): OutboxItem? =
        outboxWhere("kind != '${Chats.KIND_VIDEO}' ORDER BY created_at, rowid LIMIT 1")

    /** The next video to convert and upload. */
    fun nextVideo(): OutboxItem? =
        outboxWhere("kind = '${Chats.KIND_VIDEO}' ORDER BY created_at, rowid LIMIT 1")

    fun outboxItem(id: String): OutboxItem? = outboxWhere("id = ?", id)

    private fun outboxWhere(where: String, vararg args: String): OutboxItem? =
        readableDatabase.rawQuery("SELECT * FROM outbox WHERE $where", args).use { c ->
            if (!c.moveToFirst()) return@use null
            OutboxItem(
                id = c.getString(c.getColumnIndexOrThrow("id")),
                peer = c.getString(c.getColumnIndexOrThrow("peer")),
                kind = c.getString(c.getColumnIndexOrThrow("kind")),
                payload = runCatching { JSONObject(c.getString(c.getColumnIndexOrThrow("payload"))) }.getOrElse { JSONObject() },
                media = c.getString(c.getColumnIndexOrThrow("media")),
                blob = c.getString(c.getColumnIndexOrThrow("blob"))?.let { runCatching { JSONObject(it) }.getOrNull() },
                tries = c.getInt(c.getColumnIndexOrThrow("tries")),
            )
        }

    fun setOutboxBlob(id: String, blob: JSONObject?) {
        val values = ContentValues().apply { put("blob", blob?.toString()) }
        writableDatabase.update("outbox", values, "id = ?", arrayOf(id))
    }

    /** Another piece of a video is up: it's getting somewhere, so earlier failed tries no longer count. */
    fun saveUploaded(id: String, uploaded: JSONObject) {
        val values = ContentValues().apply {
            put("blob", uploaded.toString())
            put("tries", 0)
        }
        writableDatabase.update("outbox", values, "id = ?", arrayOf(id))
    }

    fun bumpOutbox(id: String) {
        writableDatabase.execSQL("UPDATE outbox SET tries = tries + 1 WHERE id = ?", arrayOf(id))
    }

    fun removeOutbox(id: String) {
        writableDatabase.delete("outbox", "id = ?", arrayOf(id))
    }
}
