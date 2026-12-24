package com.audiorouter.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.provider.Settings
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.audiorouter.Graph
import com.audiorouter.R
import com.audiorouter.chat.ChatMessage
import com.audiorouter.chat.MsgState
import com.audiorouter.chat.MsgType
import com.audiorouter.data.LiveFollower
import com.audiorouter.live.LiveOffer
import com.audiorouter.live.Sharing
import com.audiorouter.ride.Locator
import com.audiorouter.ride.RideState
import com.audiorouter.ride.track.RideEvent
import com.audiorouter.ride.track.RideLine
import com.audiorouter.ride.track.RideRecord
import com.audiorouter.ride.track.RideReport
import com.audiorouter.ride.track.RideStats
import com.audiorouter.ride.track.RideSummary
import com.audiorouter.ride.track.TestRide
import com.audiorouter.ride.track.TrackCodec
import com.audiorouter.ride.track.TrackPoint
import com.audiorouter.ui.design.AuroraMood
import com.audiorouter.ui.design.GlassButton
import com.audiorouter.ui.design.HeroButton
import com.audiorouter.ui.design.Page
import com.audiorouter.ui.design.ScreenScaffold
import com.audiorouter.ui.theme.Appearance
import com.audiorouter.ui.theme.AudioRouterTheme
import com.audiorouter.ui.theme.CallGreen
import com.audiorouter.ui.theme.CallTheme
import com.audiorouter.ui.theme.ColorChoice
import com.audiorouter.ui.theme.DarkMode
import com.audiorouter.ui.theme.HangUpRed
import com.audiorouter.ui.theme.avatarColor
import com.audiorouter.world.BikeModel
import com.audiorouter.world.CameraRig
import com.audiorouter.world.Lamp
import com.audiorouter.world.SoftRender
import com.audiorouter.world.WorldInfo
import com.audiorouter.world.v
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.size
import java.io.File
import java.util.TimeZone
import org.json.JSONObject
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The ride screens as PNG files (app/build/outputs/roborazzi), to look at on the computer. The 3D
 * map needs a graphics chip, so a picture stands in for it: one from build/map-pictures if it's
 * there, else plain colours. Runs only with -Pscreenshots=true.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h860dp-xhdpi")
class RideGalleryTest {
    private val zone = TimeZone.getDefault()

    @Before
    fun onlyWhenAsked() {
        assumeTrue("screenshots off", System.getProperty("screenshots") == "true")
        val app = RuntimeEnvironment.getApplication()
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
        Graph.init(app)
    }

    @After
    fun back() = TimeZone.setDefault(zone)

    private fun shot(name: String, width: Int = 400, height: Int = 860, map: String? = null, content: @Composable () -> Unit) {
        val picture = map?.let(::picture)
        captureRoboImage(
            filePath = "build/outputs/roborazzi/$name.png",
            roborazziComposeOptions = RoborazziComposeOptions { size(widthDp = width, heightDp = height) },
        ) { CompositionLocalProvider(LocalMapPicture provides picture) { content() } }
    }

    private fun picture(name: String): ImageBitmap = bitmap(name).asImageBitmap()

