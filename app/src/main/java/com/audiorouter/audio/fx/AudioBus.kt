package com.audiorouter.audio.fx

import kotlin.math.max
import kotlin.math.min

/**
 * Carries one stream of audio from one thread to another: your mic (capture thread) to your
 * earphones (render thread) for sidetone, or each call direction to a recorder thread.
 *
 * Exactly one thread writes and one thread reads (single producer, single consumer); neither ever
 * blocks or allocates. The two sides may run at different sample rates and on slightly different
 * clocks: samples are stored at the writer's rate and resampled when read (linear interpolation),
 * and the reader nudges its speed by up to ±2.5% to hold the buffer near [targetLatencyMs]. If
 * that is not enough it skips ahead (writer far too fast) or plays silence and re-buffers (writer
 * stalled or too slow). Playback starts, and restarts after running dry, with exactly the target
 * buffered: anything older is dropped.
 *
 * @param capacityMs room in the buffer, counted at 48 kHz. When it is full (reader stopped), new
 *   samples are dropped.
 * @param targetLatencyMs how much audio to keep buffered. Raised automatically to one writer block
 *   plus one reader block if that is more: the least that never runs dry. Choose more for a reader
 *   that wakes up irregularly (e.g. a recorder thread).
 */
class AudioBus(capacityMs: Int = 200, val targetLatencyMs: Int = 20) {
    private val capacity: Int
    private val mask: Long
    private val ring: FloatArray

    init {
        var size = 2
        val wanted = max(capacityMs, 1) * 48 + 1
        while (size < wanted) size = size shl 1
        capacity = size
        mask = (size - 1).toLong()
        ring = FloatArray(size)
    }

    // Written by the producer only.
    @Volatile
    private var writeIndex = 0L

    @Volatile
    private var writeBlock = 0
    private var producerRate = 0

    @Volatile
    private var announcedRate = 0

    @Volatile
    private var announcedStart = 0L

    @Volatile
    private var announceSerial = 0

    // Written by the consumer only.
    @Volatile
    private var readIndex = 0L
    private var fraction = 0.0
    private var sourceRate = 0
    private var seenSerial = 0
    private var buffering = true
    private var smoothedFill = Double.NaN
    private var integral = 0.0

    @Volatile
    private var clearRequested = false

    /** Times the reader ran dry since construction. */
    @Volatile
    var underruns = 0
        private set

    /** Times the reader had to jump ahead because far too much audio had piled up. */
    @Volatile
    var skips = 0
        private set

    /** Audio waiting in the buffer right now, in ms. */
    val fillMs: Double
        get() {
            val rate = announcedRate
            return if (rate <= 0) 0.0 else (writeIndex - readIndex) * 1000.0 / rate
        }

    /** Producer thread: queues [count] samples of [src] from [offset], recorded at [sampleRate]. */
    fun write(src: FloatArray, offset: Int, count: Int, sampleRate: Int) {
        val n = min(count, src.size - offset)
        if (n <= 0 || offset < 0 || sampleRate <= 0) return
        val w = writeIndex
        if (sampleRate != producerRate) {
            // Tell the reader that samples from here on are at the new rate.
            producerRate = sampleRate
            announcedRate = sampleRate
            announcedStart = w
            announceSerial++
        }
        val free = capacity - (w - readIndex).toInt()
        val take = min(n, free)
        val pos = (w and mask).toInt()
        val first = min(take, capacity - pos)
        System.arraycopy(src, offset, ring, pos, first)
        if (take > first) System.arraycopy(src, offset + first, ring, 0, take - first)
        writeBlock = n
        writeIndex = w + take
    }

    /**
     * Consumer thread: fills exactly [count] samples of [dst] from [offset] at [sampleRate].
     * Returns how many were real audio; the rest are zeros (nothing written yet, or an underrun,
     * after which it waits for the target fill again). Never blocks.
     */
    fun read(dst: FloatArray, offset: Int, count: Int, sampleRate: Int): Int {
        val n = min(count, dst.size - offset)
        if (n <= 0 || offset < 0) return 0
        var r = readIndex
        if (clearRequested) {
            clearRequested = false
            r = writeIndex
            restart()
        }
        val serial = announceSerial
        if (serial != seenSerial) {
            seenSerial = serial
            sourceRate = announcedRate
            r = max(r, announcedStart) // older samples are at the old rate: drop them
            restart()
        }
        val w = writeIndex
        if (sourceRate <= 0 || sampleRate <= 0) {
            dst.fill(0f, offset, offset + n)
            readIndex = r
            return 0
        }

        val baseStep = sourceRate.toDouble() / sampleRate
        val needed = (n * baseStep * (1 + MAX_SPEED)).toLong() + 2
        val target = max(targetLatencyMs.toLong() * sourceRate / 1000, writeBlock + needed)
            .coerceAtMost(capacity * 3L / 4) // a target the buffer cannot hold would never start
        var available = w - r
        if (buffering) {
            if (available < target) {
                dst.fill(0f, offset, offset + n)
                readIndex = r
                return 0
            }
            // Start exactly at the target, so the speed control starts with nothing to correct.
            r = w - target
            available = target
            fraction = 0.0
            buffering = false
        } else if (available > 2 * target + needed) {
            r = w - target
            available = target
            fraction = 0.0
            smoothedFill = Double.NaN
            skips++
        }

        // Drift control (PI): play slightly faster when the fill is above target, slower below.
        val dt = n.toDouble() / sampleRate
        val fill = (available - fraction) / sourceRate
        val targetS = target.toDouble() / sourceRate
        smoothedFill = if (smoothedFill.isNaN()) {
            fill
        } else {
            smoothedFill + (fill - smoothedFill) * min(1.0, dt / FILL_SMOOTH_S)
        }
        val error = smoothedFill - targetS
        integral = (integral + KI * error * dt).coerceIn(-MAX_SPEED, MAX_SPEED)
        val step = baseStep * (1 + (KP * error + integral).coerceIn(-MAX_SPEED, MAX_SPEED))

        var produced = 0
        var f = fraction
        while (produced < n && r + 1 < w) {
            val a = ring[(r and mask).toInt()]
            val b = ring[((r + 1) and mask).toInt()]
            dst[offset + produced] = (a + f * (b - a)).toFloat()
            produced++
            f += step
            if (f >= 1.0) {
                val whole = f.toLong()
                r += whole
                f -= whole
            }
        }
        if (produced < n) {
            dst.fill(0f, offset + produced, offset + n)
            if (r > w) r = w
            f = 0.0
            buffering = true
            underruns++
        }
        fraction = f
        readIndex = r
        return produced
    }

    /** Drops everything buffered. Safe from any thread; the reader applies it at its next read. */
    fun clear() {
        clearRequested = true
    }

    private fun restart() {
        buffering = true
        fraction = 0.0
        smoothedFill = Double.NaN
        integral = 0.0
    }

    private companion object {
        const val MAX_SPEED = 0.025
        const val KP = 1.6 // per second of fill error
        const val KI = 1.0
        const val FILL_SMOOTH_S = 0.2
    }
}
