package com.audiorouter.audio.fx

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * A learned picture of the background noise: its average power in each FFT bin, as measured by
 * [NoiseReducer] at [sampleRate] with an FFT of [fftSize] points ([power] has fftSize / 2 + 1 values).
 */
class NoiseProfile(val sampleRate: Int, val fftSize: Int, val power: FloatArray) {

    /** Compact text for SharedPreferences: `np1:<rate>:<fft size>:<base64 of little-endian floats>`. */
    fun encode(): String {
        val bytes = ByteBuffer.allocate(power.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (p in power) bytes.putFloat(p)
        return "$PREFIX:$sampleRate:$fftSize:" + Base64.getEncoder().encodeToString(bytes.array())
    }

    /** True if the numbers make sense: sizes match and every power is finite and not negative. */
    internal val isValid: Boolean
        get() = sampleRate in MIN_RATE..MAX_RATE && fftSize >= 2 && fftSize and (fftSize - 1) == 0 &&
            power.size == fftSize / 2 + 1 && power.all { it.isFinite() && it >= 0f }

    companion object {
        private const val PREFIX = "np1"
        internal const val MIN_RATE = 1_000
        internal const val MAX_RATE = 768_000

        /** Reads text made by [encode]. Null if it is damaged or from an unknown version. */
        fun decode(text: String): NoiseProfile? {
            val parts = text.trim().split(':')
            if (parts.size != 4 || parts[0] != PREFIX) return null
            val rate = parts[1].toIntOrNull() ?: return null
            val fft = parts[2].toIntOrNull() ?: return null
            val bytes = try {
                Base64.getDecoder().decode(parts[3])
            } catch (e: IllegalArgumentException) {
                return null
            }
            if (bytes.size % 4 != 0) return null
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val power = FloatArray(bytes.size / 4) { buffer.getFloat() }
            return NoiseProfile(rate, fft, power).takeIf { it.isValid }
        }
    }
}

/**
 * Learned noise reduction for your mic: takes steady engine, road and wind noise out of your
 * voice before it is sent.
 *
 * How it works: the sound is cut into 20 ms frames that overlap by half (one 10 ms hop), each
 * frame goes through an FFT, and every frequency bin is turned down by how much of it looks like
 * noise. That is a Wiener filter whose speech-to-noise estimate is smoothed over time (Ephraim and
 * Malah's "decision-directed" rule), which keeps the leftover hiss smooth instead of twinkly. The
 * picture of the noise comes from [startLearning] (a few seconds of you not talking) and/or from
 * [adaptive] tracking.
 *
 * Threads: [configure] and [process] belong to the audio thread. [strength], [adaptive],
 * [startLearning] and [setProfile] may be used from any thread and take effect at the next hop.
 * Nothing is allocated per block, except a resized learning buffer if the rate changes at the very
 * moment learning starts.
 */
class NoiseReducer {

    /** 0 = off (exact pass-through, still delayed by [latencySamples]), 1 = full reduction. */
    @Volatile
    var strength: Float = 1f
        set(value) {
            field = if (value.isNaN()) 0f else value.coerceIn(0f, 1f)
        }

    /** Also follow slowly changing noise (minimum tracking). It can raise the learned profile, never lower it. */
    @Volatile
    var adaptive: Boolean = false

    /** Called on the audio thread when learning has finished. The new profile is already in use. */
    @Volatile
    var onLearned: ((NoiseProfile) -> Unit)? = null

    /**
     * Delay from input to output. One hop (10 ms) as long as every block is a whole number of hops,
     * which is what WebRTC delivers. The first block that would end in the middle of a hop adds
     * hop - 1 samples of delay for good (until [configure]), the least that works for any block
     * size. It is added before that block goes out, so if it is the first block the output simply
     * has the longer delay from the start; later on it means one short gap.
     */
    val latencySamples: Int
        get() = hop + extraDelay

    /** True while a [startLearning] request is still collecting noise. */
    val isLearning: Boolean
        get() = learning != null || pendingLearning.get() != null

    private class Learning(val profile: NoiseProfile, val hops: Int, val durationMs: Int) {
        val sum = DoubleArray(profile.power.size)
        var done = 0
    }

    private val pendingLearning = AtomicReference<Learning?>(null)

    @Volatile
    private var learning: Learning? = null

    @Volatile
    private var requestedProfile: NoiseProfile? = null
    private var appliedProfile: NoiseProfile? = null

    @Volatile
    private var sampleRate = 0

    @Volatile
    private var hop = 0

    @Volatile
    private var fftSize = 0

    @Volatile
    private var extraDelay = 0

    private var frameSize = 0
    private var bins = 0
    private var fft = Fft(2)
    private var window = DoubleArray(0)
    private var re = DoubleArray(0)
    private var im = DoubleArray(0)

