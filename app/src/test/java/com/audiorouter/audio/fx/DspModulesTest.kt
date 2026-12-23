package com.audiorouter.audio.fx

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

class DspModulesTest {

    // ---------------------------------------------------------------- test signals

    /** 1 s of noise only (for learning), then 9 s of speech + noise: 3 × (2 s talking, 1 s pause). */
    private class Scene(val rate: Int, val speech: DoubleArray, val noise: DoubleArray) {
        val size = speech.size
        val mix = FloatArray(size) { (speech[it] + noise[it]).toFloat() }
    }

    private val scenes = HashMap<Int, Scene>()

    private fun scene(rate: Int): Scene = scenes.getOrPut(rate) {
        val total = 10 * rate
        val speech = DoubleArray(total)
        val learn = rate // the first second is noise only
        var phase = 0.0
        for (i in learn until total) {
            val t = (i - learn).toDouble() / rate
            val f0 = 150.0 * (1 + 0.08 * sin(2 * PI * 0.7 * t)) // gentle intonation, 138–162 Hz
            phase += 2 * PI * f0 / rate
            val cycle = t % 3.0
            val envelope = if (cycle < 2.0) 0.5 * (1 - cos(2 * PI * 4 * cycle)) else 0.0 // 4 Hz syllables
            if (envelope == 0.0) continue
            var v = 0.0
            for (k in 1..18) v += sin(k * phase) / k.toDouble().pow(0.7) // harmonics up to ~2.9 kHz
            speech[i] = 4000 * envelope * v
        }
        Scene(rate, speech, stationaryNoise(rate, total, seed = 7L))
    }

    /** White + pink-ish + 90 Hz hum, about 1500 RMS in total (input SNR ~3 dB against [scene]'s speech). */
    private fun stationaryNoise(rate: Int, total: Int, seed: Long): DoubleArray {
        val random = Random(seed)
        val white = DoubleArray(total) { random.nextGaussian() }
        val pink = DoubleArray(total)
        val corners = doubleArrayOf(100.0, 800.0, 5000.0)
        val weights = doubleArrayOf(1.0, 0.6, 0.35)
        for (c in corners.indices) {
            val a = exp(-2 * PI * corners[c] / rate)
            val part = DoubleArray(total)
            var y = 0.0
            for (i in 0 until total) {
                y = a * y + (1 - a) * random.nextGaussian()
                part[i] = y
            }
            val norm = weights[c] / rms(part, 0, total)
            for (i in 0 until total) pink[i] += part[i] * norm
        }
        val whiteScale = 900 / rms(white, 0, total)
        val pinkScale = 1000 / rms(pink, 0, total)
        return DoubleArray(total) {
            white[it] * whiteScale + pink[it] * pinkScale + 990 * sin(2 * PI * 90.0 * it / rate)
        }
    }

    private fun rms(x: DoubleArray, from: Int, to: Int): Double {
        var sum = 0.0
        for (i in from until to) sum += x[i] * x[i]
        return sqrt(sum / (to - from))
    }

    /** Feeds [input] through [process] in blocks whose sizes cycle through [sizes]. */
    private fun inBlocks(input: FloatArray, sizes: IntArray, process: (FloatArray, Int) -> Unit): FloatArray {
        val out = FloatArray(input.size)
        val block = FloatArray(sizes.max())
        var pos = 0
        var b = 0
        while (pos < input.size) {
            val n = min(sizes[b++ % sizes.size], input.size - pos)
            System.arraycopy(input, pos, block, 0, n)
            process(block, n)
            System.arraycopy(block, 0, out, pos, n)
            pos += n
        }
        return out
    }

    /** The block patterns every reducer test runs: 10 ms, 160, 480, odd sizes, and a mix that turns odd midway. */
    private fun blockPatterns(rate: Int): Map<String, IntArray> {
        val hop = rate / 100
        return linkedMapOf(
            "hop" to intArrayOf(hop),
            "160" to intArrayOf(160),
            "480" to intArrayOf(480),
            "7" to intArrayOf(7),
            "333" to intArrayOf(333),
            "mixed" to IntArray(60) { if (it < 50) hop else intArrayOf(7, 333, 1, 1000, 59)[it % 5] },
        )
    }

    // ---------------------------------------------------------------- noise reducer

