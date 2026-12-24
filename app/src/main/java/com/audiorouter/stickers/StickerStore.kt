package com.audiorouter.stickers

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** A sticker on this phone. */
data class Sticker(
    /** Names its content; the same picture is kept once, whatever pack or chat it came with. */
    val hash: String,
    val path: String,
    val width: Int,
    val height: Int,
    /** How long one round of it takes; 0: a still picture. */
    val loopMs: Int,
    /** What it stands for, if known: "😂". */
    val emoji: String?,
    val bytes: Long,
    /** One of the app's own: every phone with the app has it, so only its name is sent. */
    val own: String? = null,
) {
    val moving: Boolean get() = loopMs > 0
    val gif: Boolean get() = path.endsWith(".gif")
}

data class StickerPack(val id: String, val name: String, val by: String?, val stickers: List<Sticker>, val addedAt: Long) {
    val bytes: Long get() = stickers.sumOf { it.bytes }
}

/**
 * Which stickers and packs you have, which ones you like and which you used last. The pictures
 * themselves are files in [Stickers.folder]. Call off the main thread.
 */
class StickerStore(context: Context, file: String? = "stickers.db") : SQLiteOpenHelper(context, file, null, 1) {
    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE stickers (
                hash TEXT PRIMARY KEY,
                path TEXT NOT NULL,
                w INTEGER NOT NULL,
                h INTEGER NOT NULL,
                loop_ms INTEGER NOT NULL,
                emoji TEXT,
                bytes INTEGER NOT NULL,
                own TEXT,
                used_at INTEGER,
                liked_at INTEGER
            )""",
        )
        db.execSQL("CREATE TABLE packs (id TEXT PRIMARY KEY, name TEXT NOT NULL, made_by TEXT, added_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE pack_stickers (pack TEXT NOT NULL, hash TEXT NOT NULL, n INTEGER NOT NULL, PRIMARY KEY (pack, hash))")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    /** Notes [s] if it's new here (its place among the used and liked ones stays). */
    fun put(s: Sticker) {
        val values = ContentValues().apply {
            put("hash", s.hash)
            put("path", s.path)
            put("w", s.width)
            put("h", s.height)
            put("loop_ms", s.loopMs)
            put("emoji", s.emoji)
            put("bytes", s.bytes)
            put("own", s.own)
        }
        val db = writableDatabase
        if (db.insertWithOnConflict("stickers", null, values, SQLiteDatabase.CONFLICT_IGNORE) == -1L) {
            if (s.emoji == null) values.remove("emoji")
            db.update("stickers", values, "hash = ?", arrayOf(s.hash))
        }
    }

    fun sticker(hash: String): Sticker? =
        readableDatabase.rawQuery("SELECT * FROM stickers WHERE hash = ?", arrayOf(hash)).use { c -> if (c.moveToFirst()) c.toSticker() else null }

    /** Everything that is in a pack. */
    fun packed(): Set<String> =
        readableDatabase.rawQuery("SELECT DISTINCT hash FROM pack_stickers", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }

    /** The ones you sent last, the latest first. */
    fun recent(limit: Int): List<Sticker> = list("SELECT * FROM stickers WHERE used_at IS NOT NULL ORDER BY used_at DESC LIMIT $limit")

    fun liked(): List<Sticker> = list("SELECT * FROM stickers WHERE liked_at IS NOT NULL ORDER BY liked_at DESC")

    private fun list(sql: String, vararg args: String): List<Sticker> =
        readableDatabase.rawQuery(sql, args).use { c -> buildList { while (c.moveToNext()) add(c.toSticker()) } }

    fun used(hash: String, at: Long) {
        writableDatabase.update("stickers", ContentValues().apply { put("used_at", at) }, "hash = ?", arrayOf(hash))
    }

    /** Takes it off the list of the last used ones. */
    fun forgetUse(hash: String) {
        writableDatabase.update("stickers", ContentValues().apply { putNull("used_at") }, "hash = ?", arrayOf(hash))
    }

    /** [at] null: not liked any more. */
    fun like(hash: String, at: Long?) {
        writableDatabase.update("stickers", ContentValues().apply { put("liked_at", at) }, "hash = ?", arrayOf(hash))
    }

    /** Saves many things at once: much quicker than one by one, and all or nothing. */
    fun together(changes: () -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            changes()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // ---------------------------------------------------------------- packs

    /** The packs with their stickers, the newest first; the app's own one at the end. */
    fun packs(): List<StickerPack> {
        val stickers = readableDatabase.rawQuery(
            "SELECT p.pack AS pack_id, s.* FROM pack_stickers p JOIN stickers s ON s.hash = p.hash ORDER BY p.pack, p.n",
            null,
        ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.toSticker()) } }.groupBy({ it.first }, { it.second })
        return readableDatabase.rawQuery("SELECT id, name, made_by, added_at FROM packs ORDER BY added_at DESC, name", null).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    add(StickerPack(id, c.getString(1), c.getString(2), stickers[id].orEmpty(), c.getLong(3)))
                }
            }
        }
    }

    /** Adds [hashes] to the end of pack [id], which is made if it's new. */
    fun addToPack(id: String, name: String, by: String?, hashes: List<String>, at: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val pack = ContentValues().apply {
                put("id", id)
                put("name", name)
                put("made_by", by)
                put("added_at", at)
            }
            db.insertWithOnConflict("packs", null, pack, SQLiteDatabase.CONFLICT_IGNORE)
            var n = db.rawQuery("SELECT COALESCE(MAX(n), 0) FROM pack_stickers WHERE pack = ?", arrayOf(id)).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
            for (hash in hashes) {
                val item = ContentValues().apply {
                    put("pack", id)
                    put("hash", hash)
                    put("n", ++n)
                }
                db.insertWithOnConflict("pack_stickers", null, item, SQLiteDatabase.CONFLICT_IGNORE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun renamePack(id: String, name: String) {
        writableDatabase.update("packs", ContentValues().apply { put("name", name) }, "id = ?", arrayOf(id))
    }

    fun deletePack(id: String) {
        writableDatabase.delete("pack_stickers", "pack = ?", arrayOf(id))
        writableDatabase.delete("packs", "id = ?", arrayOf(id))
    }

    /** Takes [hash] out of pack [id]; an emptied pack goes too. */
    fun removeFromPack(id: String, hash: String) {
        writableDatabase.delete("pack_stickers", "pack = ? AND hash = ?", arrayOf(id, hash))
        writableDatabase.execSQL("DELETE FROM packs WHERE id = ? AND NOT EXISTS (SELECT 1 FROM pack_stickers WHERE pack = ?)", arrayOf(id, id))
    }

    /** Forgets the stickers that are in no pack, not liked and not among the last [keep] used; those left are answered. */
    fun prune(keep: Int): Set<String> {
        writableDatabase.execSQL(
            """DELETE FROM stickers WHERE liked_at IS NULL
               AND hash NOT IN (SELECT hash FROM pack_stickers)
               AND hash NOT IN (SELECT hash FROM stickers WHERE used_at IS NOT NULL ORDER BY used_at DESC LIMIT $keep)""",
        )
        return readableDatabase.rawQuery("SELECT path FROM stickers", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
    }

    fun wipe() {
        for (table in listOf("pack_stickers", "packs", "stickers")) writableDatabase.delete(table, null, null)
    }

    private fun Cursor.toSticker(): Sticker {
        fun col(name: String) = getColumnIndexOrThrow(name)
        return Sticker(
            hash = getString(col("hash")),
            path = getString(col("path")),
            width = getInt(col("w")),
            height = getInt(col("h")),
            loopMs = getInt(col("loop_ms")),
            emoji = getString(col("emoji")),
            bytes = getLong(col("bytes")),
            own = getString(col("own")),
        )
    }
}