    // Input: the hop being collected and the one before it (the first half of the next frame).
    private var inHop = DoubleArray(0)
    private var prevHop = DoubleArray(0)
    private var inFill = 0

    // Output: the second half of the last frame waiting to be overlap-added, and a small FIFO.
    private var overlap = DoubleArray(0)
    private var outRing = DoubleArray(0)
    private var outRead = 0
    private var outWrite = 0
    private var outCount = 0

    // Per-bin state.
    private var power = DoubleArray(0)
    private var profileNoise = DoubleArray(0)
    private var hasProfile = false
    private var smoothPower = DoubleArray(0)
    private var minPower = DoubleArray(0)
    private var trackerReady = false
    private var cleanPower = DoubleArray(0)
    private var gains = DoubleArray(0)
    private var wetBefore = false
    private var riseFactor = 1.0
    private var silencePower = 0.0

    init {
        configure(48_000)
    }

    /** Sets up for [sampleRate] and resets everything except the profile and settings. */
    fun configure(sampleRate: Int) {
        val rate = sampleRate.coerceIn(NoiseProfile.MIN_RATE, NoiseProfile.MAX_RATE)
        val h = hopFor(rate)
        val n = 2 * h
        var m = 2
        while (m < n) m = m shl 1
        val k = m / 2 + 1

        frameSize = n
        bins = k
        fft = Fft(m)
        window = DoubleArray(n) { sin(PI * it / n) } // sqrt of a periodic Hann: halves overlap-add to 1
        re = DoubleArray(m)
        im = DoubleArray(m)
        inHop = DoubleArray(h)
        prevHop = DoubleArray(h)
        inFill = 0
        overlap = DoubleArray(h)
        outRing = DoubleArray(2 * h)
        outRead = 0
        outWrite = 0
        outCount = 0
        power = DoubleArray(k)
        profileNoise = DoubleArray(k)
        hasProfile = false
        smoothPower = DoubleArray(k)
        minPower = DoubleArray(k)
        trackerReady = false
        cleanPower = DoubleArray(k)
        gains = DoubleArray(k)
        wetBefore = false
        riseFactor = 10.0.pow(TRACK_RISE_DB_PER_S * h / rate / 10)
        silencePower = SILENCE_RMS * SILENCE_RMS * h * k

        this.sampleRate = rate
        hop = h
        fftSize = m
        extraDelay = 0

        applyProfile(requestedProfile)
        val restart = pendingLearning.getAndSet(null) ?: learning
        learning = restart?.let { newLearning(rate, m, it.durationMs) }
    }

    /**
     * Cleans [count] samples of [block] in place. Any block size works (see [latencySamples]);
     * samples are in the 16-bit range.
     */
    fun process(block: FloatArray, count: Int) {
        val total = min(count, block.size)
        if (total <= 0) return
        // A block that will end mid-hop: add the extra delay before any of it goes out, so the
        // whole block (and everything after) shares one latency.
        if (extraDelay == 0 && (inFill + total) % hop != 0) addExtraDelay(0)
        var i = 0
        while (i < total) {
            // Work in segments that end at a hop boundary or at the end of the block.
            val segment = min(total - i, hop - inFill)
            for (j in 0 until segment) {
                val x = block[i + j]
                inHop[inFill + j] = if (x.isFinite()) x.toDouble() else 0.0
            }
            inFill += segment
            if (inFill == hop) {
                processHop()
                inFill = 0
            }
            if (outCount < segment) addExtraDelay(segment)
            for (j in 0 until segment) block[i + j] = pop().toFloat()
            i += segment
        }
    }

    /**
     * Averages the noise over the next [durationMs] (keep quiet meanwhile), then uses it as the
     * profile and calls [onLearned]. Starting again restarts the measurement.
     */
    fun startLearning(durationMs: Int) {
        pendingLearning.set(newLearning(sampleRate, fftSize, durationMs))
    }

    /**
     * Uses [profile] as the noise picture. One learned at another sample rate or FFT size is
     * interpolated onto this rate's bins (above its top frequency, its value near the top is
     * held). Null (or a damaged profile) = no profile: adaptive tracking only, or pass-through.
     */
    fun setProfile(profile: NoiseProfile?) {
        requestedProfile = profile
    }

    private fun newLearning(rate: Int, fft: Int, durationMs: Int): Learning {
        val ms = durationMs.coerceAtLeast(0)
        val hops = max(1, ceil(ms.toDouble() * rate / (1000.0 * hopFor(rate))).toInt())
        return Learning(NoiseProfile(rate, fft, FloatArray(fft / 2 + 1)), hops, ms)
    }

    private fun push(value: Double) {
        outRing[outWrite] = value
        if (++outWrite == outRing.size) outWrite = 0
        outCount++
    }