    private class ReducerRun(
        val snrInDb: Double,
        val snrOutDb: Double,
        val pauseDropDb: Double,
        val latency: Int,
        val allFinite: Boolean,
        val learned: NoiseProfile?,
    ) {
        val gainDb get() = snrOutDb - snrInDb
    }

    private fun runReducer(
        rate: Int,
        sizes: IntArray,
        strength: Float = 1f,
        learn: Boolean = true,
        adaptive: Boolean = false,
        profile: NoiseProfile? = null,
    ): ReducerRun {
        val scene = scene(rate)
        val reducer = NoiseReducer()
        reducer.configure(rate)
        reducer.strength = strength
        reducer.adaptive = adaptive
        reducer.setProfile(profile)
        var learned: NoiseProfile? = null
        var learnedCalls = 0
        reducer.onLearned = {
            learned = it
            learnedCalls++
        }
        if (learn) reducer.startLearning(1000)
        val out = inBlocks(scene.mix, sizes) { block, n -> reducer.process(block, n) }
        if (learn) {
            assertEquals("onLearned once", 1, learnedCalls)
            assertTrue(!reducer.isLearning)
        }

        val latency = reducer.latencySamples
        val from = rate * 3 / 2 // 0.5 s after learning ends
        val to = scene.size - latency
        var speechPower = 0.0
        var noisePower = 0.0
        var errorPower = 0.0
        for (t in from until to) {
            val s = scene.speech[t]
            val e = out[t + latency] - s
            speechPower += s * s
            noisePower += scene.noise[t] * scene.noise[t]
            errorPower += e * e
        }
        var pauseIn = 0.0
        var pauseOut = 0.0
        for (cycle in 0 until 3) {
            val start = rate + (rate * (3 * cycle + 2.1)).toInt()
            val end = rate + (rate * (3 * cycle + 2.9)).toInt()
            for (t in start until min(end, to)) {
                pauseIn += scene.mix[t].toDouble() * scene.mix[t]
                pauseOut += out[t + latency].toDouble() * out[t + latency]
            }
        }
        return ReducerRun(
            snrInDb = 10 * log10(speechPower / noisePower),
            snrOutDb = 10 * log10(speechPower / errorPower),
            pauseDropDb = 10 * log10(pauseIn / pauseOut),
            latency = latency,
            allFinite = out.all { it.isFinite() },
            learned = learned,
        )
    }

    @Test
    fun noiseReducerImprovesSnrAndQuietsPauses() {
        for (rate in intArrayOf(16_000, 48_000)) {
            val hop = rate / 100
            for ((name, sizes) in blockPatterns(rate)) {
                val run = runReducer(rate, sizes)
                println(
                    "NoiseReducer $rate Hz, blocks $name: SNR %.1f -> %.1f dB (+%.1f), pauses -%.1f dB, latency %d"
                        .format(run.snrInDb, run.snrOutDb, run.gainDb, run.pauseDropDb, run.latency),
                )
                val aligned = sizes.all { it % hop == 0 }
                assertEquals("latency, $rate Hz blocks $name", if (aligned) hop else 2 * hop - 1, run.latency)
                assertTrue("finite output, $rate Hz blocks $name", run.allFinite)
                assertTrue("SNR gain ${run.gainDb} dB, $rate Hz blocks $name", run.gainDb >= 6.0)
                assertTrue("pause drop ${run.pauseDropDb} dB, $rate Hz blocks $name", run.pauseDropDb >= 10.0)
                val profile = run.learned
                assertNotNull(profile)
                assertEquals(rate, profile!!.sampleRate)
                assertEquals(profile.fftSize / 2 + 1, profile.power.size)
            }
        }
    }

    @Test
    fun noiseReducerAtZeroStrengthIsAnExactDelay() {
        for (rate in intArrayOf(16_000, 48_000)) {
            val scene = scene(rate)
            for ((name, sizes) in blockPatterns(rate)) {
                val reducer = NoiseReducer().apply {
                    configure(rate)
                    strength = 0f
                    adaptive = true
                }
                reducer.startLearning(500) // learning must not disturb the pass-through
                val out = inBlocks(scene.mix, sizes) { block, n -> reducer.process(block, n) }
                val latency = reducer.latencySamples
                val hop = rate / 100
                // Where the extra delay went in: never (whole hops), at once (odd from the start),
                // or at block 50 for "mixed" (one gap of hop - 1 zeros there).
                val switchAt = when {
                    latency == hop -> Int.MAX_VALUE
                    name == "mixed" -> 50 * hop
                    else -> 0
                }
                fun delayed(t: Int, by: Int) = if (t >= by) scene.mix[t - by] else 0f
                var worst = 0.0
                for (t in out.indices) {
                    val expected = when {
                        t < switchAt -> delayed(t, hop)
                        t < switchAt + hop - 1 -> 0f
                        else -> delayed(t, 2 * hop - 1)
                    }
                    worst = max(worst, abs(out[t] - expected).toDouble())
                }
                assertTrue("strength 0, $rate Hz blocks $name: off by $worst (latency $latency)", worst <= 1e-3)
            }
        }
    }

