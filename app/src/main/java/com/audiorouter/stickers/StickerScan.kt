package com.audiorouter.stickers

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import com.audiorouter.stickers.Stickers.Companion.readUpTo
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipInputStream
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** A sticker found in a folder or a file, not brought here yet. */
data class FoundSticker(
    val hash: String,
    val uri: Uri,
    val about: StickerFile,
    val bytes: Int,
    val at: Long,
    /** Already in one of your packs. */
    val here: Boolean,
)

/** Stickers that belong together, as their files say. */
data class FoundPack(val id: String, val title: String, val by: String?, val stickers: List<FoundSticker>, val loose: Boolean = false) {
    val bytes: Long get() = stickers.sumOf { it.bytes.toLong() }
}

/** What a look through a folder or some files found. */
data class Findings(
    val packs: List<FoundPack>,
    /** Files that were meant to be stickers but can't be used here (a newer kind, or damaged). */
    val unusable: Int = 0,
) {
    val count: Int get() = packs.sumOf { it.stickers.size }
}

/**
 * Looks for stickers in WhatsApp's folder (which you open for the app in Android's own folder
 * picker) and in sticker files. It only reads, and only what you chose.
 */
object StickerScan {
    /** Where WhatsApp keeps the stickers you sent and got: the folder to open in the picker. */
    enum class WhatsApp(val packageName: String, val title: String, private val folder: String) {
        NORMAL("com.whatsapp", "WhatsApp", "WhatsApp/Media/WhatsApp Stickers"),
        BUSINESS("com.whatsapp.w4b", "WhatsApp Business", "WhatsApp Business/Media/WhatsApp Business Stickers"),
        ;

        /** [modern]: since Android 11 its files are in a folder of its own. */
        fun start(modern: Boolean): Uri = DocumentsContract.buildDocumentUri(
            "com.android.externalstorage.documents",
            "primary:" + (if (modern) "Android/media/$packageName/" else "") + folder,
        )
    }

    /** A file in the opened folder. */
    class Entry(val uri: Uri, val name: String, val bytes: Long, val at: Long)

    // ---------------------------------------------------------------- a folder