    private fun pop(): Double {
        val value = outRing[outRead]
        if (++outRead == outRing.size) outRead = 0
        outCount--
        return value
    }

    /** From now on keep hop - 1 more samples of delay: enough for any block size. */
    private fun addExtraDelay(needed: Int) {
        if (extraDelay == 0) {
            repeat(hop - 1) { push(0.0) }
            extraDelay = hop - 1
        }
        while (outCount < needed) push(0.0) // cannot happen with the delay above; just a safety net
    }

    private fun processHop() {
        val requested = requestedProfile
        if (requested !== appliedProfile) applyProfile(requested)
        pendingLearning.get()?.let { job ->
            learning = if (job.profile.sampleRate == sampleRate && job.profile.fftSize == fftSize) {
                job
            } else {
                newLearning(sampleRate, fftSize, job.durationMs) // the rate changed meanwhile (rare)
            }
            pendingLearning.compareAndSet(job, null) // a newer request stays pending and restarts it
        }
        val job = learning
        val s = strength
        val adapt = adaptive
        val wet = s > 0f && (hasProfile || adapt)

        if (wet || job != null) analyse()
        if (job != null) learn(job)
        if (wet) {
            if (!wetBefore) startWet()
            if (adapt) trackNoise() else trackerReady = false
            filter(s, adapt)
        } else {
            trackerReady = false
            if (wetBefore) {
                // Last processed frame fades out while the untouched signal fades in.
                for (n in 0 until hop) push(prevHop[n] * window[n] * window[n] + overlap[n])
            } else {
                for (n in 0 until hop) push(prevHop[n])
            }
        }
        wetBefore = wet
        System.arraycopy(inHop, 0, prevHop, 0, hop)
    }

    /** Windows the frame (previous hop + this hop), FFTs it and fills [power]. */
    private fun analyse() {
        for (n in 0 until hop) {
            re[n] = prevHop[n] * window[n]
            re[n + hop] = inHop[n] * window[n + hop]
        }
        re.fill(0.0, frameSize, fftSize)
        im.fill(0.0)
        fft.transform(re, im, inverse = false)
        for (k in 0 until bins) power[k] = re[k] * re[k] + im[k] * im[k]
    }

    private fun learn(job: Learning) {
        val sum = job.sum
        for (k in 0 until bins) sum[k] += power[k]
        if (++job.done < job.hops) return
        val out = job.profile.power
        for (k in 0 until bins) out[k] = (sum[k] / job.done).toFloat()
        learning = null
        requestedProfile = job.profile
        applyProfile(job.profile)
        onLearned?.invoke(job.profile)
    }

    /** Switching on: pretend the previous frame went through untouched, so nothing clicks. */
    private fun startWet() {
        for (n in 0 until hop) overlap[n] = prevHop[n] * window[n + hop] * window[n + hop]
        cleanPower.fill(0.0)
        gains.fill(1.0)
    }

    /** Minimum tracking: a lightly smoothed power that drops at once but rises only ~2 dB/s. */
    private fun trackNoise() {
        var total = 0.0
        for (k in 0 until bins) total += power[k]
        if (total < silencePower) return // muted mic: would drag the estimate to zero
        if (!trackerReady) {
            for (k in 0 until bins) {
                smoothPower[k] = power[k]
                minPower[k] = power[k]
            }
            trackerReady = true
            return
        }
        for (k in 0 until bins) {
            val smooth = TRACK_SMOOTH * smoothPower[k] + (1 - TRACK_SMOOTH) * power[k]
            smoothPower[k] = smooth
            minPower[k] = if (smooth < minPower[k]) smooth else minPower[k] * riseFactor
        }
    }