    @Test
    fun noiseReducerAdaptsWithoutAProfile() {
        for (rate in intArrayOf(16_000, 48_000)) {
            val run = runReducer(rate, intArrayOf(rate / 100), learn = false, adaptive = true)
            println(
                "NoiseReducer adaptive only $rate Hz: SNR %.1f -> %.1f dB (+%.1f), pauses -%.1f dB"
                    .format(run.snrInDb, run.snrOutDb, run.gainDb, run.pauseDropDb),
            )
            assertTrue(run.allFinite)
            assertTrue("adaptive SNR gain ${run.gainDb} dB", run.gainDb >= 4.0)
            assertTrue("adaptive pause drop ${run.pauseDropDb} dB", run.pauseDropDb >= 6.0)
        }
    }

    @Test
    fun noiseProfileSurvivesEncodeAndDecode() {
        val rate = 16_000
        val learned = runReducer(rate, intArrayOf(160)).learned!!
        val text = learned.encode()
        val decoded = NoiseProfile.decode(text)
        assertNotNull(decoded)
        assertEquals(learned.sampleRate, decoded!!.sampleRate)
        assertEquals(learned.fftSize, decoded.fftSize)
        assertArrayEquals(learned.power, decoded.power, 0f)
        println("NoiseProfile text: ${text.length} chars")

        // A saved profile works on its own, without learning again.
        val reused = runReducer(rate, intArrayOf(160), learn = false, profile = decoded)
        assertTrue("reused profile SNR gain ${reused.gainDb} dB", reused.gainDb >= 6.0)

        assertNull(NoiseProfile.decode(""))
        assertNull(NoiseProfile.decode("np1:16000:512:not base64!"))
        assertNull(NoiseProfile.decode("np1:16000:512:AAAA")) // wrong number of bins
        assertNull(NoiseProfile.decode("np2:" + text.substringAfter(':')))
    }

    @Test
    fun noiseReducerUsesAProfileFromAnotherRate() {
        val profile48 = runReducer(48_000, intArrayOf(480)).learned!!
        val reducer = NoiseReducer().apply {
            configure(16_000)
            setProfile(profile48)
        }
        // The two scenes' noise is not physically identical (same RMS per sample, not per Hz), so this
        // only checks that the mapped profile is used and behaves.
        val scene = scene(16_000)
        val out = inBlocks(scene.mix, intArrayOf(160)) { block, n -> reducer.process(block, n) }
        assertTrue(out.all { it.isFinite() })
        var inPower = 0.0
        var outPower = 0.0
        for (t in 16_000 * 3 + 1_600 until 16_000 * 4 - 1_600) { // a pause
            inPower += scene.mix[t].toDouble() * scene.mix[t]
            outPower += out[t + 160].toDouble() * out[t + 160]
        }
        val drop = 10 * log10(inPower / outPower)
        println("NoiseReducer 48 kHz profile used at 16 kHz: pause drop %.1f dB".format(drop))
        assertTrue("cross-rate pause drop $drop dB", drop >= 6.0)
    }

