package com.audiorouter.media

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.media.MediaCodecInfo.EncoderCapabilities
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.Mp4OrientationData
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.EncoderUtil
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * Gets videos ready to send: H.264 with AAC sound, which every phone plays, small enough for a
 * mobile connection, and without the place where they were filmed. The phone's own video encoder
 * does the work, so a minute of video takes a few seconds on most phones.
 */
@OptIn(UnstableApi::class, ExperimentalApi::class)
object Videos {
    /** The longest video that can be sent. */
    const val MAX_MS = 3 * 60_000L

    /** What a converted video aims for, and the most one may have. */
    private const val TARGET_BYTES = 20_000_000L
    const val MAX_BYTES = 25_000_000L

    private const val BITRATE = 2_000_000
    private const val LOW_BITRATE = 900_000
    private const val MIN_BITRATE = 250_000
    private const val AUDIO_BITRATE = 96_000
    private const val MAX_FPS = 30f
    private const val MAX_SIDE = 1280
    private const val POSTER_SIDE = 720
    private const val TINY_SIDE = 40
    private const val TINY_CHARS = 2_000
    private const val TAG = "AudioRouter"

    /** Why a video can't be sent; [reason] as in ChatText.failure. */
    class Failed(val reason: String, cause: Throwable? = null) : Exception(reason, cause)

    /** A video as it is on the phone. [width] and [height] as you see it, turned the right way up. */
    data class Info(
        val width: Int,
        val height: Int,
        val durationMs: Long,
        /** Size of the file, or 0 if unknown. */
        val bytes: Long,
        val fps: Float,
        val h264: Boolean,
        /** Brighter-than-normal colours (HLG, HDR10, Dolby Vision): they need converting to normal ones. */
        val hdr: Boolean,
        val sound: Boolean,
    )

    /** How to convert a video. */
    data class Plan(
        /** Already small enough and in the right format: copied as it is, only without the extras. */
        val asIs: Boolean,
        val width: Int,
        val height: Int,
        val videoBitrate: Int,
        /**
         * Keep to [videoBitrate] even where the picture gets less sharp. Otherwise phones since
         * Android 12 raise a low bitrate by themselves: three minutes would come out far too big.
         */
        val steady: Boolean,
        val dropFrames: Boolean,
    )

    /** What converting [info] should aim for. [squeeze] below 1: smaller than usual (a first try came out too big). */
    fun plan(info: Info, lowData: Boolean, squeeze: Float = 1f): Plan {
        val seconds = max(info.durationMs / 1000f, 1f)
        val sound = if (info.sound) AUDIO_BITRATE else 0
        val fits = (TARGET_BYTES * 8 / seconds).toLong() - sound
        val most = min((if (lowData) LOW_BITRATE else BITRATE).toLong(), fits).toInt()
        val side = when {
            most * squeeze >= 1_500_000 -> MAX_SIDE
            most * squeeze >= 850_000 -> 960
            else -> 854
        }
        val longest = max(info.width, info.height)
        val scale = min(1f, side.toFloat() / longest)
        val width = even(info.width * scale)
        val height = even(info.height * scale)
        val now = info.bytes * 8 / seconds
        // Small pictures need fewer bits, and more than the original has is only waste.
        val sharp = min(BITRATE, width * height * 3)
        var bitrate = min(most, sharp)
        if (now > 0) bitrate = min(bitrate.toFloat(), now).toInt()
        bitrate = (bitrate * squeeze).toInt()
        val asIs = squeeze == 1f && info.h264 && !info.hdr && info.bytes in 1..TARGET_BYTES &&
            longest <= MAX_SIDE && now <= (bitrate + sound) * 1.3f
        return Plan(asIs, width, height, max(bitrate, MIN_BITRATE), steady = bitrate < sharp, dropFrames = info.fps > MAX_FPS * 1.1f)
    }

    /** Encoders want even sizes. */
    private fun even(v: Float): Int = max(2, (v / 2f).roundToInt() * 2)