    /** Everything in the opened folder [tree] that looks like a sticker, the newest first. */
    fun list(resolver: ContentResolver, tree: Uri): List<Entry> {
        val found = mutableListOf<Entry>()
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        fun look(folder: String, depth: Int) {
            val inside = mutableListOf<Pair<String, String>>()
            resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder), columns, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1).orEmpty()
                    if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                        inside += id to name
                    } else if (isSticker(name)) {
                        found += Entry(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, c.getLong(3), c.getLong(4))
                    }
                }
            }
            for ((id, name) in inside) if (depth < MAX_DEPTH && worthOpening(name, depth)) look(id, depth + 1)
        }
        look(DocumentsContract.getTreeDocumentId(tree), 0)
        return found.sortedByDescending { it.at }.take(MAX_FILES)
    }

    private fun isSticker(name: String) = name.endsWith(".webp", ignoreCase = true) || name.endsWith(".was", ignoreCase = true)

    /** Straight to the stickers: folders with thousands of photos are left alone. */
    internal fun worthOpening(name: String, depth: Int): Boolean {
        val n = name.lowercase()
        return "sticker" in n || n in ON_THE_WAY || (depth == 0 && "whatsapp" !in n && !n.startsWith("."))
    }

    /**
     * Reads the stickers in [entries] (a few at a time) and sorts them into packs. A copy of each
     * waits in [room]: opening a file in someone else's folder takes Android long, and once is enough.
     */
    suspend fun read(
        entries: List<Entry>,
        known: Set<String>,
        room: File,
        open: (Uri) -> InputStream?,
        onProgress: (Int) -> Unit = {},
    ): Findings = withContext(Dispatchers.IO) {
        room.deleteRecursively()
        room.mkdirs()
        val copied = AtomicLong()
        val done = AtomicInteger()
        val unusable = AtomicInteger()
        val next = AtomicInteger()
        val slots = arrayOfNulls<FoundSticker>(entries.size)
        coroutineScope {
            List(READERS) {
                async {
                    while (true) {
                        val i = next.getAndIncrement()
                        val entry = entries.getOrNull(i) ?: break
                        ensureActive()
                        val bytes = runCatching { open(entry.uri)?.use { it.readUpTo(Stickers.MAX_BYTES) } }.getOrNull()
                        slots[i] = bytes?.let {
                            val copy = if (copied.addAndGet(it.size.toLong()) < MAX_COPIED) runCatching { save(it, room, known, entry.at) }.getOrNull() else null
                            copy ?: found(it, entry.uri, entry.at, known)
                        }
                        if (slots[i] == null) unusable.incrementAndGet()
                        onProgress(done.incrementAndGet())
                    }
                }
            }.awaitAll()
        }
        Findings(sorted(slots.filterNotNull()), unusable.get())
    }

    private fun found(bytes: ByteArray, uri: Uri, at: Long, known: Set<String>): FoundSticker? {
        val about = StickerFile.read(bytes)?.takeIf { it.format != StickerFile.Format.JPEG } ?: return null
        val hash = StickerFile.hash(bytes)
        return FoundSticker(hash, uri, about, bytes.size, at, hash in known)
    }

    /**
     * Into packs by the name in their files, the biggest first. A name with only one or two
     * stickers (friends send all sorts) isn't a pack here: those come last, together.
     */
    fun sorted(found: List<FoundSticker>, looseTitle: String = "From WhatsApp", looseId: String = "wa:loose"): List<FoundPack> {
        val all = found.distinctBy { it.hash }
        val groups = all.groupBy { s -> s.about.tag?.name?.let { it.lowercase() to s.about.tag.by.orEmpty().lowercase() } }
        val packs = groups.filter { (key, of) -> key != null && of.size >= PACK_SIZE }.map { (_, of) ->
            val tag = of.first().about.tag!!
            FoundPack(packId(tag.name!!, tag.by), tag.name, tag.by, of)
        }.sortedWith(compareByDescending<FoundPack> { it.stickers.size }.thenByDescending { p -> p.stickers.maxOf { it.at } })
        val inPacks = packs.flatMapTo(HashSet()) { p -> p.stickers.map { it.hash } }
        val loose = all.filter { it.hash !in inPacks }
        return if (loose.isEmpty()) packs else packs + FoundPack(looseId, looseTitle, null, loose, loose = true)
    }

    fun packId(name: String, by: String?): String = "p:" + StickerFile.hash("${name.lowercase()}\n${by.orEmpty().lowercase()}".toByteArray())

    // ---------------------------------------------------------------- files

    /**
     * What's in the [files] you picked: sticker packs (.wastickers and other zip files), single
     * stickers, and other pictures, which are made into stickers. Unpacked into [room] meanwhile.
     */
    suspend fun open(files: List<Uri>, room: File, stickers: Stickers, resolver: ContentResolver, known: Set<String>): Findings = withContext(Dispatchers.IO) {
        room.deleteRecursively()
        room.mkdirs()
        val packs = mutableListOf<FoundPack>()
        val single = mutableListOf<FoundSticker>()
        var unusable = 0
        for (uri in files.take(MAX_PICKED)) {
            ensureActive()
            try {
                val start = resolver.openInputStream(uri)?.use { s -> ByteArray(4).also { b -> var n = 0; while (n < 4) { val r = s.read(b, n, 4 - n); if (r < 0) break; n += r } } }
                if (start != null && start[0] == 'P'.code.toByte() && start[1] == 'K'.code.toByte()) {
                    val pack = resolver.openInputStream(uri)?.use { unzip(it, room, known) }
                    if (pack == null) unusable++ else packs += pack
                } else {
                    val bytes = stickers.read(uri)
                    val about = bytes?.let(StickerFile::read)
                    val ready = if (about != null && (about.moving || about.format == StickerFile.Format.WEBP)) bytes else stickers.fromPicture(uri)
                    val found = ready?.let { save(it, room, known) }
                    if (found == null) unusable++ else single += found
                }
            } catch (e: Exception) {
                Log.w("AudioRouter", "Couldn't read a sticker file", e)
                unusable++
            }
        }
        Findings(packs + sorted(single, "My stickers", "mine"), unusable)
    }

    private fun save(bytes: ByteArray, room: File, known: Set<String>, at: Long = System.currentTimeMillis()): FoundSticker? {
        val file = File(room, StickerFile.hash(bytes))
        val found = found(bytes, Uri.fromFile(file), at, known) ?: return null
        file.writeBytes(bytes)
        return found
    }

    /** A pack in a zip: its pictures, and its title and maker in text files. */
    internal fun unzip(input: InputStream, room: File, known: Set<String>): FoundPack? {
        var title: String? = null
        var by: String? = null
        val found = mutableListOf<Pair<String, FoundSticker>>()
        var total = 0L
        ZipInputStream(input.buffered()).use { zip ->
            var entries = 0
            while (entries++ < MAX_ENTRIES && total < MAX_UNZIPPED) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val name = entry.name.substringAfterLast('/').lowercase()
                val text = name.endsWith(".txt")
                if (!text && listOf(".webp", ".png", ".gif").none(name::endsWith)) continue
                val bytes = zip.readUpTo(if (text) 4096 else Stickers.MAX_BYTES) ?: continue
                total += bytes.size
                when {
                    text -> {
                        val line = String(bytes, Charsets.UTF_8).trim().lineSequence().firstOrNull()?.take(80)?.ifBlank { null }
                        if (name.startsWith("title")) title = line else if (name.startsWith("author")) by = line
                    }
                    else -> save(bytes, room, known)?.let { found += name to it }
                }
            }
        }
        val stickers = withoutCover(found).map { it.second }.distinctBy { it.hash }
        if (stickers.isEmpty()) return null
        val tag = stickers.firstNotNullOfOrNull { it.about.tag?.takeIf { t -> t.name != null } }
        val name = title ?: tag?.name ?: "Sticker pack"
        val maker = if (title != null) by else by ?: tag?.by
        return FoundPack(packId(name, maker), name, maker, stickers)
    }

    /** The picture of the pack itself isn't a sticker: it's small, called "tray", or the one PNG among WebPs. */
    private fun withoutCover(found: List<Pair<String, FoundSticker>>): List<Pair<String, FoundSticker>> {
        val pngs = found.count { it.second.about.format == StickerFile.Format.PNG }
        val webps = found.count { it.second.about.format == StickerFile.Format.WEBP }
        return found.filterNot { (name, s) ->
            maxOf(s.about.width, s.about.height) <= TRAY || name.startsWith("tray") ||
                (s.about.format == StickerFile.Format.PNG && pngs == 1 && webps >= PACK_SIZE)
        }.ifEmpty { found }
    }

    private val ON_THE_WAY = setOf(
        "android", "media", "backups", "com.whatsapp", "com.whatsapp.w4b", "whatsapp", "whatsapp business",
    )
    private const val MAX_DEPTH = 6
    private const val MAX_FILES = 5000
    private const val MAX_COPIED = 100_000_000L
    /** So many files are read at the same time. */
    internal const val READERS = 6
    /** Fewer of a name than this aren't shown as a pack. */
    private const val PACK_SIZE = 3
    private const val MAX_PICKED = 100
    private const val MAX_ENTRIES = 600
    private const val MAX_UNZIPPED = 80_000_000L
    private const val TRAY = 96
}