    @Test
    fun noiseReducerSwitchesSettingsMidStreamCleanly() {
        val rate = 16_000
        val hop = rate / 100
        val scene = scene(rate)
        val learned = runReducer(rate, intArrayOf(hop)).learned!!
        val reducer = NoiseReducer().apply {
            configure(rate)
            setProfile(learned)
        }
        val block = FloatArray(hop)
        val out = FloatArray(scene.size)
        var lastOffHop = -1
        for (b in 0 until scene.size / hop) {
            // Every 0.5 s: off, full, half with adaptive, no profile, full again...
            when ((b / 50) % 5) {
                0 -> reducer.strength = 0f
                1 -> reducer.strength = 1f
                2 -> {
                    reducer.strength = 0.5f
                    reducer.adaptive = true
                }
                3 -> reducer.setProfile(null)
                4 -> {
                    reducer.setProfile(learned)
                    reducer.adaptive = false
                    reducer.strength = 1f
                }
            }
            if ((b / 50) % 5 == 0 && b % 50 == 0) lastOffHop = b
            System.arraycopy(scene.mix, b * hop, block, 0, hop)
            reducer.process(block, hop)
            System.arraycopy(block, 0, out, b * hop, hop)
            // One hop after switching off (the cross-fade), the output is exactly the delayed input.
            if (reducer.strength == 0f && b >= lastOffHop + 1 && b * hop >= hop) {
                for (i in 0 until hop) {
                    val t = b * hop + i
                    assertEquals("pass-through at $t", scene.mix[t - hop], out[t], 1e-3f)
                }
            }
        }
        val peakIn = scene.mix.maxOf { abs(it) }
        val peakOut = out.maxOf { abs(it) }
        assertTrue(out.all { it.isFinite() })
        assertTrue("peak $peakOut vs input $peakIn", peakOut <= 1.2f * peakIn)
    }

    @Test
    fun noiseReducerSurvivesSilenceExtremesAndGarbage() {
        val rate = 48_000
        val reducer = NoiseReducer().apply {
            configure(rate)
            adaptive = true
        }
        reducer.startLearning(300)
        val random = Random(3)
        val block = FloatArray(480)
        var allFinite = true
        for (b in 0 until 600) {
            for (i in block.indices) {
                block[i] = when {
                    b < 100 -> 0f // digital silence, also while learning
                    b < 200 -> if ((i / 24) % 2 == 0) 32767f else -32768f // full-scale square wave
                    b < 300 -> (random.nextGaussian() * 1e-3).toFloat() // far below one 16-bit step
                    else -> (random.nextGaussian() * 3000).toFloat()
                }
            }
            if (b == 400) {
                block[10] = Float.NaN
                block[20] = Float.POSITIVE_INFINITY
            }
            reducer.process(block, block.size)
            if (!block.all { it.isFinite() }) allFinite = false
        }
        assertTrue("NaN/Inf in the output", allFinite)
    }

    // ---------------------------------------------------------------- audio bus

    @Test
    fun audioBusResamplesSixteenToFortyEightKilohertz() {
        val bus = AudioBus()
        val inBlock = FloatArray(160)
        val outBlock = FloatArray(480)
        val out = FloatArray(48_000 * 2)
        var written = 0
        var realBlocks = 0
        for (b in 0 until 200) {
            for (i in 0 until 160) inBlock[i] = (10_000 * sin(2 * PI * 1000.0 * (written + i) / 16_000)).toFloat()
            written += 160
            bus.write(inBlock, 0, 160, 16_000)
            val got = bus.read(outBlock, 0, 480, 48_000)
            if (got == 480) realBlocks++
            System.arraycopy(outBlock, 0, out, b * 480, 480)
        }
        // Zero crossings from 50 ms on (after the initial fill).
        val from = 48_000 / 20
        var crossings = 0
        for (i in from + 1 until out.size) if ((out[i - 1] < 0) != (out[i] < 0)) crossings++
        val freq = crossings / 2.0 / ((out.size - from - 1) / 48_000.0)
        println("AudioBus 16k -> 48k: %.1f Hz, %d underruns, %d of 200 blocks real".format(freq, bus.underruns, realBlocks))
        assertEquals(1000.0, freq, 5.0)
        assertEquals(0, bus.underruns)
        assertTrue(realBlocks >= 197)
    }

    private class DriftRun(val underruns: Int, val skips: Int, val minFillMs: Double, val maxFillMs: Double, val endFillMs: Double)

