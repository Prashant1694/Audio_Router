package com.audiorouter.call

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SdpTest {
    // Trimmed from a real WebRTC Android offer.
    private val offer = listOf(
        "v=0",
        "o=- 4611731400430051336 2 IN IP4 127.0.0.1",
        "s=-",
        "t=0 0",
        "a=group:BUNDLE 0",
        "m=audio 9 UDP/TLS/RTP/SAVPF 111 63 9 0 8 13 110 126",
        "a=mid:0",
        "a=rtpmap:111 opus/48000/2",
        "a=rtcp-fb:111 transport-cc",
        "a=fmtp:111 minptime=10;useinbandfec=1",
        "a=rtpmap:63 red/48000/2",
        "a=fmtp:63 111/111",
        "a=rtpmap:9 G722/8000",
        "",
    ).joinToString("\r\n")

    private fun opusParams(sdp: String): Map<String, String> {
        val fmtp = sdp.split("\r\n").single { it.startsWith("a=fmtp:111 ") }
        val pairs = fmtp.removePrefix("a=fmtp:111 ").split(';')
        val map = pairs.associate { it.substringBefore('=') to it.substringAfter('=') }
        assertEquals("no duplicate parameters", pairs.size, map.size)
        return map
    }

    @Test
    fun asksForFullBandOpusWithErrorCorrection() {
        val params = opusParams(Sdp.tuneOpus(offer))
        assertEquals("1", params["useinbandfec"])
        assertEquals("0", params["usedtx"])
        assertEquals("64000", params["maxaveragebitrate"])
        assertEquals("48000", params["maxplaybackrate"])
        assertEquals("0", params["stereo"])
        assertEquals("10", params["minptime"])
    }

    @Test
    fun leavesTheRestOfTheOfferAlone() {
        val tuned = Sdp.tuneOpus(offer)
        val before = offer.split("\r\n").filterNot { it.startsWith("a=fmtp:111 ") }
        val after = tuned.split("\r\n").filterNot { it.startsWith("a=fmtp:111 ") }
        assertEquals(before, after)
        assertTrue("keeps the final line break", tuned.endsWith("\r\n"))
    }

    @Test
    fun addsTheParametersWhenTheOfferHasNone() {
        val bare = offer.replace("a=fmtp:111 minptime=10;useinbandfec=1\r\n", "")
        val lines = Sdp.tuneOpus(bare).split("\r\n")
        val rtpmap = lines.indexOf("a=rtpmap:111 opus/48000/2")
        assertTrue(lines[rtpmap + 1].startsWith("a=fmtp:111 "))
        assertEquals("64000", opusParams(lines.joinToString("\r\n"))["maxaveragebitrate"])
    }

    @Test
    fun lessDataAsksForLowBitrateLongerPacketsAndNoSilence() {
        val tuned = Sdp.tuneOpus(offer, lowData = true)
        val params = opusParams(tuned)
        assertEquals("16000", params["maxaveragebitrate"])
        assertEquals("1", params["usedtx"])
        assertEquals("1", params["useinbandfec"])
        val lines = tuned.split("\r\n")
        assertEquals(1, lines.count { it.startsWith("a=ptime:") })
        // In the audio section, right after Opus's fmtp line.
        assertEquals("a=ptime:40", lines[lines.indexOfFirst { it.startsWith("a=fmtp:111 ") } + 1])
    }

    @Test
    fun limitingWhatWeSendLowersTheirAskButNeverRaisesIt() {
        val theirs = Sdp.tuneOpus(offer) // they asked for 64 kbps
        val limited = Sdp.limitSending(theirs)
        assertEquals("16000", opusParams(limited)["maxaveragebitrate"])
        assertEquals("1", opusParams(limited)["usedtx"])
        assertEquals("48000", opusParams(limited)["maxplaybackrate"])
        assertTrue(limited.contains("\r\na=ptime:40\r\n"))

        val lower = offer.replace("minptime=10;useinbandfec=1", "minptime=10;useinbandfec=1;maxaveragebitrate=12000") +
            "a=ptime:60\r\n"
        val kept = Sdp.limitSending(lower)
        assertEquals("12000", opusParams(kept)["maxaveragebitrate"])
        assertTrue("keeps their longer packets", kept.contains("a=ptime:60"))
        assertEquals(1, kept.split("\r\n").count { it.startsWith("a=ptime:") })
    }

    @Test
    fun packetLengthStaysInTheAudioSection() {
        val withData = offer + "m=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\na=mid:1\r\na=ptime:20\r\n"
        val lines = Sdp.tuneOpus(withData, lowData = true).split("\r\n")
        val app = lines.indexOfFirst { it.startsWith("m=application") }
        assertTrue(lines.subList(0, app).contains("a=ptime:40"))
        assertTrue("another section's line is left alone", lines.subList(app, lines.size).contains("a=ptime:20"))
    }

    @Test
    fun ignoresDescriptionsWithoutOpus() {
        val sdp = "v=0\r\nm=audio 9 RTP/AVP 0\r\na=rtpmap:0 PCMU/8000\r\n"
        assertEquals(sdp, Sdp.tuneOpus(sdp))
        assertEquals(sdp, Sdp.tuneOpus(sdp, lowData = true))
        assertEquals(sdp, Sdp.limitSending(sdp))
    }
}