    /**
     * Per-bin gains, inverse FFT, synthesis window and overlap-add: one hop of output.
     *
     * The gain is a Wiener gain with Ephraim–Malah's decision-directed speech-to-noise estimate,
     * refined by a second step that uses this frame's own result (Plapous' two-step version, which
     * removes the one-frame lag that would otherwise dull every syllable onset). The noise is
     * over-subtracted by (1 + strength) in bins at the noise level, fading to none by 10 dB above
     * it, so noise peaks are pushed down while the bins carrying speech are left alone.
     */
    private fun filter(s: Float, adapt: Boolean) {
        val floor = dbToGain(FLOOR_DB * s)
        val half = fftSize / 2
        val tracked = adapt && trackerReady
        for (k in 0 until bins) {
            var noise = if (hasProfile) profileNoise[k] else 0.0
            if (tracked) noise = max(noise, minPower[k] * MIN_TRACK_BIAS)
            val base = max(noise, TINY_POWER)
            val p = power[k]
            val ratio = p / base
            val over = when {
                ratio <= 1.0 -> 1.0
                ratio >= OVER_FADE_RATIO -> 0.0
                else -> 1 - 10 * log10(ratio) / OVER_FADE_DB
            }
            val lambda = base * (1 + s * over)
            val gamma = p / lambda
            val xi = max(DD_ALPHA * cleanPower[k] / lambda + (1 - DD_ALPHA) * max(gamma - 1, 0.0), MIN_XI)
            val first = xi / (1 + xi)
            val refined = first * first * gamma
            val applied = max(refined / (1 + refined), floor)
            cleanPower[k] = applied * applied * p
            // Light smoothing across time: gains rise at once (onsets) but fall a little slower.
            val g = if (applied >= gains[k]) applied else GAIN_SMOOTH * gains[k] + (1 - GAIN_SMOOTH) * applied
            gains[k] = g
            re[k] *= g
            im[k] *= g
            if (k in 1 until half) {
                re[fftSize - k] *= g
                im[fftSize - k] *= g
            }
        }
        fft.transform(re, im, inverse = true)
        val scale = 1.0 / fftSize
        for (n in 0 until hop) {
            push(re[n] * scale * window[n] + overlap[n])
            overlap[n] = re[n + hop] * scale * window[n + hop]
        }
    }

    /** Puts [p] onto this rate's bins, interpolating if it was learned at another rate or FFT size. */
    private fun applyProfile(p: NoiseProfile?) {
        appliedProfile = p
        if (p == null || !p.isValid) {
            hasProfile = false
            return
        }
        if (p.sampleRate == sampleRate && p.fftSize == fftSize) {
            for (k in 0 until bins) profileNoise[k] = p.power[k].toDouble()
        } else {
            val sourceBins = p.power.size
            val binRatio = (sampleRate.toDouble() / fftSize) / (p.sampleRate.toDouble() / p.fftSize)
            // The same noise gives bin powers in proportion to rate × window energy (= rate × hop).
            val scale = (sampleRate.toDouble() * hop) / (p.sampleRate.toDouble() * hopFor(p.sampleRate))
            val top = (sourceBins - 1) * 0.9 // stay below the anti-alias roll-off near its Nyquist
            for (k in 0 until bins) {
                val pos = min(k * binRatio, top)
                val i0 = pos.toInt()
                val t = pos - i0
                val i1 = min(i0 + 1, sourceBins - 1)
                profileNoise[k] = (p.power[i0] * (1 - t) + p.power[i1] * t) * scale
            }
        }
        hasProfile = true
    }

    private companion object {
        const val FLOOR_DB = -14.0 // at full strength
        const val DD_ALPHA = 0.98
        const val MIN_XI = 1e-3
        const val GAIN_SMOOTH = 0.3 // light smoothing across time
        const val OVER_FADE_DB = 10.0
        const val OVER_FADE_RATIO = 10.0 // = OVER_FADE_DB as a power ratio
        const val TRACK_SMOOTH = 0.85 // per 10 ms hop
        const val TRACK_RISE_DB_PER_S = 2.0
        const val MIN_TRACK_BIAS = 2.0 // the tracked minimum sits below the average noise
        const val TINY_POWER = 1e-6
        const val SILENCE_RMS = 0.1 // in 16-bit steps

        fun hopFor(rate: Int) = max(1, rate / 100)
    }
}

/** In-place iterative radix-2 FFT of one fixed size (a power of two). The inverse is not scaled. */
internal class Fft(val size: Int) {
    private val cosTable = DoubleArray(size / 2) { cos(2 * PI * it / size) }
    private val sinTable = DoubleArray(size / 2) { sin(2 * PI * it / size) }
    private val reversed = IntArray(size)

    init {
        require(size >= 2 && size and (size - 1) == 0) { "FFT size must be a power of two" }
        val bits = Integer.numberOfTrailingZeros(size)
        for (i in 0 until size) reversed[i] = Integer.reverse(i) ushr (32 - bits)
    }

    fun transform(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        for (i in 0 until size) {
            val j = reversed[i]
            if (j > i) {
                val tr = re[i]
                re[i] = re[j]
                re[j] = tr
                val ti = im[i]
                im[i] = im[j]
                im[j] = ti
            }
        }
        val sign = if (inverse) 1.0 else -1.0
        var length = 2
        while (length <= size) {
            val half = length / 2
            val stride = size / length
            var start = 0
            while (start < size) {
                var t = 0
                for (a in start until start + half) {
                    val b = a + half
                    val wr = cosTable[t]
                    val wi = sign * sinTable[t]
                    val xr = re[b] * wr - im[b] * wi
                    val xi = re[b] * wi + im[b] * wr
                    re[b] = re[a] - xr
                    im[b] = im[a] - xi
                    re[a] += xr
                    im[a] += xi
                    t += stride
                }
                start += length
            }
            length = length shl 1
        }
    }
}