    /** 60 s of a writer at 16 kHz (160-sample blocks) whose clock runs [writerSpeed] × the reader's (480 at 48 kHz). */
    private fun simulateDrift(writerSpeed: Double): DriftRun {
        val bus = AudioBus()
        val inBlock = FloatArray(160)
        val outBlock = FloatArray(480)
        var writeTime = 0.0
        var readTime = 0.0037
        var written = 0L
        var minFill = Double.MAX_VALUE
        var maxFill = 0.0
        var underrunsAtStart = 0
        while (readTime < 60.0) {
            if (writeTime <= readTime) {
                for (i in 0 until 160) inBlock[i] = (8000 * sin(2 * PI * 440.0 * (written + i) / 16_000)).toFloat()
                written += 160
                bus.write(inBlock, 0, 160, 16_000)
                writeTime += 0.010 / writerSpeed
            } else {
                if (readTime >= 2.0) {
                    minFill = min(minFill, bus.fillMs)
                    maxFill = max(maxFill, bus.fillMs)
                } else {
                    underrunsAtStart = bus.underruns
                }
                bus.read(outBlock, 0, 480, 48_000)
                readTime += 0.010
            }
        }
        return DriftRun(bus.underruns - underrunsAtStart, bus.skips, minFill, maxFill, bus.fillMs)
    }

    @Test
    fun audioBusKeepsTheFillBoundedWhenClocksDrift() {
        for (speed in doubleArrayOf(1.01, 0.99, 1.0005, 1.0)) {
            val run = simulateDrift(speed)
            println(
                "AudioBus writer x%.4f: fill %.1f..%.1f ms (end %.1f), %d underruns after 2 s, %d skips"
                    .format(speed, run.minFillMs, run.maxFillMs, run.endFillMs, run.underruns, run.skips),
            )
            assertTrue("fill grew to ${run.maxFillMs} ms at x$speed", run.maxFillMs <= 60.0)
            assertTrue("end fill ${run.endFillMs} ms at x$speed", run.endFillMs in 5.0..45.0)
            assertTrue("${run.underruns} underruns at x$speed", run.underruns <= 3)
            assertTrue("${run.skips} skips at x$speed", run.skips <= 3)
        }
    }

    @Test
    fun audioBusUnderrunGivesZerosAndTheRealCount() {
        val bus = AudioBus()
        val out = FloatArray(480)
        assertEquals("nothing written yet", 0, bus.read(out, 0, 480, 48_000))
        assertTrue(out.all { it == 0f })

        val input = FloatArray(800) { 1000f + it } // 50 ms at 16 kHz, never zero
        for (b in 0 until 5) bus.write(input, b * 160, 160, 16_000) // in 10 ms blocks
        var partial = -1
        for (attempt in 0 until 10) {
            out.fill(Float.NaN)
            val got = bus.read(out, 0, 480, 48_000)
            for (i in got until 480) assertEquals("zeros after the real samples", 0f, out[i])
            for (i in 0 until got) assertTrue("real samples", out[i] >= 1000f)
            if (got < 480) {
                partial = got
                break
            }
        }
        println("AudioBus underrun: last read had $partial real samples")
        assertTrue("a partial read before running dry, got $partial", partial in 1 until 480)
        assertEquals("then it re-buffers", 0, bus.read(out, 0, 480, 48_000))
        assertTrue(out.all { it == 0f })
        assertEquals(1, bus.underruns)

        // After clear() nothing old comes out (without it, this read would be full).
        for (b in 0 until 5) bus.write(input, b * 160, 160, 16_000)
        bus.clear()
        assertEquals(0, bus.read(out, 0, 480, 48_000))
        for (b in 0 until 3) bus.write(input, b * 160, 160, 16_000)
        assertEquals("fresh audio plays again", 480, bus.read(out, 0, 480, 48_000))
    }

    @Test
    fun audioBusWorksAcrossRealThreads() {
        val bus = AudioBus()
        val errors = mutableListOf<Throwable>()
        var badSamples = 0
        var realSamples = 0L
        val writer = Thread {
            try {
                val block = FloatArray(160)
                var n = 0L
                repeat(3000) {
                    for (i in block.indices) block[i] = sin(2 * PI * 440.0 * (n + i) / 16_000).toFloat()
                    n += block.size
                    bus.write(block, 0, block.size, 16_000)
                    if (it % 4 == 0) Thread.yield()
                }
            } catch (e: Throwable) {
                synchronized(errors) { errors += e }
            }
        }
        val reader = Thread {
            try {
                val block = FloatArray(480)
                repeat(3000) {
                    val got = bus.read(block, 0, block.size, 48_000)
                    if (got !in 0..480) badSamples++
                    realSamples += got
                    for (i in block.indices) if (!block[i].isFinite() || abs(block[i]) > 1.0001f) badSamples++
                    for (i in got until block.size) if (block[i] != 0f) badSamples++
                    if (it % 3 == 0) Thread.yield()
                }
            } catch (e: Throwable) {
                synchronized(errors) { errors += e }
            }
        }
        writer.start()
        reader.start()
        writer.join(20_000)
        reader.join(20_000)
        assertTrue("errors: $errors", errors.isEmpty())
        assertEquals("bad samples", 0, badSamples)
        assertTrue("some audio got through", realSamples > 0)
        assertTrue(bus.fillMs in 0.0..1100.0) // capacity is counted at 48 kHz: ~1 s at 16 kHz
    }

