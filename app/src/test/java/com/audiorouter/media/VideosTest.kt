package com.audiorouter.media

import com.audiorouter.chat.VideoLanes
import com.audiorouter.data.E2e
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a video is turned into before it's sent, and the pieces it goes in. */
class VideosTest {
    /** A video of [seconds] at [mbps] million bits a second, as phones film them. */
    private fun video(
        width: Int = 1920,
        height: Int = 1080,
        seconds: Double = 10.0,
        mbps: Double = 17.0,
        fps: Float = 30f,
        h264: Boolean = true,
        hdr: Boolean = false,
    ) = Videos.Info(width, height, (seconds * 1000).toLong(), (seconds * mbps * 1_000_000 / 8).toLong(), fps, h264, hdr, sound = true)

    private fun plan(info: Videos.Info, lowData: Boolean = false, squeeze: Float = 1f) = Videos.plan(info, lowData, squeeze)

    /** Bytes that a video of this length has with this plan. */
    private fun Videos.Plan.bytes(info: Videos.Info) = (videoBitrate + 96_000L) * info.durationMs / 8000

    @Test
    fun aShortVideoIsMadeSmallerAndStaysSharp() {
        val p = plan(video())
        assertFalse(p.asIs)
        assertEquals(1280, p.width)
        assertEquals(720, p.height)
        assertEquals(2_000_000, p.videoBitrate)
        assertFalse("there's room, so the encoder may take more where it needs it", p.steady)
        assertFalse(p.dropFrames)
    }

    @Test
    fun theLongestVideoStillFits() {
        val info = video(seconds = 180.9)
        val p = plan(info)
        assertTrue(p.bytes(info) <= 20_000_000)
        assertTrue("without this, phones since Android 12 make it far bigger", p.steady)
        assertEquals(854, max(p.width, p.height))
    }

    @Test
    fun lessDataMeansLessThanHalf() {
        val info = video()
        val p = plan(info, lowData = true)
        assertTrue(p.bytes(info) < plan(info).bytes(info) / 2 + 1)
        assertTrue(p.steady)
        assertEquals(960, p.width)
        assertEquals(540, p.height)
    }

    @Test
    fun aSmallVideoGoesAsItIs() {
        val small = video(width = 848, height = 480, seconds = 30.0, mbps = 0.6)
        assertTrue(plan(small).asIs)
        assertFalse("only H.264 plays everywhere", plan(small.copy(h264 = false)).asIs)
        assertFalse("bright colours need converting", plan(small.copy(hdr = true)).asIs)
        assertFalse(plan(small.copy(width = 1920, height = 1080)).asIs)
        assertFalse("its size isn't known", plan(small.copy(bytes = 0)).asIs)
    }

    /** Some phones make more of it than asked: the second try has to come out smaller, whatever set the first one's size. */
    @Test
    fun aSecondTryIsReallySmaller() {
        val longest = video(seconds = 180.0)
        val fewBits = video(seconds = 180.0, mbps = 0.6, h264 = false)
        val smallPicture = video(width = 480, height = 270, seconds = 180.0)
        for (info in listOf(longest, fewBits, smallPicture)) {
            val first = plan(info)
            val second = plan(info, squeeze = 0.7f)
            assertFalse(second.asIs)
            assertTrue("$info: ${first.videoBitrate}, then ${second.videoBitrate}", second.videoBitrate <= first.videoBitrate * 0.71)
            assertTrue(second.steady)
        }
    }

    @Test
    fun anyShapeAndSpeedWorks() {
        val upright = plan(video(width = 1080, height = 1920))
        assertEquals(720, upright.width)
        assertEquals(1280, upright.height)
        // Encoders refuse odd sizes, and nothing is made bigger than it was.
        for ((w, h) in listOf(853 to 481, 1279 to 719, 641 to 1137, 3 to 3, 4000 to 100)) {
            val p = plan(video(width = w, height = h))
            assertTrue("$w x $h became ${p.width} x ${p.height}", p.width % 2 == 0 && p.height % 2 == 0 && p.width >= 2 && p.height >= 2)
            assertTrue(p.width <= w + 1 && p.height <= h + 1)
        }
        assertTrue(plan(video(fps = 60f)).dropFrames)
        assertTrue("never too little to see anything", plan(video(mbps = 0.05, h264 = false)).videoBitrate >= 250_000)
    }

    @Test
    fun piecesFitTheServer() {
        assertEquals(1, VideoLanes.pieces(1))
        assertEquals(1, VideoLanes.pieces(1_400_000))
        assertEquals(2, VideoLanes.pieces(1_400_001))
        assertEquals(18, VideoLanes.pieces(Videos.MAX_BYTES))
        val sealed = E2e.sealPart(E2e.newFileKey(), ByteArray(1_400_000), 0, 18)
        assertTrue("the server takes 1.5 MB (${sealed.size})", sealed.size <= 1_500_000)
    }

    // ---------------------------------------------------------------- the tiny picture sent along

    private fun chunk(name: String, content: ByteArray): ByteArray {
        val padded = content.size + (content.size and 1)
        return ByteBuffer.allocate(8 + padded).order(ByteOrder.LITTLE_ENDIAN).put(name.toByteArray()).putInt(content.size).put(content).array()
    }

    private fun webp(vararg chunks: ByteArray): ByteArray {
        val body = chunks.fold(ByteArray(0)) { a, b -> a + b }
        return ByteBuffer.allocate(12 + body.size).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(4 + body.size).put("WEBP".toByteArray()).put(body).array()
    }

    @Test
    fun theColourProfileIsLeftOutOfTheTinyPicture() {
        val picture = chunk("VP8 ", ByteArray(33) { it.toByte() }) // (An odd size: such parts are padded.)
        val profile = chunk("ICCP", ByteArray(500))
        val plain = webp(picture)
        assertArrayEquals(plain, Videos.plainWebp(webp(chunk("VP8X", ByteArray(10)), profile, picture)))
        assertArrayEquals(plain, Videos.plainWebp(webp(picture, chunk("EXIF", ByteArray(20)))))
        assertArrayEquals(plain, Videos.plainWebp(plain))
        // Anything unexpected stays as it was.
        val seeThrough = webp(chunk("VP8X", ByteArray(10)), chunk("ALPH", ByteArray(8)), picture)
        assertSame(seeThrough, Videos.plainWebp(seeThrough))
        val cutOff = plain.copyOf(plain.size - 5)
        assertSame(cutOff, Videos.plainWebp(cutOff))
        val nothing = ByteArray(0)
        assertSame(nothing, Videos.plainWebp(nothing))
    }
}