    private fun bitmap(name: String): Bitmap =
        BitmapFactory.decodeFile("build/map-pictures/$name.png") ?: Bitmap.createBitmap(800, 1720, Bitmap.Config.ARGB_8888).also { b ->
            Canvas(b).drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 0f, 1720f, 0xFF9CC2E8.toInt(), 0xFF8D8A70.toInt(), Shader.TileMode.CLAMP) })
        }

    private val ocean = Appearance(ColorChoice.OCEAN, DarkMode.LIGHT)
    private val night = Appearance(ColorChoice.OCEAN, DarkMode.DARK)

    // ---------------------------------------------------------------- live

    private fun map(speed: Float, road: String?, place: String?, mode: CameraRig.Mode = CameraRig.Mode.RIDE, away: Boolean = false) =
        WorldMapState(mode).apply { take(WorldInfo(speedMps = speed, road = road, place = place, heading = 318f, away = away)) }

    private val last = TrackPoint(System.currentTimeMillis(), 48.87391, 2.29506, 61f, 13.9f, 318f, 4f)
    private val numbers = RideNumbers(distanceM = 18_430.0, elapsedMs = 2_538_000, movingMs = 2_214_000, topMps = 21.7, startedAt = 1_798_167_120_000, last = last)

    private fun line(points: List<TrackPoint> = listOf(last)) = RideLine().apply { append(points) }

    @Composable
    private fun Mine(open: Boolean, map: WorldMapState, notice: String? = null, status: String = "Meera Iyer and Aarav Sharma are watching") = CallTheme(appearance = ocean) {
        LiveContent(
            map = map,
            riders = listOf(MapRider(ME, "Asha Menon", line(), avatarColor("Asha Menon"))),
            focus = ME,
            header = { LiveTitle("Asha Menon", "Your ride", status, live = true, dot = HangUpRed) },
            numbers = numbers,
            onBack = {},
            notice = notice,
            actions = {
                GlassButton("2 watching", onClick = {}, icon = R.drawable.ic_visibility, modifier = Modifier.weight(1f))
                GlassButton("End ride", onClick = {}, icon = R.drawable.ic_stop, color = androidx.compose.ui.graphics.Color(0xFFFF8A8A), modifier = Modifier.weight(1f))
            },
            startOpen = open,
        )
    }

    @Test
    fun live() = shot("live_me", map = "live-me") { Mine(open = false, map(13.9f, "Avenue Carnot", "Ternes, Paris")) }

    @Test
    fun liveOpen() = shot("live_open", map = "live-me") { Mine(open = true, map(13.9f, "Avenue Carnot", "Ternes, Paris", away = true)) }

    @Test
    fun liveWaiting() = shot("live_waiting", map = "live-me") {
        Mine(open = false, map(0f, null, null), notice = "Waiting for the first position. It's quicker under the open sky.", status = "Waiting for GPS…")
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun liveWide() = shot("live_wide", width = 860, height = 400, map = "live-wide") { Mine(open = false, map(13.9f, "Amer Road", "Ramganj, Jaipur")) }

    @Test
    fun liveFriend() = shot("live_friend", map = "live-night") {
        CallTheme(seed = avatarColor("Aarav Sharma"), appearance = night) {
            LiveContent(
                map = map(13.3f, "Place Charles de Gaulle", "Chaillot, Paris"),
                riders = listOf(MapRider("a", "Aarav Sharma", line(), avatarColor("Aarav Sharma"))),
                focus = "a",
                header = { LiveTitle("Aarav Sharma", "Aarav Sharma-Krishnamurthy", "No signal, last seen 3 min ago", live = false, dot = HangUpRed) },
                numbers = numbers,
                battery = 74,
                onBack = {},
                actions = {
                    GlassButton("Call", onClick = {}, icon = R.drawable.ic_call, color = CallGreen, modifier = Modifier.weight(1f))
                    GlassButton("Message", onClick = {}, icon = R.drawable.ic_chat, modifier = Modifier.weight(1f))
                },
            )
        }
    }

    @Test
    fun liveGroup() = shot("live_group", map = "live-me") {
        CallTheme(appearance = ocean) {
            val riders = listOf(ME to "Asha Menon", "a" to "Aarav Sharma", "b" to "Meera Iyer", "c" to "Kabir Rao").map { (id, name) -> MapRider(id, name, line(), avatarColor(name)) }
            LiveContent(
                map = map(13.9f, "Avenue Carnot", "Ternes, Paris"),
                riders = riders,
                focus = "a",
                header = { LiveTitle("Aarav Sharma", "Sunday ride", "With 3 others", live = true, dot = HangUpRed) },
                numbers = numbers,
                onBack = {},
                people = { riders.forEachIndexed { i, r -> RiderChip(r, selected = i == 1, detail = if (i == 0) "You" else "${i * 340} m") {} } },
                actions = null,
            )
        }
    }

    // ---------------------------------------------------------------- the report

    private val points: List<TrackPoint> by lazy {
        val file = File("build/map-pictures/jaipur-long.trk")
        if (file.isFile) TrackCodec.decode(file.readBytes()) else TestRide.town().recorded()
    }
    private val stats by lazy { RideStats.of(points, barometer = true) }
    private val ride by lazy { record("r9", points.first().t, stats, "Ramganj", "Ramganj") }
    private val report by lazy {
        val t = stats.startedAt
        RideReport(
            ride,
            stats,
            listOf(
                RideEvent(t + 60_000, RideEvent.Kind.WATCHED, "Meera Iyer"),
                RideEvent(t + 14 * 60_000, RideEvent.Kind.MESSAGE, "Aarav Sharma"),
                RideEvent(t + 15 * 60_000, RideEvent.Kind.MESSAGE, "Aarav Sharma"),
                RideEvent(t + 16 * 60_000, RideEvent.Kind.REPLY, "Aarav Sharma"),
                RideEvent(t + 37 * 60_000, RideEvent.Kind.CALL, "Meera Iyer"),
            ),
        )
    }

    private fun record(id: String, at: Long, stats: RideStats, from: String?, to: String?, name: String? = null) =
        RideRecord(id, at, at + stats.totalMs, name, RideSummary.of(stats).copy(from = from, to = to), barometer = true, seaLevel = true)

    private val rides by lazy {
        val town = RideStats.of(TestRide.town().recorded())
        val hills = RideStats.of(TestRide(3.0).leg(200, 22.0, 120.0, 60.0).leg(300, 24.0, -200.0, 160.0).leg(500, 23.0, 90.0, -80.0).leg(10, 0.0).recorded())
        val day = 24 * 3600_000L
        val end = points.first().t
        listOf(
            ride,
            record("r8", end - 2 * day, town, "Home", "Office"),
            record("r7", end - 5 * day, hills, null, null, "Up to Nahargarh with everybody from the office"),
            record("r6", end - 13 * day, hills, "Home", null),
            record("r5", end - 20 * day, town, null, null),
            record("r4", end - 33 * day, town, "Office", "Home"),
        )
    }

    private fun report(name: String, appearance: Appearance, scrollDp: Int, replay: Boolean = false) = shot(name, map = if (replay) "replay" else "report") {
        AudioRouterTheme(appearance) {
            val map = remember { map(16.4f, "Amer Road", "Brahmpuri, Jaipur", if (replay) CameraRig.Mode.RIDE else CameraRig.Mode.ROUTE) }
            ReportContent(
                report = report,
                ride = ride,
                all = rides,
                places = stats.stops.associate { it.from to "Amer" },
                color = avatarColor("Asha Menon"),
                map = map,
                onBack = {},
                onAsk = {},
                startReplay = replay,
                scroll = ScrollState(scrollDp * 2),
            )
        }
    }

    @Test fun report1() = report("report_1", ocean, 0)
    @Test fun report2() = report("report_2", ocean, 420)
    @Test fun report3() = report("report_3", ocean, 1100)
    @Test fun report4() = report("report_4", ocean, 1780)
    @Test fun report5() = report("report_5", ocean, 9000)
    @Test fun reportDark1() = report("report_dark_1", night, 0)
    @Test fun reportDark2() = report("report_dark_2", night, 420)
    @Test fun reportDark3() = report("report_dark_3", night, 1100)
    @Test fun replay() = report("replay", ocean, 0, replay = true)

    @Test
    fun sharedPicture() {
        val picture = RideShare.draw(RuntimeEnvironment.getApplication(), report, ride, bitmap("report"))
        File("build/outputs/roborazzi/shared_picture.png").apply { parentFile!!.mkdirs() }.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val plain = RideShare.draw(RuntimeEnvironment.getApplication(), report, ride, null)
        File("build/outputs/roborazzi/shared_plain.png").outputStream().use { plain.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** The rider on the road of a live ride's card (res/drawable-nodpi/rider.webp), drawn from the 3D map's own model. */
    @Test
    fun riderFromBehind() {
        val evening = Lamp(to = v(0.75, -0.45, 0.42), sun = v(1.25, 0.80, 0.45), sky = v(0.62, 0.55, 0.78), ground = v(0.20, 0.16, 0.22), rim = v(0.55, 0.34, 0.20))
        val (w, h, k) = Triple(208, 340, 4)
        val out = SoftRender(w * k, h * k, evening, cut = true)
        out.draw(BikeModel.build(), eye = v(-7.0, 0.0, 2.3), target = v(0, 0, 0.90), focal = 3.75f, paint = 0xE4572E, hidden = setOf(BikeModel.LEG_DOWN))
        val picture = Bitmap.createBitmap(out.smaller(k), w, h, Bitmap.Config.ARGB_8888)
        val dir = File("build/outputs/models").apply { mkdirs() }
        File(dir, "rider.webp").outputStream().use { picture.compress(Bitmap.CompressFormat.WEBP_LOSSY, 82, it) }
        File(dir, "rider.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // ---------------------------------------------------------------- lists and cards

    @Test fun ridesLight() = shot("rides_light", height = 1100) { Rides(ocean, rides) }
    @Test fun ridesDark() = shot("rides_dark", height = 1100) { Rides(night, rides) }
    @Test fun ridesEmpty() = shot("rides_empty") { Rides(ocean, emptyList()) }

    @Composable
    private fun Rides(appearance: Appearance, rides: List<RideRecord>) = AudioRouterTheme(appearance) {
        Page(AuroraMood.Ride) { RidesContent(rides, onBack = {}, onOpen = {}, now = points.last().t + 3600_000) }
    }

    @Test fun heroLight() = shot("ride_hero_light", height = 1300) { Heroes(ocean) }
    @Test fun heroDark() = shot("ride_hero_dark", height = 1300) { Heroes(night) }

    @Composable
    private fun Heroes(appearance: Appearance) = AudioRouterTheme(appearance) {
        Page(AuroraMood.Ride) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                val riding = RideState(active = true, startedAt = System.currentTimeMillis() - 2_538_000, locationReady = true, micReady = true, crashWatch = true, gpsOn = true, distanceM = 18_430.0, helmetConnected = true, lastFix = Locator.Fix(26.93, 75.83, 5f, 13.4f, 90f, System.currentTimeMillis(), 0L, 0L))
                RideHero(riding, crashDetection = true, onStart = {}, onStop = {})
                RideHero(
                    riding,
                    crashDetection = true, onStart = {}, onStop = {},
                    sharing = Sharing("x", listOf(LiveFollower("a", "Aarav Sharma", true), LiveFollower("b", "Meera Iyer", false)), online = true),
                )
                RideCard(ride, onClick = {})
                LiveOfferBars(listOf(LiveOffer("x", "k", "a", "Aarav Sharma", System.currentTimeMillis() - 900_000)), onOpen = {})
                HeroButton("Start", onClick = {}, icon = R.drawable.ic_ride)
            }
        }
    }

    @Test fun chatLight() = shot("chat_live_light") { Chat(ocean) }
    @Test fun chatDark() = shot("chat_live_dark") { Chat(night) }

    @Composable
    private fun Chat(appearance: Appearance) {
        val name = "Meera Iyer"
        val now = System.currentTimeMillis()
        fun message(id: String, outgoing: Boolean, data: JSONObject, ago: Int) = ChatMessage(
            id = id, peer = "b", outgoing = outgoing, type = MsgType.LIVE, text = "", data = data, media = null,
            state = if (outgoing) MsgState.READ else MsgState.RECEIVED, createdAt = now - ago * 60_000L, sortAt = now - ago * 60_000L,
        )
        val messages = listOf(
            message("1", true, JSONObject().put("over", true).put("m", 42_360).put("ms", 5_400_000), 300),
            message("2", false, JSONObject().put("since", now - 40 * 60_000L), 40),
            message("3", true, JSONObject().put("since", now - 5 * 60_000L), 5),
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
}