    @Test
    fun audioBusFollowsAWriterRateChange() {
        val bus = AudioBus()
        val outBlock = FloatArray(480)
        val out = FloatArray(48_000 * 2)
        var t = 0.0
        for (b in 0 until 200) {
            val rate = if (b < 100) 16_000 else 48_000
            val n = rate / 100
            val inBlock = FloatArray(n) { (10_000 * sin(2 * PI * 1000.0 * (t + it.toDouble() / rate))).toFloat() }
            t += 0.010
            bus.write(inBlock, 0, n, rate)
            bus.read(outBlock, 0, 480, 48_000)
            System.arraycopy(outBlock, 0, out, b * 480, 480)
        }
        val from = 48_000 + 48_000 / 10 // 100 ms after the change
        var crossings = 0
        for (i in from + 1 until out.size) if ((out[i - 1] < 0) != (out[i] < 0)) crossings++
        val freq = crossings / 2.0 / ((out.size - from - 1) / 48_000.0)
        println("AudioBus after a 16k -> 48k writer change: %.1f Hz".format(freq))
        assertEquals(1000.0, freq, 5.0)
    }

    // ---------------------------------------------------------------- voice activity and gate

    private class GateScene(val rate: Int) {
        val noiseDb = -45.0
        val toneDb = -25.0
        val bursts = listOf(3.0, 5.0, 7.0, 9.0) // 0.5 s each
        val size = 11 * rate
        val signal: FloatArray

        init {
            val random = Random(11)
            val noiseRms = FULL_SCALE * dbToGain(noiseDb)
            val toneAmp = FULL_SCALE * dbToGain(toneDb) * sqrt(2.0)
            signal = FloatArray(size) { i ->
                val t = i.toDouble() / rate
                val tone = if (inBurst(t)) toneAmp * sin(2 * PI * 1000.0 * t) else 0.0
                (random.nextGaussian() * noiseRms + tone).toFloat()
            }
        }

        fun inBurst(t: Double) = bursts.any { t >= it && t < it + 0.5 }

        /** Seconds since the last burst ended (infinite before the first one). */
        fun sinceBurst(t: Double): Double = bursts.filter { it + 0.5 <= t }.maxOrNull()?.let { t - (it + 0.5) }
            ?: Double.POSITIVE_INFINITY
    }

    @Test
    fun voiceActivityFlagsBurstsAndIgnoresSteadyNoise() {
        val scene = GateScene(16_000)
        val vad = VoiceActivityDetector(16_000)
        val frame = 160
        var missed = 0
        var falseAlarms = 0
        var hangoverMissed = 0
        var burstLevel = 0.0
        var burstFrames = 0
        var floorAfterSettling = 0.0
        val block = FloatArray(frame)
        for (f in 0 until scene.size / frame) {
            System.arraycopy(scene.signal, f * frame, block, 0, frame)
            val speech = vad.process(block, frame)
            val t = f * frame.toDouble() / scene.rate
            val end = t + frame.toDouble() / scene.rate
            when {
                scene.inBurst(t) && scene.inBurst(end - 1e-6) -> {
                    if (!speech) missed++
                    burstLevel += vad.levelDb
                    burstFrames++
                }
                scene.inBurst(t) || scene.inBurst(end - 1e-6) -> Unit // partly in a burst
                scene.sinceBurst(t) < 0.28 -> if (!speech) hangoverMissed++
                scene.sinceBurst(t) < 0.35 -> Unit // hangover ending
                t >= 2.0 -> {
                    if (speech) falseAlarms++
                    if (t < 3.0) floorAfterSettling = vad.noiseFloorDb
                }
            }
        }
        println(
            "VAD: burst level %.1f dBFS, floor %.1f dBFS, %d missed, %d hangover misses, %d false alarms"
                .format(burstLevel / burstFrames, floorAfterSettling, missed, hangoverMissed, falseAlarms),
        )
        assertEquals("missed burst frames", 0, missed)
        assertEquals("hangover frames", 0, hangoverMissed)
        assertEquals("false alarms on noise", 0, falseAlarms)
        assertEquals(-25.0, burstLevel / burstFrames, 1.0)
        assertTrue("floor $floorAfterSettling dBFS", floorAfterSettling in -52.0..-45.0)
    }