    /** Reads what kind of video [uri] is. Null if this phone can't read it. Slow: not on the main thread. */
    fun info(context: Context, uri: Uri): Info? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            val formats = (0 until extractor.trackCount).map(extractor::getTrackFormat)
            val track = formats.indexOfFirst { it.mime.startsWith("video/") }
            if (track < 0) return null
            val f = formats[track]
            val width = f.int(MediaFormat.KEY_WIDTH)
            val height = f.int(MediaFormat.KEY_HEIGHT)
            val length = duration(context, uri).takeIf { it > 0 }
                ?: formats.maxOf { if (it.containsKey(MediaFormat.KEY_DURATION)) it.getLong(MediaFormat.KEY_DURATION) / 1000 else 0L }
            if (width <= 0 || height <= 0 || length <= 0) return null
            val sideways = f.int(MediaFormat.KEY_ROTATION) % 180 != 0
            val transfer = f.int(MediaFormat.KEY_COLOR_TRANSFER)
            Info(
                width = if (sideways) height else width,
                height = if (sideways) width else height,
                durationMs = length,
                bytes = size(context, uri),
                fps = framesPerSecond(extractor, track),
                h264 = f.mime == MediaFormat.MIMETYPE_VIDEO_AVC,
                hdr = transfer == MediaFormat.COLOR_TRANSFER_HLG || transfer == MediaFormat.COLOR_TRANSFER_ST2084 ||
                    f.mime == MediaFormat.MIMETYPE_VIDEO_DOLBY_VISION,
                sound = formats.any { it.mime.startsWith("audio/") },
            )
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't read a video: ${e.message}")
            null
        } finally {
            extractor.release()
        }
    }

    private val MediaFormat.mime: String get() = getString(MediaFormat.KEY_MIME).orEmpty()

    private fun MediaFormat.int(key: String): Int = if (containsKey(key)) runCatching { getInteger(key) }.getOrDefault(0) else 0

    private fun duration(context: Context, uri: Uri): Long = withRetriever({ setDataSource(context, uri) }) {
        extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
    } ?: 0L

    private fun size(context: Context, uri: Uri): Long {
        if (uri.scheme == ContentResolver.SCHEME_FILE) return File(uri.path.orEmpty()).length()
        return runCatching { context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull()?.coerceAtLeast(0) ?: 0
    }

    /** Counted from the first two seconds: what files say about it is often missing or wrong. */
    private fun framesPerSecond(extractor: MediaExtractor, track: Int): Float {
        extractor.selectTrack(track)
        var frames = 0
        var last = 0L
        while (extractor.sampleTime in 0..2_000_000 && frames < 600) {
            last = max(last, extractor.sampleTime)
            frames++
            if (!extractor.advance()) break
        }
        return if (frames < 2 || last <= 0) 0f else (frames - 1) * 1_000_000f / last
    }

    /**
     * Makes [out] from the video at [uri]. [onProgress] gets 0 to 1. Throws [Failed] if it can't be
     * done. Cancelling stops the work.
     */
    suspend fun make(context: Context, uri: Uri, info: Info, lowData: Boolean, out: File, onProgress: (Float) -> Unit) {
        val plan = plan(info, lowData)
        if (plan.asIs && copied(context, uri, info, out, onProgress)) return
        // Bright HDR colours look washed out on ordinary screens unless they're toned down, which
        // not every phone can do in the same way.
        val colours = when {
            !info.hdr -> listOf(Composition.HDR_MODE_KEEP_HDR)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> listOf(
                Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL,
                Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_MEDIACODEC,
                Composition.HDR_MODE_EXPERIMENTAL_FORCE_INTERPRET_HDR_AS_SDR,
            )
            else -> listOf(
                Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL,
                Composition.HDR_MODE_EXPERIMENTAL_FORCE_INTERPRET_HDR_AS_SDR,
            )
        }
        var problem: Exception? = null
        for (colour in colours) {
            try {
                export(context, uri, info, plan, colour, out, onProgress)
                if (out.length() > TARGET_BYTES * 1.2) {
                    // The encoder made more of it than asked: once more, with less.
                    export(context, uri, info, plan(info, lowData, squeeze = TARGET_BYTES * 0.85f / out.length()), colour, out, onProgress)
                }
                if (out.length() > MAX_BYTES) throw Failed("too_large")
                return
            } catch (e: ExportException) {
                Log.w(TAG, "Converting a video failed (${e.errorCodeName}, colours $colour)", e)
                problem = e
            }
        }
        // This phone can't convert it. A small one can still go the way it is: most phones play it.
        if (info.bytes in 1..MAX_BYTES && copied(context, uri, info, out, onProgress)) return
        throw Failed("video_failed", problem)
    }

    /** Copies the video as it is into a new file, which leaves out the filming place. False if that didn't work. */
    private suspend fun copied(context: Context, uri: Uri, info: Info, out: File, onProgress: (Float) -> Unit): Boolean = try {
        export(context, uri, info, null, Composition.HDR_MODE_KEEP_HDR, out, onProgress)
        out.length() in 1..MAX_BYTES
    } catch (e: ExportException) {
        Log.w(TAG, "Copying a video failed (${e.errorCodeName})", e)
        false
    }

    /** One conversion. Without a [plan] the picture is copied, not encoded again. */
    private suspend fun export(
        context: Context,
        uri: Uri,
        info: Info,
        plan: Plan?,
        colours: Int,
        out: File,
        onProgress: (Float) -> Unit,
    ) = withContext(Dispatchers.Main) {
        out.delete()
        val item = EditedMediaItem.Builder(MediaItem.fromUri(uri)).apply {
            if (plan != null) {
                val effects = buildList {
                    if (plan.dropFrames) add(FrameDropEffect.createDefaultFrameDropEffect(MAX_FPS))
                    add(Presentation.createForWidthAndHeight(plan.width, plan.height, Presentation.LAYOUT_SCALE_TO_FIT))
                }
                setEffects(Effects(emptyList(), effects))
            }
        }.build()
        val items = listOf(item)
        val composition = Composition.Builder(
            if (info.sound) EditedMediaItemSequence.withAudioAndVideoFrom(items) else EditedMediaItemSequence.withVideoFrom(items),
        ).setHdrMode(colours).build()
        val builder = Transformer.Builder(context)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setMuxerFactory(
                // The place and time of filming, the title and so on stay out of it. Which way is up stays in.
                InAppMp4Muxer.Factory { entries -> entries.removeAll { it !is Mp4OrientationData } }
                    // Room for playing it while it downloads: 400 KB more per video, for something the app doesn't do.
                    .setAttemptStreamableOutputEnabled(false),
            )
        if (plan != null) {
            val picture = VideoEncoderSettings.Builder().setBitrate(plan.videoBitrate)
            if (plan.steady && canBeSteady()) picture.setBitrateMode(EncoderCapabilities.BITRATE_MODE_CBR)
            builder
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setEncoderFactory(
                    DefaultEncoderFactory.Builder(context)
                        .setRequestedVideoEncoderSettings(picture.build())
                        .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(AUDIO_BITRATE).build())
                        .build(),
                )
        }
        val transformer = builder.build()
        coroutineScope {
            val progress = launch {
                val holder = ProgressHolder()
                while (true) {
                    delay(200)
                    if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress / 100f)
                }
            }
            try {
                suspendCancellableCoroutine { done ->
                    transformer.addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            if (done.isActive) done.resume(Unit)
                        }

                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            if (done.isActive) done.resumeWithException(exportException)
                        }
                    })
                    transformer.start(composition, out.path)
                }
            } finally {
                progress.cancel()
                transformer.cancel() // (does nothing once it's done)
            }
        }
    }

    /** This phone has a video encoder that can keep to a bitrate. */
    private fun canBeSteady(): Boolean = EncoderUtil.getSupportedEncoders(MimeTypes.VIDEO_H264).any {
        EncoderUtil.isBitrateModeSupported(it, MimeTypes.VIDEO_H264, EncoderCapabilities.BITRATE_MODE_CBR)
    }

    // ---------------------------------------------------------------- pictures of a video

    /** Saves a still of the video at [uri] to [out] and returns a tiny one as text, to send along. Null if there's none. */
    fun poster(context: Context, uri: Uri, out: File): String? = poster(out) { setDataSource(context, uri) }

    fun poster(video: File, out: File): String? = poster(out) { setDataSource(video.path) }

    private fun poster(out: File, source: MediaMetadataRetriever.() -> Unit): String? {
        val frame = withRetriever(source) {
            val length = extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            // Not the very first picture: that one is often black or shaken.
            val at = min(1_000L, length / 3) * 1000
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                getScaledFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, POSTER_SIDE, POSTER_SIDE)
            } else {
                getFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } ?: getFrameAtTime()
        } ?: return null
        val still = fit(frame, POSTER_SIDE)
        val saved = runCatching { out.outputStream().use { still.compress(Bitmap.CompressFormat.JPEG, 80, it) } }.getOrDefault(false)
        return if (saved) runCatching { tinyText(still) }.getOrNull() else null
    }

    /** [still] in tiny, as text. */
    private fun tinyText(still: Bitmap): String? {
        // In ordinary colours (sRGB): its colour profile is left out below.
        val small = fit(still, TINY_SIDE)
        val tiny = createBitmap(small.width, small.height)
        Canvas(tiny).drawBitmap(small, 0f, 0f, null)
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
        val bytes = plainWebp(ByteArrayOutputStream().also { tiny.compress(format, 50, it) }.toByteArray())
        return Base64.encodeToString(bytes, Base64.NO_WRAP).takeIf { it.length <= TINY_CHARS }
    }

    /** The WebP picture [file] without its extras: for a tiny one, Android's colour profile takes more room than the picture. */
    fun plainWebp(file: ByteArray): ByteArray {
        val all = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN)
        var at = 12 // after "RIFF", the size and "WEBP"
        while (at + 8 <= file.size) {
            val length = all.getInt(at + 4)
            val end = at + 8L + length + (length and 1)
            if (length < 0 || end > file.size) return file
            when (String(file, at, 4, Charsets.US_ASCII)) {
                "ALPH" -> return file // see-through: it needs the extras
                "VP8 ", "VP8L" -> {
                    val part = end.toInt() - at
                    return ByteBuffer.allocate(12 + part).order(ByteOrder.LITTLE_ENDIAN)
                        .put("RIFF".toByteArray()).putInt(4 + part).put("WEBP".toByteArray())
                        .put(file, at, part).array()
                }
            }
            at = end.toInt()
        }
        return file
    }

    /** The tiny picture that came with a video, or null. */
    fun tiny(text: String?): Bitmap? {
        if (text.isNullOrEmpty() || text.length > TINY_CHARS) return null
        return runCatching {
            val bytes = Base64.decode(text, Base64.DEFAULT)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            // It comes from someone else: nothing that would unpack to something huge.
            if (bounds.outWidth !in 1..200 || bounds.outHeight !in 1..200) null else BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    }

    private fun fit(bitmap: Bitmap, side: Int): Bitmap {
        val scale = min(1f, side.toFloat() / max(bitmap.width, bitmap.height))
        if (scale >= 1f) return bitmap
        // In halves first: one big step down would look jagged.
        var current = bitmap
        while (max(current.width, current.height) > side * 2) current = current.scale(max(1, current.width / 2), max(1, current.height / 2))
        return current.scale(max(1, (bitmap.width * scale).roundToInt()), max(1, (bitmap.height * scale).roundToInt()))
    }

    private fun <T> withRetriever(source: MediaMetadataRetriever.() -> Unit, block: MediaMetadataRetriever.() -> T?): T? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.source()
            retriever.block()
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't look into a video: ${e.message}")
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** The size and length of a finished video file. */
    fun info(context: Context, file: File): Info? = info(context, file.toUri())
}
