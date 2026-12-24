package com.audiorouter.ride.track

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

/** Something that happened on a ride, for its report. */
data class RideEvent(val at: Long, val kind: Kind, val detail: String?) {
    enum class Kind(val code: String) {
        /** A call taken on the way ([detail]: who). */
        CALL("call"),
        /** A message read aloud ([detail]: from whom). */
        MESSAGE("message"),
        REPLY("reply"),
        /** A help alert that went out. */
        HELP("help"),
        /** A saved place reached ([detail]: its name). */
        ARRIVED("arrived"),
        /** Someone followed the ride live ([detail]: who). */
        WATCHED("watched"),
    }
}

/** A ride in the history. */
data class RideRecord(
    val id: String,
    val startedAt: Long,
    /** Null while it's being recorded. */
    val endedAt: Long?,
    /** The name you gave it, if any. */
    val name: String?,
    val summary: RideSummary?,
    /** Heights come from the air pressure sensor (small hills count too). */
    val barometer: Boolean,
    /** Heights are above sea level (else only their differences mean something). */
    val seaLevel: Boolean,
) {
    val title: String
        get() = name ?: summary?.let { s ->
            when {
                s.from == null -> null
                s.to == null -> "Ride around ${s.from}"
                s.from == s.to -> "Round trip from ${s.from}"
                else -> "${s.from} to ${s.to}"
            }
        } ?: RideSummary.nameFor(startedAt)
}

/**
 * Your recorded rides, in the app's own storage. They never leave the phone unless you share
 * one. A ride is kept in pieces of about half a minute, written as you go, so a phone that
 * switches off on the way loses next to nothing. Call off the main thread.
 */
class RideStore(context: Context, file: String? = "rides.db") : SQLiteOpenHelper(context, file, null, 1) {
    data class Piece(val n: Int, val points: List<TrackPoint>, val done: Boolean)

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE rides (
                id TEXT PRIMARY KEY,
                started_at INTEGER NOT NULL,
                ended_at INTEGER,
                name TEXT,
                summary TEXT,
                barometer INTEGER NOT NULL DEFAULT 0,
                sea_level INTEGER NOT NULL DEFAULT 0
            )""",
        )
        db.execSQL(
            """CREATE TABLE pieces (
                ride TEXT NOT NULL,
                n INTEGER NOT NULL,
                points BLOB NOT NULL,
                done INTEGER NOT NULL,
                PRIMARY KEY (ride, n)
            )""",
        )
        db.execSQL("CREATE TABLE events (ride TEXT NOT NULL, at INTEGER NOT NULL, kind TEXT NOT NULL, detail TEXT)")
        db.execSQL("CREATE INDEX events_ride ON events(ride, at)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun begin(id: String, startedAt: Long) {
        val values = ContentValues().apply {
            put("id", id)
            put("started_at", startedAt)
        }
        writableDatabase.insertWithOnConflict("rides", null, values, SQLiteDatabase.CONFLICT_IGNORE)
    }

    /** Piece number [n]. Once [done] it never changes again; before that it's saved now and then. */
    fun savePiece(ride: String, n: Int, points: List<TrackPoint>, done: Boolean) {
        val values = ContentValues().apply {
            put("ride", ride)
            put("n", n)
            put("points", TrackCodec.encode(points))
            put("done", if (done) 1 else 0)
        }
        writableDatabase.insertWithOnConflict("pieces", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** The ride's pieces in order. One that can't be read is left out. */
    fun pieces(ride: String): List<Piece> =
        readableDatabase.rawQuery("SELECT n, points, done FROM pieces WHERE ride = ? ORDER BY n", arrayOf(ride)).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val points = runCatching { TrackCodec.decode(c.getBlob(1)) }.getOrNull() ?: continue
                    add(Piece(c.getInt(0), points, c.getInt(2) != 0))
                }
            }
        }

    fun points(ride: String): List<TrackPoint> = pieces(ride).flatMap { it.points }

    fun setHeights(ride: String, barometer: Boolean, seaLevel: Boolean) {
        val values = ContentValues().apply {
            put("barometer", if (barometer) 1 else 0)
            put("sea_level", if (seaLevel) 1 else 0)
        }
        writableDatabase.update("rides", values, "id = ?", arrayOf(ride))
    }

    fun finish(ride: String, endedAt: Long, summary: RideSummary) {
        val values = ContentValues().apply {
            put("ended_at", endedAt)
            put("summary", summary.toJson().toString())
        }
        writableDatabase.update("rides", values, "id = ?", arrayOf(ride))
    }

    fun setSummary(ride: String, summary: RideSummary) {
        writableDatabase.update("rides", ContentValues().apply { put("summary", summary.toJson().toString()) }, "id = ?", arrayOf(ride))
    }

    fun rename(ride: String, name: String?) {
        val values = ContentValues().apply { put("name", name?.trim()?.take(80)?.ifEmpty { null }) }
        writableDatabase.update("rides", values, "id = ?", arrayOf(ride))
    }

    fun ride(id: String): RideRecord? =
        readableDatabase.rawQuery("SELECT * FROM rides WHERE id = ?", arrayOf(id)).use { c -> if (c.moveToFirst()) c.toRide() else null }

    /** Finished rides, the newest first. */
    fun rides(): List<RideRecord> =
        readableDatabase.rawQuery("SELECT * FROM rides WHERE ended_at IS NOT NULL ORDER BY started_at DESC", null)
            .use { c -> buildList { while (c.moveToNext()) add(c.toRide()) } }

    /** Rides that never got their end (the phone switched off, or the app was updated on the way). */
    fun unfinished(): List<RideRecord> =
        readableDatabase.rawQuery("SELECT * FROM rides WHERE ended_at IS NULL ORDER BY started_at DESC", null)
            .use { c -> buildList { while (c.moveToNext()) add(c.toRide()) } }

    fun addEvent(ride: String, event: RideEvent) {
        val values = ContentValues().apply {
            put("ride", ride)
            put("at", event.at)
            put("kind", event.kind.code)
            put("detail", event.detail)
        }
        writableDatabase.insert("events", null, values)
    }

    fun events(ride: String): List<RideEvent> =
        readableDatabase.rawQuery("SELECT at, kind, detail FROM events WHERE ride = ? ORDER BY at", arrayOf(ride)).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val kind = RideEvent.Kind.entries.firstOrNull { it.code == c.getString(1) } ?: continue
                    add(RideEvent(c.getLong(0), kind, c.getString(2)))
                }
            }
        }

    fun delete(ride: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("pieces", "ride = ?", arrayOf(ride))
            db.delete("events", "ride = ?", arrayOf(ride))
            db.delete("rides", "id = ?", arrayOf(ride))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Forgets every ride (signing out). */
    fun wipe() {
        val db = writableDatabase
        for (table in listOf("pieces", "events", "rides")) db.delete(table, null, null)
        runCatching { db.execSQL("VACUUM") }
    }

    private fun Cursor.toRide(): RideRecord {
        fun col(name: String) = getColumnIndexOrThrow(name)
        return RideRecord(
            id = getString(col("id")),
            startedAt = getLong(col("started_at")),
            endedAt = col("ended_at").let { if (isNull(it)) null else getLong(it) },
            name = getString(col("name")),
            summary = getString(col("summary"))?.let { text -> runCatching { RideSummary.fromJson(JSONObject(text)) }.getOrNull() },
            barometer = getInt(col("barometer")) != 0,
            seaLevel = getInt(col("sea_level")) != 0,
        )
    }
}
