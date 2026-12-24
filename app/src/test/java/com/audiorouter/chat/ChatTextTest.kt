package com.audiorouter.chat

import com.audiorouter.stickers.Sticker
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

    @Test
    fun stickersInOneLine() {
        fun sticker(data: JSONObject) = ChatMessage("s", "ben", false, MsgType.STICKER, null, data, null, MsgState.RECEIVED, 0, 0)
        val way = sticker(JSONObject().put("own", "way").put("emoji", "🏍️"))
        assertEquals("🏍️ On my way", ChatText.preview(way))
        assertEquals("read aloud on a ride", "a sticker: On my way", ChatText.spoken(way))
        assertEquals("😂 Sticker", ChatText.preview(sticker(JSONObject().put("emoji", "😂"))))
        assertEquals("Sticker", ChatText.preview(sticker(JSONObject())))
        assertEquals("a sticker", ChatText.spoken(sticker(JSONObject().put("emoji", "😂"))))
        assertEquals("GIF", ChatText.preview(sticker(JSONObject().put("gif", true))))
        assertEquals("a GIF", ChatText.spoken(sticker(JSONObject().put("gif", true))))
        val plain = Sticker("ab", "/s/ab.webp", 512, 512, 0, "😂", 100)
        assertEquals("👍 OK!", ChatText.stickerForOldVersions(plain.copy(own = "ok", emoji = "👍")))
        assertEquals("😂 (A sticker. Update the app to see it.)", ChatText.stickerForOldVersions(plain))
        assertEquals("(A GIF. Update the app to see it.)", ChatText.stickerForOldVersions(plain.copy(path = "/s/ab.gif", emoji = null)))
    }
}
