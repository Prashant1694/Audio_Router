package com.audiorouter.ui

import android.app.Application
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp
import com.audiorouter.Graph
import com.audiorouter.chat.ChatMessage
import com.audiorouter.chat.MsgState
import com.audiorouter.chat.MsgType
import com.audiorouter.stickers.Findings
import com.audiorouter.stickers.FoundPack
import com.audiorouter.stickers.FoundSticker
import com.audiorouter.stickers.Sticker
import com.audiorouter.stickers.StickerFile
import com.audiorouter.stickers.StickerImport
import com.audiorouter.stickers.StickerPack
import com.audiorouter.stickers.StickerSamples
import com.audiorouter.stickers.StickerScan
import com.audiorouter.stickers.StickerStore
import com.audiorouter.stickers.Stickers
import com.audiorouter.ui.design.AuroraMood
import com.audiorouter.ui.design.GlassLevel
import com.audiorouter.ui.design.Page
import com.audiorouter.ui.design.ScreenScaffold
import com.audiorouter.ui.design.frosted
import com.audiorouter.ui.theme.Appearance
import com.audiorouter.ui.theme.AudioRouterTheme
import com.audiorouter.ui.theme.ColorChoice
import com.audiorouter.ui.theme.DarkMode
import com.audiorouter.ui.theme.avatarColor
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.size
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The sticker screens as PNG files (app/build/outputs/roborazzi). Runs only with -Pscreenshots=true. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h860dp-xhdpi")
class StickerGalleryTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var stickers: Stickers
    private lateinit var own: List<Sticker>
    private lateinit var faces: List<Sticker>

    @Before
    fun onlyWhenAsked() {
        assumeTrue("screenshots off", System.getProperty("screenshots") == "true")
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        Graph.init(app)
        stickers = Stickers(app, StickerStore(app, null), Dispatchers.Unconfined).apply { load() }
        own = stickers.book.value!!.packs.single().stickers
        faces = (0 until 21).map { stickers.keep(StickerSamples.webp(StickerSamples.face(it * 17f, it)))!! }
        // (Read beforehand: the picture is taken before a list has loaded its own.)
        runBlocking {
            for (side in listOf(512, 160)) for (s in if (side == 512) own.take(12) else own + faces) StickerThumbs.load(app.contentResolver, s.hash, Uri.fromFile(File(s.path)), side)
        }
    }

    private fun shot(name: String, width: Int = 400, height: Int = 860, content: @Composable () -> Unit) = captureRoboImage(
        filePath = "build/outputs/roborazzi/$name.png",
        roborazziComposeOptions = RoborazziComposeOptions { size(widthDp = width, heightDp = height) },
    ) { content() }

    private val ocean = Appearance(ColorChoice.OCEAN, DarkMode.LIGHT)
    private val night = Appearance(ColorChoice.OCEAN, DarkMode.DARK)

    private fun book(full: Boolean): Stickers.Book {
        val mine = StickerPack("own", "On the road", null, own, 0)
        if (!full) return Stickers.Book(emptyList(), emptyList(), listOf(mine))
        val packs = listOf(StickerPack("a", "Faces for every day", "Mia", faces.take(12), 2), StickerPack("b", "From WhatsApp", null, faces.drop(12), 1))
        return Stickers.Book(listOf(own[1], faces[3], own[4], faces[14], own[0]), listOf(own[5], faces[7]), packs + mine)
    }

    // ---------------------------------------------------------------- chat

    @Test fun chatLight() = shot("sticker_chat_light", height = 1100) { Chat(ocean) }
    @Test fun chatDark() = shot("sticker_chat_dark", height = 1100) { Chat(night) }

    @Composable
    private fun Chat(appearance: Appearance) {
        val name = "Meera Iyer"
        val now = System.currentTimeMillis()
        fun message(id: String, outgoing: Boolean, ago: Int, sticker: Sticker? = null, text: String? = null, state: Int = MsgState.READ, pending: Boolean = false) = ChatMessage(
            id = id, peer = "b", outgoing = outgoing, type = if (text != null) MsgType.TEXT else MsgType.STICKER, text = text,
            data = JSONObject().put("w", 512).put("h", 512).apply { if (pending) put("blob", "x") },
            media = sticker?.path, state = if (outgoing) state else MsgState.SEEN, createdAt = now - ago * 60_000L, sortAt = now - ago * 60_000L,
        )
        val messages = listOf(
            message("1", false, 30, own[8]),
            message("2", true, 29, own[1]),
            message("3", true, 28, text = "Reaching in 10 minutes"),
            message("4", false, 20, own[11]),
            message("5", false, 19, pending = true),
            message("6", true, 2, faces[2], state = MsgState.DELIVERED),
            message("7", true, 1, own[3], state = MsgState.FAILED),
        )
        AudioRouterTheme(appearance) {
            Page(AuroraMood.Detail.copy(tint = avatarColor(name))) {
                ScreenScaffold(
                    topBar = { ChatTopBar(Samples.meera, name, onBack = {}, onOpenContact = {}, onCall = {}, callEnabled = true) {} },
                    bottomBar = { Composer(peer = "b", enabled = true, inCall = false) },
                ) { padding -> MessageList(messages, name, padding, rememberLazyListState(), onOpen = {}, onCallBack = {}) }
            }
        }
    }

    // ---------------------------------------------------------------- panel

    @Test fun panelFirst() = shot("sticker_panel_first", height = 420) { Panel(ocean, book(false)) }
    @Test fun panelLight() = shot("sticker_panel_light", height = 420) { Panel(ocean, book(true)) }
    @Test fun panelDark() = shot("sticker_panel_dark", height = 420) { Panel(night, book(true)) }

    @Composable
    private fun Panel(appearance: Appearance, book: Stickers.Book) = AudioRouterTheme(appearance) {
        Page(AuroraMood.Detail) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f))
                Box(Modifier.fillMaxWidth().height(360.dp).frosted(RectangleShape, GlassLevel.Bar, edge = false), contentAlignment = Alignment.BottomCenter) {
                    StickerPanel(book, onSend = {}, onAdd = {}, actions = NoActions, modifier = Modifier.fillMaxSize())
                }
            }
        }
    }

    private object NoActions : StickerActions {
        override fun like(sticker: Sticker, on: Boolean) = Unit
        override fun forgetUse(sticker: Sticker) = Unit
        override fun removeFromPack(pack: String, sticker: Sticker) = Unit
    }

    // ---------------------------------------------------------------- packs and getting more

    @Test fun packsLight() = shot("sticker_packs_light", height = 1240) { Packs(ocean, book(true)) }
    @Test fun packsDark() = shot("sticker_packs_dark", height = 1240) { Packs(night, book(true)) }
    @Test fun looking() = shot("sticker_looking") { Packs(ocean, book(false), StickerImport.Step.Looking(340, 1210)) }

    @Composable
    private fun Packs(appearance: Appearance, book: Stickers.Book, step: StickerImport.Step = StickerImport.Step.Start) = AudioRouterTheme(appearance) {
        Page(AuroraMood.Detail) {
            StickersContent(book, step, listOf(StickerScan.WhatsApp.NORMAL), null, {}, {}, {}, {}, {}, { _, _ -> }, {})
        }
    }

    @Test fun chooserLight() = shot("sticker_choose_light") { Chooser(ocean) }
    @Test fun chooserDark() = shot("sticker_choose_dark") { Chooser(night) }

    @Composable
    private fun Chooser(appearance: Appearance) = AudioRouterTheme(appearance) {
        fun found(s: Sticker, here: Boolean = false) = FoundSticker(s.hash, Uri.fromFile(File(s.path)), StickerFile(StickerFile.Format.WEBP, 512, 512, 0, null), 20_000, 0, here)
        Page(AuroraMood.Detail) {
            StickerChooser(
                Findings(
                    listOf(
                        FoundPack("a", "Faces for every day", "Mia", faces.take(11).map { found(it) }),
                        FoundPack("b", "Helmet talk", null, own.take(5).mapIndexed { i, s -> found(s, here = i < 2) }),
                        FoundPack("c", "From WhatsApp", null, faces.drop(11).map { found(it) }, loose = true),
                    ),
                    unusable = 3,
                ),
                onBack = {},
                onAdd = {},
            )
        }
    }
}
