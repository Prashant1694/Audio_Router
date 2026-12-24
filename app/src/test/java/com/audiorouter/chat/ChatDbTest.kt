package com.audiorouter.chat

import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Videos in the phone's chat history and in the queue of things to send. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChatDbTest {
    private val db = ChatDb(RuntimeEnvironment.getApplication())

    @After
    fun close() = db.close()

    private fun message(
        id: String,
        type: MsgType = MsgType.VIDEO,
        outgoing: Boolean = false,
        text: String? = null,
        data: JSONObject = JSONObject(),
        media: String? = null,
        at: Long = 1_000,
    ) = ChatMessage(id, "ben", outgoing, type, text, data, media, if (outgoing) MsgState.PENDING else MsgState.RECEIVED, at, at)

    private fun videoData() = JSONObject()
        .put("parts", JSONArray(listOf("p1", "p2"))).put("fk", "key").put("dur", 8_000).put("w", 1280).put("h", 720).put("size", 2_000_000)

    private fun waiting(id: String, kind: String) = OutboxItem(id, "ben", kind, JSONObject(), null, null, 0)

    @Test
    fun messagesDontWaitBehindAVideo() {
        db.queue(waiting("v1", Chats.KIND_VIDEO))
        db.queue(waiting("v2", Chats.KIND_VIDEO))
        db.queue(waiting("m1", Chats.KIND_MSG))
        db.queue(waiting("r1", Chats.KIND_RCPT))
        assertEquals("m1", db.nextOutbox()?.id)
        assertEquals("v1", db.nextVideo()?.id)
        db.removeOutbox("m1")
        assertEquals("r1", db.nextOutbox()?.id)
        db.removeOutbox("r1")
        assertNull(db.nextOutbox())
        // Uploaded: from here on the video is a message like any other.
        db.queue(waiting("v1", Chats.KIND_MSG))
        assertEquals("v1", db.nextOutbox()?.id)
        assertEquals("v2", db.nextVideo()?.id)
    }

    @Test
    fun everyUploadedPieceStartsTheCountOfTriesAgain() {
        db.queue(waiting("v1", Chats.KIND_VIDEO))
        repeat(3) { db.bumpOutbox("v1") }
        assertEquals(3, db.nextVideo()?.tries)
        db.saveUploaded("v1", JSONObject().put("size", 5).put("parts", JSONArray(listOf("p1"))))
        val item = db.nextVideo()!!
        assertEquals(0, item.tries)
        assertEquals("p1", item.blob!!.getJSONArray("parts").getString(0))
    }

    @Test
    fun onlyVideosThatArentHereYetAreCollected() {
        db.insertMessage(message("newer", data = videoData(), at = 3_000))
        db.insertMessage(message("older", data = videoData(), at = 2_000))
        db.insertMessage(message("here", data = JSONObject().put("dur", 8_000), media = "/files/here.mp4"))
        db.insertMessage(message("mine", outgoing = true, data = JSONObject().put("src", "content://media/7")))
        db.insertMessage(message("lost", data = JSONObject().put("dur", 8_000)))
        db.insertMessage(message("photo", type = MsgType.PHOTO, data = JSONObject().put("blob", "b1")))
        assertEquals(listOf("older", "newer"), db.pendingVideos().map { it.id })
        assertEquals(listOf("photo"), db.pendingMedia().map { it.id })
        assertEquals(setOf("content://media/7"), db.videoSources())
    }

    @Test
    fun twoChangesAtAboutTheSameTimeBothCount() {
        db.insertMessage(message("v", data = videoData()))
        db.editData("v") { put("got", 1) }
        db.editData("v") { put("want", true) }
        db.editData("v", media = "/files/v.mp4") { remove("parts") }
        val m = db.message("v")!!
        assertEquals(1, m.data.getInt("got"))
        assertTrue(m.data.getBoolean("want"))
        assertEquals("/files/v.mp4", m.media)
        assertFalse(m.mediaPending)
        db.editData("deleted meanwhile") { put("got", 1) } // (nothing happens)
    }

    /** Version 0.5.1 kept what it couldn't show under a note; after the update the video shows up. */
    @Test
    fun videosFromBeforeTheUpdateShowUp() {
        val note = "(A kind of message this version of Audio Router can't show. Update the app to see it.)"
        db.insertMessage(message("video", MsgType.TEXT, text = note, data = videoData()))
        db.insertMessage(message("other", MsgType.TEXT, text = note, data = JSONObject().put("dur", 8_000)))
        db.insertMessage(message("words", MsgType.TEXT, text = """I wrote "parts", "fk" and "dur"."""))
        db.insertMessage(message("photo", MsgType.PHOTO, data = JSONObject().put("blob", "b1").put("fk", "key")))
        assertTrue(db.adoptVideos())
        val video = db.message("video")!!
        assertEquals(MsgType.VIDEO, video.type)
        assertNull(video.text)
        assertEquals(8_000, video.durationMs)
        assertEquals(listOf("video"), db.pendingVideos().map { it.id })
        assertEquals(note, db.message("other")!!.text)
        assertEquals(MsgType.TEXT, db.message("words")!!.type)
        assertEquals(MsgType.PHOTO, db.message("photo")!!.type)
        assertFalse("only once", db.adoptVideos())
    }

    @Test
    fun aStickerFromBeforeTheUpdateBecomesOne() {
        // How a version without stickers kept one: as a text, with everything it came with.
        val data = JSONObject().put("t", "sticker").put("w", 512).put("h", 512).put("hash", "ab")
        db.insertMessage(message("s1", MsgType.TEXT, text = "(A sticker.)", data = data, media = "/chat/s1.bin"))
        db.insertMessage(message("m1", MsgType.TEXT, text = "Look at \"t\":\"sticker\""))
        db.insertMessage(message("mine", MsgType.TEXT, outgoing = true, text = "Hi", data = data))
        assertEquals(listOf("s1"), db.keptAsText(MsgType.STICKER).map { it.id })
        db.adopt("s1", MsgType.STICKER, data.apply { remove("t") }, "/stickers/ab.webp")
        val m = db.message("s1")!!
        assertEquals(MsgType.STICKER, m.type)
        assertNull(m.text)
        assertEquals("/stickers/ab.webp", m.media)
        assertTrue(db.keptAsText(MsgType.STICKER).isEmpty())
        assertTrue("its file is in use", "/stickers/ab.webp" in db.mediaFiles())
    }
}
