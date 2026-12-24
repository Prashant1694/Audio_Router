package com.audiorouter.stickers

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.content.edit
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Your stickers: packs brought over from WhatsApp or from files, the ones friends sent that you
 * like, the ones used last, and the app's own pack. Everything stays on this phone. Each picture
 * is one file, named by its content; chats and packs share it.
 */
class Stickers(
    private val app: Application,
    internal val store: StickerStore = StickerStore(app),
    io: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
) {
    data class Book(
        /** The ones sent last, the latest first. */
        val recent: List<Sticker>,
        val liked: List<Sticker>,
        val packs: List<StickerPack>,
    ) {
        /** Packs you brought here yourself. */
        val added: List<StickerPack> get() = packs.filter { it.id != OwnStickers.PACK }
        val bytes: Long get() = (recent + liked + added.flatMap { it.stickers }).distinctBy { it.hash }.sumOf { it.bytes }
    }

    private val worker = io
    private val scope = CoroutineScope(SupervisorJob() + io)
    private val ownLock = Any()
    private var ownReady = false

    val folder: File get() = File(app.filesDir, "stickers").apply { mkdirs() }

    private val _book = MutableStateFlow<Book?>(null)
    /** Null until [load]ed. */
    val book: StateFlow<Book?> = _book.asStateFlow()

    /** Reads your stickers, for the panel. */
    fun load() {
        if (_book.value == null) scope.launch { reload() }
    }

    private fun reload() {
        setUpOwn()
        _book.value = Book(store.recent(RECENT), store.liked(), store.packs())
    }

    // ---------------------------------------------------------------- the app's own

    /** Puts the app's own pack among yours: at first, and when an update changed it. */
    private fun setUpOwn(): Unit = synchronized(ownLock) {
        if (ownReady) return
        val names = OwnStickers.all.map { it.name }
        val there = store.packs().firstOrNull { it.id == OwnStickers.PACK }?.stickers.orEmpty()
        val stamp = File(folder, "own-${OwnStickers.VERSION}")
        if (!stamp.exists() || there.map { it.own } != names) {
            val stickers = names.mapNotNull(::fromAssets)
            store.deletePack(OwnStickers.PACK)
            store.addToPack(OwnStickers.PACK, OwnStickers.TITLE, null, stickers.map { it.hash }, 0)
            folder.listFiles { f -> f.name.startsWith("own-") }?.forEach(File::delete)
            runCatching { stamp.createNewFile() }
        }
        ownReady = true
    }

    private fun fromAssets(name: String): Sticker? {
        val sticker = try {
            app.assets.open("stickers/$name.webp").use { keep(it.readBytes(), OwnStickers.emoji(name)) }
        } catch (e: IOException) {
            Log.w(TAG, "No sticker $name", e)
            null
        }
        return sticker?.copy(own = name)?.also(store::put)
    }

    /** The app's own sticker [name], as a friend's phone calls it. Null: this version doesn't have it. */
    internal fun own(name: String): Sticker? {
        if (OwnStickers.all.none { it.name == name }) return null
        setUpOwn()
        return store.packs().firstOrNull { it.id == OwnStickers.PACK }?.stickers?.firstOrNull { it.own == name && File(it.path).exists() }
            ?: fromAssets(name)
    }

    // ---------------------------------------------------------------- files

    /** Keeps the picture [bytes]. Null: it can't be a sticker (another kind of file, or too big). */
    internal fun keep(bytes: ByteArray, emoji: String? = null): Sticker? {
        if (bytes.size > MAX_BYTES) return null
        val about = StickerFile.read(bytes)?.takeIf { it.format != StickerFile.Format.JPEG } ?: return null
        val hash = StickerFile.hash(bytes)
        val file = File(folder, "$hash.${about.format.extension}")
        if (file.length() != bytes.size.toLong()) {
            val part = File(folder, "$hash.part")
            part.writeBytes(bytes)
            if (!part.renameTo(file)) throw IOException("Couldn't save a sticker")
        } else {
            file.setLastModified(System.currentTimeMillis()) // (so tidying up right now leaves it)
        }
        return Sticker(hash, file.path, about.width, about.height, about.loopMs, emoji ?: about.tag?.emojis?.firstOrNull(), bytes.size.toLong())
    }

    /** The sticker with this content, if its file is here already. */
    internal fun find(hash: String): File? {
        if (!hash.matches(HASH)) return null
        return StickerFile.Format.entries.map { File(folder, "$hash.${it.extension}") }.firstOrNull { it.exists() }
    }

    /** Deletes pictures no pack, list or chat needs any more. [inChats]: files the chats show. */
    internal suspend fun tidy(inChats: Set<String>, now: Long = System.currentTimeMillis()) = withContext(worker) {
        val needed = synchronized(ownLock) { store.prune(RECENT) } + inChats
        folder.listFiles()?.forEach { file ->
            if (file.path !in needed && !file.name.startsWith("own-") && file.lastModified() < now - 60 * 60_000L) file.delete()
        }
        // (Left behind when the app was closed in the middle of bringing some here.)
        File(app.cacheDir, StickerImport.ROOM).takeIf { it.lastModified() < now - 60 * 60_000L }?.deleteRecursively()
    }

    /** Forgets everything (signing out), also that a folder may be read. */
    suspend fun wipe() = withContext(worker) {
        synchronized(ownLock) { ownReady = false }
        store.wipe()
        folder.deleteRecursively()
        val resolver = app.contentResolver
        resolver.persistedUriPermissions.filter { DocumentsContract.isTreeUri(it.uri) }.forEach {
            runCatching { resolver.releasePersistableUriPermission(it.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        app.getSharedPreferences(StickerImport.PREFS, Context.MODE_PRIVATE).edit { clear() }
        _book.value = null
    }

    // ---------------------------------------------------------------- your lists

    /** [sticker] was sent: it's among the last used ones from now on. */
    fun used(sticker: Sticker) = change {
        store.put(sticker)
        store.used(sticker.hash, System.currentTimeMillis())
    }

    fun forgetUse(sticker: Sticker) = change { store.forgetUse(sticker.hash) }

    fun like(sticker: Sticker, on: Boolean) = change {
        store.put(sticker)
        store.like(sticker.hash, if (on) System.currentTimeMillis() else null)
    }

    /** What's known of the sticker in [file] (one from a chat). */
    suspend fun about(file: File, emoji: String?): Sticker? = withContext(worker) {
        store.sticker(file.nameWithoutExtension)
            ?: runCatching { file.readBytes() }.getOrNull()?.let { bytes ->
                StickerFile.read(bytes)?.let { Sticker(file.nameWithoutExtension, file.path, it.width, it.height, it.loopMs, emoji, bytes.size.toLong()) }
            }
    }

    suspend fun likes(hash: String): Boolean = withContext(worker) { store.liked().any { it.hash == hash } }

    fun renamePack(id: String, name: String) = change { store.renamePack(id, name.trim().take(60).ifEmpty { return@change }) }

    fun deletePack(id: String) = change { store.deletePack(id) }

    fun removeFromPack(pack: String, sticker: Sticker) = change { store.removeFromPack(pack, sticker.hash) }

    private fun change(block: () -> Unit) {
        scope.launch {
            block()
            reload()
        }
    }

    // ---------------------------------------------------------------- bringing some here

    internal suspend fun packed(): Set<String> = withContext(worker) { store.packed() }

    /** Adds the chosen stickers, each pack's to the pack of the same name. Answers how many are new here. */
    internal suspend fun add(packs: List<FoundPack>, onProgress: (Int) -> Unit = {}): Int {
        val kept = copy(packs.flatMap { it.stickers }.distinctBy { it.hash }, onProgress)
        return withContext(worker) {
            val before = store.packs().associate { p -> p.id to p.stickers.mapTo(HashSet()) { it.hash } }
            var new = 0
            val now = System.currentTimeMillis()
            store.together {
                // The first one ends up first: packs are shown the newest first.
                packs.forEachIndexed { i, pack ->
                    val stickers = pack.stickers.mapNotNull { kept[it.hash] }
                    stickers.forEach(store::put)
                    if (stickers.isNotEmpty()) store.addToPack(pack.id, pack.title, pack.by, stickers.map { it.hash }, now - i)
                    new += stickers.count { it.hash !in before[pack.id].orEmpty() }
                }
            }
            reload()
            new
        }
    }

    /** Copies the files here, a few at a time. Answers what they became, by what they were called when found. */
    private suspend fun copy(all: List<FoundSticker>, onProgress: (Int) -> Unit): Map<String, Sticker> = withContext(Dispatchers.IO) {
        val next = AtomicInteger()
        val done = AtomicInteger()
        val here = ConcurrentHashMap<String, Sticker>()
        List(StickerScan.READERS) {
            async {
                while (true) {
                    val found = all.getOrNull(next.getAndIncrement()) ?: break
                    ensureActive()
                    runCatching { read(found.uri)?.let { keep(it) } }.getOrNull()?.let { here[found.hash] = it }
                    onProgress(done.incrementAndGet())
                }
            }
        }.awaitAll()
        here
    }

    /** All of a file, unless it's too big for a sticker. */
    internal fun read(uri: Uri): ByteArray? = app.contentResolver.openInputStream(uri)?.use { it.readUpTo(MAX_BYTES) }

    /** True if some of the picture is see-through, like around a sticker. */
    internal fun cutOut(uri: Uri): Boolean {
        val picture = decode(uri)?.takeIf { it.hasAlpha() } ?: return false
        var clear = 0
        var all = 0
        for (y in 0 until picture.height step 5) for (x in 0 until picture.width step 5) {
            all++
            if (picture.getPixel(x, y) ushr 24 < 128) clear++
        }
        return clear > all / 20 // (More than the round corners of a screenshot.)
    }

    /** Makes a sticker of any picture (512 pixels, clear parts stay clear). Null: it can't be read. */
    internal fun fromPicture(uri: Uri): ByteArray? = shrink(decode(uri) ?: return null)

    private fun decode(uri: Uri): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // (Turns photos upright by itself.)
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(app.contentResolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val scale = SIDE.toFloat() / max(info.size.width, info.size.height)
                if (scale < 1f) {
                    decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1), (info.size.height * scale).roundToInt().coerceAtLeast(1))
                }
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= SIDE) sample *= 2
            app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        }
    } catch (e: Exception) {
        Log.w(TAG, "Couldn't read a picture", e)
        null
    }

    private fun shrink(picture: Bitmap): ByteArray {
        val scale = minOf(1f, SIDE.toFloat() / max(picture.width, picture.height))
        val small = if (scale < 1f) {
            Bitmap.createScaledBitmap(picture, (picture.width * scale).roundToInt().coerceAtLeast(1), (picture.height * scale).roundToInt().coerceAtLeast(1), true)
        } else {
            picture
        }
        @Suppress("DEPRECATION")
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        var quality = 86
        while (true) {
            val bytes = ByteArrayOutputStream().use { small.compress(format, quality, it); it.toByteArray() }
            if (bytes.size <= STILL_BYTES || quality <= 30) return bytes
            quality -= 14
        }
    }

    companion object {
        private const val TAG = "AudioRouter"
        /** The server takes files up to 1.5 MB, sealed. */
        const val MAX_BYTES = 1_400_000
        const val SIDE = 512
        /** What a still sticker made here may take. */
        private const val STILL_BYTES = 100_000
        /** How many of the last used ones are kept at hand. */
        const val RECENT = 24
        private val HASH = Regex("[0-9a-f]{32}")

        /** Null when there's more than [most]. */
        internal fun InputStream.readUpTo(most: Int): ByteArray? {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = read(buffer)
                if (n < 0) return out.toByteArray()
                if (out.size() + n > most) return null
                out.write(buffer, 0, n)
            }
        }
    }
}
