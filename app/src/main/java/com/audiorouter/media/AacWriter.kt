package com.audiorouter.media

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteOrder

/**
 * Encodes 16-bit mono PCM into an AAC (.m4a) file, block by block. One thread only. Call
 * [finish] (keeps the file) or [abort] (doesn't) at the end.
 */
class AacWriter(private val file: File, private val rate: Int, bitrate: Int) {
    private val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    private val muxer: MediaMuxer
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var muxing = false
    private var samples = 0L
    private var released = false

    init {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
        }
        file.parentFile?.mkdirs()
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        } catch (e: Exception) {
            encoder.release()
            throw e
        }
    }

    val durationMs: Long get() = samples * 1000 / rate

    fun write(pcm: ShortArray, count: Int) {
        var offset = 0
        while (offset < count) {
            val index = encoder.dequeueInputBuffer(10_000)
            if (index < 0) {
                drain(false)
                continue
            }
            val input = encoder.getInputBuffer(index) ?: continue
            input.clear()
            input.order(ByteOrder.nativeOrder())
            val n = minOf(count - offset, input.remaining() / 2)
            for (i in 0 until n) input.putShort(pcm[offset + i])
            encoder.queueInputBuffer(index, 0, n * 2, samples * 1_000_000 / rate, 0)
            samples += n
            offset += n
        }
        drain(false)
    }

    /** Ends the file. False if nothing usable was written (the file is deleted then). */
    fun finish(): Boolean {
        var ok = false
        try {
            val index = encoder.dequeueInputBuffer(10_000)
            if (index >= 0) encoder.queueInputBuffer(index, 0, 0, samples * 1_000_000 / rate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drain(true)
            ok = muxing
        } catch (_: Exception) {
            ok = false
        } finally {
            release()
        }
        if (!ok) file.delete()
        return ok
    }

    fun abort() {
        release()
        file.delete()
    }

    private fun drain(endOfStream: Boolean) {
        var waits = 0
        while (true) {
            val index = encoder.dequeueOutputBuffer(info, if (endOfStream) 10_000 else 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!endOfStream || ++waits > MAX_END_WAITS) return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    track = muxer.addTrack(encoder.outputFormat)
                    muxer.start()
                    muxing = true
                }
                index >= 0 -> {
                    val buffer = encoder.getOutputBuffer(index)
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (buffer != null && muxing && !config && info.size > 0) muxer.writeSampleData(track, buffer, info)
                    encoder.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    private companion object {
        const val MAX_END_WAITS = 200 // × 10 ms
    }

    private fun release() {
        if (released) return
        released = true
        runCatching { encoder.stop() }
        encoder.release()
        if (muxing) runCatching { muxer.stop() }
        runCatching { muxer.release() }
    }
}
