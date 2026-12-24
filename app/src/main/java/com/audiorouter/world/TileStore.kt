package com.audiorouter.world

import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import okhttp3.OkHttpClient
import okhttp3.Request

/** Where map tiles come from: the internet once, then the phone's own cache. */
internal interface TileBytes {
    /** The tile as it comes (packed or not), null if there's nothing there (the open sea). Throws [IOException] without internet. */
    fun get(id: TileId): ByteArray?
}

/**
 * Tiles of OpenFreeMap (free, no key, no limit), which are made from OpenStreetMap. Only what's
 * being looked at is asked for. [dir] keeps the last ones, so a road ridden often costs no data.
 */
internal class OpenFreeMap(private val dir: File, http: OkHttpClient) : TileBytes {
    private val http = http.newBuilder().connectTimeout(12, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).callTimeout(60, TimeUnit.SECONDS).build()
    private var template: String? = null
    private var stored = -1L

    override fun get(id: TileId): ByteArray? {
        val file = File(dir, "${id.z}_${id.x}_${id.y}")
        val now = System.currentTimeMillis()
        if (file.isFile && now - file.lastModified() < FRESH_MS) return file.readBytes().orNull()
        try {
            // Packed as it comes, and kept that way.
            val request = Request.Builder().url(address(id)).header("Accept-Encoding", "gzip").build()
            val bytes = http.newCall(request).execute().use { r ->
                when {
                    r.isSuccessful -> r.body.bytes()
                    r.code == 404 || r.code == 204 -> ByteArray(0)
                    else -> throw IOException("map server: ${r.code}")
                }
            }
            keep(file, bytes)
            return bytes.orNull()
        } catch (e: IOException) {
            // An old map is better than none.
            if (file.isFile) return file.readBytes().orNull()
            throw e
        }
    }

    /** Nothing in it: a tile of the open sea. */
    private fun ByteArray.orNull() = takeIf { it.isNotEmpty() }

    /** The address changes with every new edition of the map (weekly), so it's asked for once a day. */
    @Synchronized
    private fun address(id: TileId): String {
        val known = template ?: run {
            val file = File(dir, "address")
            val old = if (file.isFile) file.readText() else null
            val address = if (old != null && System.currentTimeMillis() - file.lastModified() < DAY_MS) {
                old
            } else {
                try {
                    val text = http.newCall(Request.Builder().url(INDEX).build()).execute().use { r ->
                        if (!r.isSuccessful) throw IOException("map server: ${r.code}")
                        r.body.string()
                    }
                    val found = TILES.find(text)?.groupValues?.get(1)?.replace("\\/", "/") ?: throw IOException("map server: no address")
                    if (!found.startsWith("https://tiles.openfreemap.org/")) throw IOException("map server: another address")
                    dir.mkdirs()
                    file.writeText(found)
                    found
                } catch (e: IOException) {
                    old ?: throw e
                }
            }
            template = address
            address
        }
        return known.replace("{z}", "${id.z}").replace("{x}", "${id.x}").replace("{y}", "${id.y}")
    }

    @Synchronized
    private fun keep(file: File, bytes: ByteArray) {
        try {
            dir.mkdirs()
            val part = File(dir, "${file.name}.part")
            part.writeBytes(bytes)
            if (!part.renameTo(file)) {
                file.delete()
                part.renameTo(file)
            }
            if (stored < 0) stored = dir.listFiles().orEmpty().sumOf { it.length() } else stored += bytes.size
            if (stored > MAX_BYTES) {
                // Makes room: the ones fetched longest ago go.
                for (f in dir.listFiles().orEmpty().filter { it.name != "address" }.sortedBy { it.lastModified() }) {
                    if (stored < MAX_BYTES * 3 / 4) break
                    stored -= f.length()
                    f.delete()
                }
            }
        } catch (_: IOException) {
            // No room on the phone: it works without keeping them.
        }
    }

