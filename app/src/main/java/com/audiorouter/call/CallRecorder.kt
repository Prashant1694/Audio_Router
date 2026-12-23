package com.audiorouter.call

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.audiorouter.audio.fx.AudioBus
import com.audiorouter.media.AacWriter
import java.io.File
import java.util.concurrent.locks.LockSupport
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject

/**
 * Records a call, both voices mixed, into an AAC file: your voice as it was sent (silence while
 * muted) and theirs as it arrived. WebRTC's audio threads hand their blocks over through two
 * [AudioBus]es; a recording thread mixes them 20 ms at a time. Only used once both people agreed.
 */
class CallRecorder(private val log: (String) -> Unit) {
    /** One recording, with its own buffers and flag: a new one never shares with one still finishing. */
    private class Take(val writer: AacWriter) {
        val mine = AudioBus(capacityMs = 1_000, targetLatencyMs = 80)
        val theirs = AudioBus(capacityMs = 1_000, targetLatencyMs = 80)
        val done = CompletableDeferred<Long?>()
        @Volatile var running = true
    }

    private val silence = FloatArray(960)

    /** Read by WebRTC's audio threads; set on the main thread. */
    @Volatile private var take: Take? = null

    /** Your mic is muted: record silence for your side. */
    @Volatile var micMuted = false

    val recording: Boolean get() = take != null

    /** WebRTC's capture thread: your voice as it is sent. */
    fun onMine(block: FloatArray, count: Int, sampleRate: Int) {
        val t = take ?: return
        if (!micMuted) {
            t.mine.write(block, 0, count, sampleRate)
            return
        }
        var left = count
        while (left > 0) {
            val n = min(left, silence.size)
            t.mine.write(silence, 0, n, sampleRate)
            left -= n
        }
    }

    /** WebRTC's playback thread: their voice as it arrived. */
    fun onTheirs(block: FloatArray, count: Int, sampleRate: Int) {
        take?.theirs?.write(block, 0, count, sampleRate)
    }

    /** Starts recording into [file]. False if it couldn't. Main thread. */
    fun start(file: File): Boolean {
        if (take != null) return false
        val writer = try {
            AacWriter(file, RATE, BITRATE)
        } catch (e: Exception) {
            log("Couldn't start recording: ${e.message}")
            return false
        }
        val t = Take(writer)
        take = t
        Thread({ loop(t) }, "AudioRouter:record").start()
        return true
    }

    /** Stops and keeps the file. Its length in ms, or null if nothing was saved. Main thread. */
    suspend fun stop(): Long? {
        val t = take ?: return null
        take = null
        t.running = false
        return t.done.await()
    }

    private fun loop(t: Take) {
        val a = FloatArray(FRAME)
        val b = FloatArray(FRAME)
        val pcm = ShortArray(FRAME)
        var next = System.nanoTime()
        try {
            while (t.running) {
                t.mine.read(a, 0, FRAME, RATE)
                t.theirs.read(b, 0, FRAME, RATE)
                for (i in 0 until FRAME) pcm[i] = (a[i] + b[i]).roundToInt().coerceIn(-32768, 32767).toShort()
                t.writer.write(pcm, FRAME)
                next += FRAME_NS
                val wait = next - System.nanoTime()
                if (wait > 0) LockSupport.parkNanos(wait) else if (wait < -MAX_BEHIND_NS) next = System.nanoTime()
            }
            t.done.complete(if (t.writer.finish()) t.writer.durationMs else null)
        } catch (e: Exception) {
            log("Recording failed: ${e.message}")
            t.writer.abort()
            t.done.complete(null)
        }
    }

    private companion object {
        const val RATE = 24_000
        const val BITRATE = 32_000
        const val FRAME = RATE / 50 // 20 ms
        const val FRAME_NS = 20_000_000L
        const val MAX_BEHIND_NS = 500_000_000L
    }
}

/** A saved call recording, with who it was with. */
data class Recording(val file: File, val peer: String, val peerName: String, val startedAt: Long, val durationMs: Long)

/** Call recordings: files in the app's own storage, each with a small .json beside it. */
object Recordings {
    fun dir(context: Context): File = File(context.filesDir, "recordings").apply { mkdirs() }

    fun newFile(context: Context): File = File(dir(context), "call-${System.currentTimeMillis()}.m4a")

    fun save(rec: Recording) {
        runCatching {
            infoFile(rec.file).writeText(
                JSONObject()
                    .put("peer", rec.peer)
                    .put("name", rec.peerName)
                    .put("at", rec.startedAt)
                    .put("dur", rec.durationMs)
                    .toString(),
            )
        }
    }

    fun list(context: Context): List<Recording> =
        dir(context).listFiles { f -> f.name.endsWith(".m4a") }.orEmpty().mapNotNull { file ->
            val info = runCatching { JSONObject(infoFile(file).readText()) }.getOrNull()
            Recording(
                file = file,
                peer = info?.optString("peer").orEmpty(),
                peerName = info?.optString("name")?.ifEmpty { null } ?: "Call",
                startedAt = info?.optLong("at", file.lastModified()) ?: file.lastModified(),
                durationMs = info?.optLong("dur", 0L) ?: 0L,
            )
        }.sortedByDescending { it.startedAt }

    fun delete(rec: Recording) {
        rec.file.delete()
        infoFile(rec.file).delete()
    }

    /** Shares the file with another app (e.g. to keep it in Drive). */
    fun shareIntent(context: Context, rec: Recording): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", rec.file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("audio/mp4")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, "Share the recording")
    }

    private fun infoFile(file: File) = File(file.path + ".json")
}
