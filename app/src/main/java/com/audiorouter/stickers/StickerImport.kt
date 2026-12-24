package com.audiorouter.stickers

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.edit
import androidx.core.net.toUri
import java.io.File
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Bringing stickers here, step by step: look, choose, add. One for each visit to the screen. */
class StickerImport(private val context: Context, private val stickers: Stickers, private val scope: CoroutineScope) {
    sealed interface Step {
        data object Start : Step
        /** Reading; [total] 0: still listing the files. */
        data class Looking(val done: Int, val total: Int) : Step
        data class Choose(val found: Findings) : Step
        data class Adding(val done: Int, val total: Int) : Step
        data class Added(val count: Int) : Step
        /** [title] and what to do about it. */
        data class Problem(val title: String, val text: String) : Step
    }

    private val _step = MutableStateFlow<Step>(Step.Start)
    val step: StateFlow<Step> = _step.asStateFlow()
    private var job: Job? = null
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The WhatsApps on this phone. (If Android doesn't tell, the usual one.) */
    val apps: List<StickerScan.WhatsApp> = StickerScan.WhatsApp.entries
        .filter { runCatching { context.packageManager.getPackageInfo(it.packageName, 0) }.isSuccess }
        .ifEmpty { listOf(StickerScan.WhatsApp.NORMAL) }

    /** Where Android's folder picker should open for [app]. */
    fun startOf(app: StickerScan.WhatsApp): Uri = app.start(modern = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)

    /** The folder you opened for this app the last time, if it still may be read. */
    fun openedBefore(): Uri? {
        val saved = prefs.getString(KEY_FOLDER, null)?.toUri() ?: return null
        return saved.takeIf { uri -> context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission } }
    }

    /** [tree]: the folder chosen in Android's picker. */
    fun folder(tree: Uri) = run {
        val resolver = context.contentResolver
        // (Kept, so looking for new ones later takes one tap.)
        runCatching {
            resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            prefs.edit { putString(KEY_FOLDER, tree.toString()) }
        }
        _step.value = Step.Looking(0, 0)
        val entries = withContext(Dispatchers.IO) { StickerScan.list(resolver, tree) }
        if (entries.isEmpty()) {
            _step.value = Step.Problem("No stickers in that folder", WHERE)
            return@run
        }
        _step.value = Step.Looking(0, entries.size)
        val found = StickerScan.read(entries, stickers.packed(), room, resolver::openInputStream) { done ->
            if (done % 10 == 0) _step.value = Step.Looking(done, entries.size)
        }
        offer(found, "The stickers in that folder can't be used here.")
    }

    /** [files] picked one by one: packs (.wastickers, .zip), stickers or pictures. */
    fun files(files: List<Uri>) = run {
        if (files.isEmpty()) return@run
        _step.value = Step.Looking(0, 0)
        val found = StickerScan.open(files, room, stickers, context.contentResolver, stickers.packed())
        offer(found, "There are no stickers in what you chose. Sticker packs (.wastickers, .zip), WebP, PNG, GIF and photos work.")
    }

    private fun offer(found: Findings, nothing: String) {
        _step.value = if (found.count == 0) Step.Problem("Nothing to add", nothing) else Step.Choose(found)
    }

    /** Adds [chosen]. */
    fun add(chosen: List<FoundPack>) = run {
        val total = chosen.sumOf { it.stickers.size }
        _step.value = Step.Adding(0, total)
        val added = stickers.add(chosen) { done -> if (done % 5 == 0) _step.value = Step.Adding(done, total) }
        room.deleteRecursively()
        _step.value = Step.Added(added)
    }

    /** Back to the beginning; stops what's going on. */
    fun reset() {
        job?.cancel()
        _step.value = Step.Start
    }

    /** The screen is closed: nothing waits to be chosen any more. */
    fun close() {
        job?.cancel()
        thread { room.deleteRecursively() }
    }

    /** Where what was found waits to be chosen. */
    private val room = File(context.cacheDir, ROOM)

    private fun run(block: suspend () -> Unit) {
        job?.cancel()
        job = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("AudioRouter", "Couldn't bring stickers here", e)
                _step.value = Step.Problem("That didn't work", "Android didn't let the app read it. Try again, or choose another folder.")
            }
        }
    }

    companion object {
        internal const val PREFS = "stickers"
        internal const val ROOM = "stickers-in"
        private const val KEY_FOLDER = "folder"
        const val WHERE = "WhatsApp keeps them in Android › media › com.whatsapp › WhatsApp › Media › WhatsApp Stickers. " +
            "Open that folder and tap \"Use this folder\"."
    }
}