    companion object {
        private const val INDEX = "https://tiles.openfreemap.org/planet"
        private val TILES = Regex("\"tiles\"\\s*:\\s*\\[\\s*\"([^\"]+)\"")
        private const val DAY_MS = 24 * 3600_000L
        private const val FRESH_MS = 45 * DAY_MS
        private const val MAX_BYTES = 60L * 1024 * 1024
    }
}

/** A tile that's ready to be drawn. */
internal class ReadyTile(val mesh: TileMesh, val roads: RoadGrid?)

/**
 * Fetches the tiles that are wanted and turns them into landscape, the most important first, on
 * a few threads of its own.
 */
internal class TileStore(private val source: TileBytes) {
    private val lock = Object()
    private var wanted: List<TileId> = emptyList()
    private val busy = HashSet<TileId>()
    /** Made and handed over (or empty): not needed again until [forget]. */
    private val done = HashSet<TileId>()
    private val retryAt = HashMap<TileId, Long>()
    private val ready = ArrayDeque<ReadyTile>()
    private var closed = false
    private var failures = 0

    /** No tile could be fetched lately: no internet. */
    @Volatile
    var offline = false
        private set

    private val workers = List(WORKERS) { k ->
        Thread({ work() }, "map-$k").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY + 1
            start()
        }
    }

    /** What should be there, the most important first. */
    fun want(ids: List<TileId>) = synchronized(lock) {
        if (ids == wanted) return@synchronized
        wanted = ids
        lock.notifyAll()
    }

    /** The next tile that's ready, if any. */
    fun take(): ReadyTile? = synchronized(lock) { ready.removeFirstOrNull() }

    /** [id] was thrown away; it will be made again when it's wanted. */
    fun forget(id: TileId) = synchronized(lock) {
        done -= id
        // It may be wanted still: when the graphics chip has lost everything.
        lock.notifyAll()
    }

    /** Whether everything wanted has arrived. */
    val settled: Boolean get() = synchronized(lock) { ready.isEmpty() && busy.isEmpty() && wanted.all { it in done } }

    fun close() = synchronized(lock) {
        closed = true
        wanted = emptyList()
        ready.clear()
        lock.notifyAll()
        workers.forEach { it.interrupt() }
    }

    private fun work() {
        while (true) {
            val id = synchronized(lock) {
                var next: TileId? = null
                while (!closed) {
                    val now = System.currentTimeMillis()
                    next = if (ready.size > MAX_READY) null else wanted.firstOrNull { it !in busy && it !in done && (retryAt[it] ?: 0) <= now }
                    if (next != null) break
                    try {
                        lock.wait(if (retryAt.isEmpty()) 0L else 1000L)
                    } catch (_: InterruptedException) {
                        // Closed, most likely.
                    }
                }
                if (closed) return
                next!!.also { busy += it }
            }
            var tile: ReadyTile? = null
            var failed = false
            try {
                tile = source.get(id)?.let { make(id, unpacked(it)) }
            } catch (_: IOException) {
                failed = true
            } catch (_: OutOfMemoryError) {
                failed = true
            } catch (_: RuntimeException) {
                // A damaged tile stays away.
            }
            synchronized(lock) {
                busy -= id
                if (failed) {
                    failures++
                    retryAt[id] = System.currentTimeMillis() + if (failures < 4) 3_000 else 12_000
                    if (failures >= 2) offline = true
                } else {
                    failures = 0
                    offline = false
                    retryAt -= id
                    done += id
                    if (tile != null && !closed) ready += tile
                }
                lock.notifyAll()
            }
        }
    }

    companion object {
        private const val WORKERS = 3
        /** The graphics chip takes one a frame; more needn't wait in memory. */
        private const val MAX_READY = 3

        fun unpacked(bytes: ByteArray): ByteArray =
            if (bytes.size > 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()) GZIPInputStream(bytes.inputStream()).use { it.readBytes() } else bytes

        fun make(id: TileId, bytes: ByteArray): ReadyTile {
            val mesh = TileMesher(id, MvtTile.read(bytes)).build()
            return ReadyTile(mesh, if (id.z == TileId.MAX_Z) RoadGrid(id, mesh.lines) else null)
        }
    }
}
