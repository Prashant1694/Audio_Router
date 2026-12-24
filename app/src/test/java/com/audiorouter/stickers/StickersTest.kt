package com.audiorouter.stickers

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import com.audiorouter.chat.Chats
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Reading sticker files, keeping packs, and bringing them over from WhatsApp's folder and pack files. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class StickersTest {
    private val app = RuntimeEnvironment.getApplication()
    private val stickers = Stickers(app, StickerStore(app, null), Dispatchers.Unconfined)
    private val room = File(app.cacheDir, "in").apply { mkdirs() }

    @After
    fun close() = stickers.store.close()

    private val plain = StickerSamples.webp(StickerSamples.face(40f))

    /** Files the phone would hand out for the picked uris. */
    private fun offer(name: String, bytes: ByteArray): Uri {
        val uri = Uri.parse("content://documents/$name")
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(bytes) }
        return uri
    }

    // ---------------------------------------------------------------- files

    @Test
    fun readsAStickersSizeAndPack() {
        val still = StickerFile.read(plain)!!
        assertEquals(StickerFile.Format.WEBP to (512 to 512), still.format to (still.width to still.height))
        assertFalse(still.moving)
        assertNull(still.tag)
        val tag = StickerFile.read(StickerSamples.tagged(plain, "Cat  moods", "Mia", "😺", "😹"))!!.tag!!
        assertEquals(PackTag("id of Cat  moods".replace("  ", " "), "Cat moods", "Mia", listOf("😺", "😹")), tag)
        // One without losses, which is stored in another way.
        val exact = ByteArrayOutputStream().also { Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 100, it) }.toByteArray()
        assertEquals(300 to 200, StickerFile.read(exact)!!.let { it.width to it.height })
        // Opaque ones have no extra part in front.
        val opaque = ByteArrayOutputStream().also { Bitmap.createBitmap(120, 90, Bitmap.Config.RGB_565).compress(Bitmap.CompressFormat.WEBP_LOSSY, 80, it) }.toByteArray()
        assertEquals(120 to 90, StickerFile.read(opaque)!!.let { it.width to it.height })
        val png = ByteArrayOutputStream().also { Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        assertEquals(StickerFile.Format.PNG to (64 to 48), StickerFile.read(png)!!.let { it.format to (it.width to it.height) })
    }

    @Test
    fun oddFilesAreNoStickers() {
        assertNull(StickerFile.read(ByteArray(0)))
        assertNull(StickerFile.read("RIFF".toByteArray()))
        assertNull(StickerFile.read("RIFF0000WEBP".toByteArray()))
        assertNull(StickerFile.read("RIFF0000WEBPVP8X".toByteArray() + ByteArray(4) { -1 }))
        assertNull(StickerFile.read("PK and more".toByteArray()))
        // Cut off anywhere: never a crash, and what's left of the note doesn't count.
        val whole = StickerSamples.tagged(plain, "Cats", null)
        for (n in 0 until whole.size step 97) StickerFile.read(whole.copyOf(n))
        assertNull(StickerFile.read(whole.copyOf(whole.size - 20))?.tag)
        val gif = "GIF89a".toByteArray() + ByteArray(40)
        for (n in 0..gif.size) StickerFile.read(gif.copyOf(n))
    }

    @Test
    fun movingPictures() {
        val moving = MovingWebP.write(listOf(0f, 120f, 240f).map { StickerSamples.face(it) }, 90, 60)
        assertEquals(270, StickerFile.read(moving)!!.loopMs)
        // Two frames of a 2 × 1 GIF, 0.2 s and "as fast as possible" (which players show for 0.1 s).
        val gif = "GIF89a".toByteArray() + byteArrayOf(2, 0, 1, 0, 0x80.toByte(), 0, 0) + ByteArray(6) +
            byteArrayOf(0x21, 0xF9.toByte(), 4, 0, 20, 0, 0, 0) + byteArrayOf(0x2C, 0, 0, 0, 0, 2, 0, 1, 0, 0, 2, 2, 0x44, 1, 0) +
            byteArrayOf(0x21, 0xF9.toByte(), 4, 0, 0, 0, 0, 0) + byteArrayOf(0x2C, 0, 0, 0, 0, 2, 0, 1, 0, 0, 2, 2, 0x44, 1, 0) + byteArrayOf(0x3B)
        val about = StickerFile.read(gif)!!
        assertEquals(StickerFile.Format.GIF to (2 to 1), about.format to (about.width to about.height))
        assertEquals(300, about.loopMs)
    }

    // ---------------------------------------------------------------- the app's own

    @Test
    fun theAppsOwnPackIsAllThere() = runBlocking<Unit> {
        stickers.load()
        val pack = stickers.book.value!!.packs.single()
        assertEquals(OwnStickers.all.map { it.name }, pack.stickers.map { it.own })
        assertTrue(stickers.book.value!!.added.isEmpty())
        assertTrue("${pack.bytes} bytes", pack.bytes < 800_000)
        for (s in pack.stickers) {
            assertTrue("${s.own}: ${s.bytes}", s.bytes < 90_000)
            assertEquals(400 to 400, s.width to s.height)
            assertNotNull(OwnStickers.words(s.own!!))
            assertTrue(File(s.path).exists())
            val picture = BitmapFactory.decodeFile(s.path)!!
            val edge = (0 until 400).flatMap { i -> listOf(i to 0, i to 399, 0 to i, 399 to i) }
            assertFalse("${s.own} is cut off", edge.any { (x, y) -> Color.alpha(picture.getPixel(x, y)) > 100 })
        }
        assertTrue(pack.stickers.count { it.moving } >= 12)
        assertEquals(OwnStickers.all.size, app.assets.list("stickers")!!.size)
    }

    @Test
    fun ownStickersByName() {
        val hello = stickers.own("hello")!!
        assertEquals("hello", hello.own)
        assertTrue(File(hello.path).exists())
        assertNull("one of a newer version", stickers.own("from the future"))
        assertNull(stickers.own("../../secret"))
        // Its file got lost: made again.
        File(hello.path).delete()
        assertTrue(File(stickers.own("hello")!!.path).exists())
    }

    // ---------------------------------------------------------------- keeping

    @Test
    fun theSamePictureIsKeptOnce() {
        val a = stickers.keep(plain)!!
        val b = stickers.keep(plain.copyOf())!!
        assertEquals(a, b)
        assertArrayEquals(plain, File(a.path).readBytes())
        assertEquals(a.path, stickers.find(a.hash)!!.path)
        assertNull(stickers.find("../" + a.hash))
        assertNull(stickers.find(""))
        assertNull("too big to send", stickers.keep(plain + ByteArray(Stickers.MAX_BYTES)))
        assertNull(stickers.keep("not a picture".toByteArray()))
    }

    @Test
    fun usedLikedAndTidiedUp() = runBlocking<Unit> {
        fun sticker(n: Int) = stickers.keep(StickerSamples.webp(StickerSamples.face(n * 12f)))!!
        val used = sticker(1)
        val liked = sticker(2)
        val inAChat = sticker(3)
        val leftOver = sticker(4)
        stickers.used(used)
        stickers.like(liked, true)
        val book = stickers.book.value!!
        assertEquals(listOf(used), book.recent)
        assertEquals(listOf(liked), book.liked)
        assertTrue(stickers.likes(liked.hash))
        stickers.tidy(inChats = setOf(inAChat.path), now = System.currentTimeMillis() + 2 * 60 * 60_000L)
        assertTrue(File(used.path).exists() && File(liked.path).exists() && File(inAChat.path).exists())
        assertFalse("nobody needs it", File(leftOver.path).exists())
        assertEquals("the app's own stay", OwnStickers.all.size, stickers.book.value!!.packs.single().stickers.count { File(it.path).exists() })
        stickers.like(liked, false)
        stickers.forgetUse(used)
        assertTrue(stickers.book.value!!.let { it.recent.isEmpty() && it.liked.isEmpty() })
        // The one that stood in a chat: known again from its file.
        assertEquals(inAChat, stickers.about(File(inAChat.path), null))
        stickers.wipe()
        assertNull(stickers.book.value)
        assertTrue(stickers.folder.listFiles()!!.isEmpty())
    }

    @Test
    fun onlyTheLastUsedOnesStayAtHand() {
        val all = (0..Stickers.RECENT).map { n -> Sticker("%032x".format(n), "/s/$n", 512, 512, 0, null, 10) }
        all.forEachIndexed { i, s ->
            stickers.store.put(s)
            stickers.store.used(s.hash, 1000L + i)
        }
        val needed = stickers.store.prune(Stickers.RECENT)
        assertEquals(Stickers.RECENT, needed.size)
        assertFalse("the first one makes room", all.first().path in needed)
        assertEquals(all.last(), stickers.store.recent(Stickers.RECENT).first())
    }

    // ---------------------------------------------------------------- from WhatsApp

    private fun found(n: Int, pack: String?, by: String? = null, at: Long = n.toLong(), here: Boolean = false) = FoundSticker(
        "%032x".format(n), Uri.parse("content://s/$n"), StickerFile(StickerFile.Format.WEBP, 512, 512, 0, pack?.let { PackTag(null, it, by, emptyList()) }), 1000, at, here,
    )

    @Test
    fun sortedIntoPacks() {
        val all = (1..4).map { found(it, "Cats", "Mia") } + (5..10).map { found(it, "Dogs") } + found(11, "CATS", "mia") +
            found(12, "One of many") + found(13, null) + found(13, null)
        val packs = StickerScan.sorted(all)
        assertEquals(listOf("Dogs" to 6, "Cats" to 5, "From WhatsApp" to 2), packs.map { it.title to it.stickers.size })
        assertEquals(listOf(false, false, true), packs.map { it.loose })
        assertEquals("the same pack another day", packs[1].id, StickerScan.packId("cats", "MIA"))
        assertTrue(StickerScan.sorted(emptyList()).isEmpty())
    }

    @Test
    fun straightToTheStickers() {
        fun way(vararg names: String) = names.withIndex().all { (depth, name) -> StickerScan.worthOpening(name, depth) }
        assertTrue("the whole folder opened", way("com.whatsapp", "WhatsApp", "Media", "WhatsApp Stickers"))
        assertTrue(way("Media", "WhatsApp Business Stickers"))
        assertTrue(way("WhatsApp", "Media", "WhatsApp Backup Excluded Stickers"))
        assertTrue(way("Backups", "Stickers"))
        assertFalse("thousands of photos", way("Media", "WhatsApp Images"))
        assertFalse(way("WhatsApp Video"))
        assertFalse(way("Media", "WallPaper"))
        assertFalse(way(".trash"))
    }

    @Test
    fun bringsThemHere() = runBlocking<Unit> {
        val files = (0 until 6).map { n -> StickerSamples.tagged(StickerSamples.webp(StickerSamples.face(n * 40f)), if (n < 4) "Faces" else "Solo $n", "Mia", "🙂") }
        val entries = files.mapIndexed { n, bytes -> StickerScan.Entry(offer("STK-$n.webp", bytes), "STK-$n.webp", bytes.size.toLong(), n.toLong()) } +
            StickerScan.Entry(offer("new.was", "PK lottie".toByteArray()), "new.was", 9, 0) +
            StickerScan.Entry(Uri.parse("content://documents/gone"), "gone.webp", 9, 0)
        val seen = mutableListOf<Int>()
        val findings = StickerScan.read(entries, stickers.packed(), room, { app.contentResolver.openInputStream(it) }) { synchronized(seen) { seen += it } }
        assertEquals(8, seen.max())
        assertEquals(2, findings.unusable)
        assertEquals(listOf("Faces" to 4, "From WhatsApp" to 2), findings.packs.map { it.title to it.stickers.size })
        // Three of the pack, and all that belong to none.
        val chosen = listOf(findings.packs[0].let { it.copy(stickers = it.stickers.take(3)) }, findings.packs[1])
        assertEquals(5, stickers.add(chosen))
        val packs = stickers.book.value!!.added
        assertEquals(listOf("Faces" to 3, "From WhatsApp" to 2), packs.map { it.name to it.stickers.size })
        assertEquals("🙂", packs[0].stickers[0].emoji)
        assertArrayEquals(files[0], File(packs[0].stickers[0].path).readBytes())
        // Another day: those are marked, and the rest goes to the same pack.
        val again = StickerScan.read(entries, stickers.packed(), room, { app.contentResolver.openInputStream(it) })
        assertEquals(1, again.packs.flatMap { it.stickers }.count { !it.here })
        assertEquals(1, stickers.add(again.packs.take(1)))
        assertEquals(4, stickers.book.value!!.added.first { it.name == "Faces" }.stickers.size)
        // Gone from the pack, then the pack itself: the app's own stay.
        stickers.removeFromPack(packs[1].id, packs[1].stickers[0])
        stickers.removeFromPack(packs[1].id, packs[1].stickers[1])
        assertEquals(listOf("Faces"), stickers.book.value!!.added.map { it.name })
        stickers.renamePack(packs[0].id, "  Mine  ")
        assertEquals("Mine", stickers.book.value!!.added.single().name)
        stickers.deletePack(packs[0].id)
        assertEquals(listOf(OwnStickers.PACK), stickers.book.value!!.packs.map { it.id })
    }

    @Test
    fun theFolderStaysOpenForNextTime() = runBlocking<Unit> {
        val folder = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AWhatsApp%2FMedia%2FWhatsApp%20Stickers")
        val video = Uri.parse("content://com.android.providers.media.documents/document/video%3A12")
        fun open() = app.contentResolver.persistedUriPermissions.map { it.uri }
        val import = StickerImport(app, stickers, CoroutineScope(Dispatchers.Unconfined))
        assertNull(import.openedBefore())
        import.folder(folder)
        assertEquals(folder, import.openedBefore())
        app.contentResolver.takePersistableUriPermission(video, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals(setOf(folder, video), open().toSet())
        // At each start, videos that were sent are given back. The stickers' folder isn't one.
        val chats = Chats(app)
        chats.videos.tidy()
        chats.db.close()
        assertEquals(listOf(folder), open())
        // Signed out: that ends too.
        stickers.wipe()
        assertTrue(open().isEmpty())
        assertNull(import.openedBefore())
    }

    // ---------------------------------------------------------------- from the keyboard

    @Test
    fun stickersAndPicturesFromTheKeyboard() {
        val chats = Chats(app)
        fun choose(name: String, bytes: ByteArray) = chats.fromKeyboard(offer(name, bytes), stickers)
        fun sticker(name: String, bytes: ByteArray) = (choose(name, bytes) as Chats.Chosen.OfStickers).sticker
        assertEquals("as it is", StickerFile.hash(plain), sticker("face.webp", plain).hash)
        val moving = MovingWebP.write(listOf(0f, 120f).map { StickerSamples.face(it) }, 90, 60)
        assertTrue(sticker("moving.webp", moving).moving)
        // A big cut-out one is made smaller.
        val big = ByteArrayOutputStream().also { Bitmap.createScaledBitmap(StickerSamples.face(10f), 1400, 1400, true).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        assertEquals(512 to 512, sticker("big.png", big).let { it.width to it.height })
        assertFalse(sticker("small.png", png(200, Color.RED)).gif)
        // Whole pictures: you're asked first.
        val screenshot = ByteArrayOutputStream().also { Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        assertArrayEquals(screenshot, (choose("shot.png", screenshot) as Chats.Chosen.Picture).copy.readBytes())
        val photo = ByteArrayOutputStream().also { Bitmap.createBitmap(300, 200, Bitmap.Config.RGB_565).compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
        assertTrue(choose("photo.jpg", photo) is Chats.Chosen.Picture)
        // Moving ones can't be made smaller here.
        val long = MovingWebP.write(listOf(0f, 120f).map { StickerSamples.face(it) }, 90, 60).let { it + "JUNK".toByteArray() + byteArrayOf(0, 0, 0x18, 0) + ByteArray(0x180000) }
        val size = long.size - 8
        for (i in 0..3) long[4 + i] = (size ushr (8 * i)).toByte()
        assertTrue(choose("long.webp", long) is Chats.Chosen.Problem)
        chats.db.close()
    }

    // ---------------------------------------------------------------- files picked one by one

    private fun zip(vararg files: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> for ((name, bytes) in files) { z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() } }
    }.toByteArray()

    private fun png(side: Int, colour: Int) = ByteArrayOutputStream().also { out ->
        Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }.compress(Bitmap.CompressFormat.PNG, 100, out)
    }.toByteArray()

    @Test
    fun aStickerPackFile() = runBlocking<Unit> {
        val pack = zip(
            "title.txt" to "Road trip\n".toByteArray(), "author.txt" to "Mia".toByteArray(), "tray.png" to png(96, Color.RED),
            "stickers/1.webp" to plain, "stickers/2.webp" to StickerSamples.webp(StickerSamples.face(90f)), "readme.html" to ByteArray(50),
        )
        val photo = ByteArrayOutputStream().also { Bitmap.createBitmap(1600, 900, Bitmap.Config.RGB_565).compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
        val files = listOf(offer("trip.wastickers", pack), offer("photo.jpg", photo), offer("notes.txt", "hello".toByteArray()), offer("broken.zip", pack.copyOf(60)))
        val findings = StickerScan.open(files, room, stickers, app.contentResolver, emptySet())
        assertEquals(listOf(Triple("Road trip", "Mia", 2), Triple("My stickers", null, 1)), findings.packs.map { Triple(it.title, it.by, it.stickers.size) })
        assertEquals(2, findings.unusable)
        val fromPhoto = findings.packs[1].stickers.single()
        assertEquals(512 to 288, fromPhoto.about.width to fromPhoto.about.height)
        assertEquals(3, stickers.add(findings.packs))
        assertEquals(setOf("Road trip", "My stickers"), stickers.book.value!!.added.map { it.name }.toSet())
    }

    @Test
    fun aZipWithoutStickers() {
        assertNull(StickerScan.unzip(zip("a.txt" to "hi".toByteArray(), "b.webp" to "no picture".toByteArray()).inputStream(), room, emptySet()))
        // The picture of the pack itself, whatever its size.
        val three = (1..3).map { n -> "$n.webp" to StickerSamples.webp(StickerSamples.face(n * 50f)) }.toTypedArray()
        assertEquals(3, StickerScan.unzip(zip("tray_icon.png" to png(512, Color.RED), *three).inputStream(), room, emptySet())!!.stickers.size)
        assertEquals(3, StickerScan.unzip(zip(*three, "7f3a.png" to png(256, Color.RED)).inputStream(), room, emptySet())!!.stickers.size)
        assertEquals("a pack of PNGs", 2, StickerScan.unzip(zip("1.png" to png(256, Color.RED), "2.png" to png(256, Color.BLUE)).inputStream(), room, emptySet())!!.stickers.size)
        // Without a title: the name in the stickers themselves.
        val tagged = StickerSamples.tagged(plain, "Cats", "Mia")
        val pack = StickerScan.unzip(zip("1.webp" to tagged).inputStream(), room, emptySet())!!
        assertEquals("Cats" to "Mia", pack.title to pack.by)
    }
}