    @Test
    fun voiceActivityCatchesUpWhenTheNoiseGetsLouder() {
        val rate = 16_000
        val vad = VoiceActivityDetector(rate)
        val random = Random(5)
        val block = FloatArray(160)
        var lastSpeechAt = 0.0
        for (f in 0 until 15 * 100) {
            val t = f / 100.0
            val rms = FULL_SCALE * dbToGain(if (t < 3.0) -50.0 else -38.0) // +12 dB, e.g. riding faster
            for (i in block.indices) block[i] = (random.nextGaussian() * rms).toFloat()
            if (vad.process(block, block.size)) lastSpeechAt = t
        }
        println("VAD after +12 dB of steady noise: last flagged %.2f s after the jump, floor %.1f dBFS".format(lastSpeechAt - 3.0, vad.noiseFloorDb))
        assertTrue("still flagging noise ${lastSpeechAt - 3.0} s after it got louder", lastSpeechAt - 3.0 < 6.0)
    }

    @Test
    fun voiceActivityKeepsFlaggingUnbrokenSpeech() {
        val rate = 16_000
        val vad = VoiceActivityDetector(rate)
        val random = Random(9)
        val block = FloatArray(160)
        var flagged = 0
        var counted = 0
        var phase = 0.0
        for (f in 0 until 12 * 100) {
            for (i in block.indices) {
                val t = (f * 160 + i).toDouble() / rate
                phase += 2 * PI * 140.0 / rate
                // Talking without a single pause after 2 s of quiet room: syllables dip only 12 dB.
                val envelope = if (t < 2.0) 0.0 else 0.25 + 0.75 * 0.5 * (1 - cos(2 * PI * 4 * t))
                var v = 0.0
                for (k in 1..10) v += sin(k * phase) / k
                block[i] = (3000 * envelope * v + random.nextGaussian() * FULL_SCALE * dbToGain(-60.0)).toFloat()
            }
            val speech = vad.process(block, block.size)
            if (f >= 250) {
                counted++
                if (speech) flagged++
            }
        }
        val share = flagged.toDouble() / counted
        println("VAD on 10 s of unbroken speech: %.1f%% of blocks flagged".format(share * 100))
        assertTrue("only ${share * 100}% flagged", share >= 0.95)
    }

    @Test
    fun noiseGateMutesNoiseAndPassesBursts() {
        val scene = GateScene(16_000)
        val gate = NoiseGate(16_000)
        val out = inBlocks(scene.signal, intArrayOf(160)) { block, n -> gate.process(block, n, enabled = true) }
        var burstIn = 0.0
        var burstOut = 0.0
        var noiseIn = 0.0
        var noiseOut = 0.0
        for (i in 0 until scene.size) {
            val t = i.toDouble() / scene.rate
            val x = scene.signal[i].toDouble()
            val y = out[i].toDouble()
            if (scene.inBurst(t)) {
                burstIn += x * x
                burstOut += y * y
            } else if (t >= 2.0 && scene.sinceBurst(t) >= 0.6) {
                noiseIn += x * x
                noiseOut += y * y
            }
        }
        val burstDb = 10 * log10(burstOut / burstIn)
        val noiseDb = 10 * log10(noiseOut / noiseIn)
        println("NoiseGate: bursts %.2f dB, noise %.1f dB".format(burstDb, noiseDb))
        assertEquals("bursts pass", 0.0, burstDb, 1.0)
        assertTrue("noise attenuated by ${-noiseDb} dB", noiseDb <= -20.0)

        // Disabled: untouched.
        val bypass = NoiseGate(16_000)
        val passed = inBlocks(scene.signal, intArrayOf(160)) { block, n -> bypass.process(block, n, enabled = false) }
        assertArrayEquals(scene.signal, passed, 0f)
    }
}
