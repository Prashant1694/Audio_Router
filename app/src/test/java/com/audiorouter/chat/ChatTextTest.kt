package com.audiorouter.chat

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatTextTest {
    private fun video(ms: Long) = ChatMessage("v", "ben", false, MsgType.VIDEO, null, JSONObject().put("dur", ms), null, MsgState.RECEIVED, 0, 0)

    @Test
    fun somethingVeryShortIsStillASecondLong() {
        assertEquals("0:01", ChatText.length(1))
        assertEquals("0:01", ChatText.length(999))
        assertEquals("0:01", ChatText.length(1_999))
        assertEquals("3:00", ChatText.length(180_500))
        assertEquals("1:02:03", ChatText.length(3_723_000))
        assertEquals("nothing is known", "0:00", ChatText.length(0))
        // Where it is while playing does start at nothing.
        assertEquals("0:00", ChatText.duration(400))
    }

    @Test
    fun aVideoInOneLine() {
        assertEquals("🎥 Video (0:01)", ChatText.preview(video(600)))
        assertEquals("🎥 Video (1:05)", ChatText.preview(video(65_000)))
        assertEquals("a video", ChatText.spoken(video(600)))
    }
}
