package com.audiorouter.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.media.AudioDeviceInfo
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.audiorouter.Graph
import com.audiorouter.R
import com.audiorouter.audio.AudioEndpoint
import com.audiorouter.audio.fx.SoundParams
import com.audiorouter.call.CallDirection
import com.audiorouter.call.CallPhase
import com.audiorouter.call.CallQuality
import com.audiorouter.call.CallState
import com.audiorouter.call.RouteStatus
import com.audiorouter.chat.ChatMessage
import com.audiorouter.chat.ChatSummary
import com.audiorouter.chat.Contact
import com.audiorouter.chat.MsgState
import com.audiorouter.chat.MsgType
import com.audiorouter.chat.VideoLanes
import com.audiorouter.data.RoomView
import com.audiorouter.ride.HelpAlert
import com.audiorouter.ride.RideState
import com.audiorouter.rooms.LinkState
import com.audiorouter.rooms.RoomPeer
import com.audiorouter.rooms.RoomPhase
import com.audiorouter.rooms.RoomPosition
import com.audiorouter.rooms.RoomState
import com.audiorouter.ui.design.AuroraMood
import com.audiorouter.ui.design.FloatingTabBar
import com.audiorouter.ui.design.GlassSegmented
import com.audiorouter.ui.design.GlassTopBar
import com.audiorouter.ui.design.LocalBottomBarSpace
import com.audiorouter.ui.design.Page
import com.audiorouter.ui.design.ScreenScaffold
import com.audiorouter.ui.design.TabItem
import com.audiorouter.ui.theme.Appearance
import com.audiorouter.ui.theme.AudioRouterTheme
import com.audiorouter.ui.theme.CallTheme
import com.audiorouter.ui.theme.ColorChoice
import com.audiorouter.ui.theme.DarkMode
import com.audiorouter.ui.theme.Palette
import com.audiorouter.ui.theme.avatarColor
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.size
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

/**
 * Renders the app's design to PNG files (app/build/outputs/roborazzi), to look at on the computer.
 * Runs only with -Pscreenshots=true (see app/build.gradle.kts).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h860dp-xhdpi")
class DesignGalleryTest {
    @Before
    fun onlyWhenAsked() {
        assumeTrue("screenshots off", System.getProperty("screenshots") == "true")
        // Still pictures: no ambient motion. (Robolectric delivers the next frame at once, so an
        // endless animation, like the pulsing rings, would never let the screen settle.)
        val app = RuntimeEnvironment.getApplication()
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
    }

    private fun shot(name: String, width: Int = 400, height: Int = 860, content: @Composable () -> Unit) {
        captureRoboImage(
            filePath = "build/outputs/roborazzi/$name.png",
            roborazziComposeOptions = RoborazziComposeOptions { size(widthDp = width, heightDp = height) },
            content = content,
        )
    }

    @Test
    fun peopleLight() = shot("people_light") { People(Appearance(ColorChoice.OCEAN, DarkMode.LIGHT)) }

    @Test
    fun peopleDark() = shot("people_dark") { People(Appearance(ColorChoice.OCEAN, DarkMode.DARK)) }

    @Test
    fun peopleSunsetLight() = shot("people_sunset_light") { People(Appearance(ColorChoice.SUNSET, DarkMode.LIGHT)) }

    @Test
    fun chatLight() = shot("chat_light") { Chat(Appearance(ColorChoice.OCEAN, DarkMode.LIGHT)) }

    @Test
    fun chatDark() = shot("chat_dark") { Chat(Appearance(ColorChoice.VIOLET, DarkMode.DARK)) }

    /** Videos: here and ready to play, waiting to be fetched, being sent, waiting for a connection. */
    @Test
    fun chatVideos() {
        Graph.init(RuntimeEnvironment.getApplication())
        ReflectionHelpers.getField<MutableStateFlow<Map<String, VideoLanes.Progress>>>(Graph.chats.videos, "_progress").value =
            mapOf("v3" to VideoLanes.Progress(VideoLanes.Stage.SENDING, 0.42f))
        val messages = Samples.videos(Graph.chats.mediaDir)
        shot("chat_videos") { Chat(Appearance(ColorChoice.OCEAN, DarkMode.LIGHT), messages) }
    }

    @Test
    fun callIncoming() = shot("call_incoming") {
        Call(
            CallState(
                callId = "c1",
                peerId = "b",
                peerName = "Meera Iyer",
                direction = CallDirection.INCOMING,
                phase = CallPhase.RINGING,
                autoAnswerAt = SystemClock.elapsedRealtime() + 3_000,
            ),
        )
    }

    @Test
    fun callActive() = shot("call_active") {
        Call(
            CallState(
                callId = "c2",
                peerId = "a",
                peerName = "Aarav Sharma",
                direction = CallDirection.OUTGOING,
                phase = CallPhase.ACTIVE,
                connectedAt = SystemClock.elapsedRealtime() - 83_000,
                quality = CallQuality(rttMs = 48, relayed = false, lossPercent = 0.4, jitterBufferMs = 60),
                peerRiding = true,
            ),
        )
    }

    /** With something more to say, the caller's picture makes room: the buttons stay on the screen. */
    @Test
    fun callNotice() = shot("call_notice") {
        Call(
            CallState(
                callId = "c3",
                peerId = "a",
                peerName = "Aarav Sharma",
                direction = CallDirection.OUTGOING,
                phase = CallPhase.ACTIVE,
                connectedAt = SystemClock.elapsedRealtime() - 83_000,
                quality = CallQuality(rttMs = 48, relayed = false, lossPercent = 0.4, jitterBufferMs = 60),
                peerControls = true,
                peerRiding = true,
                notice = "Aarav Sharma didn't agree to recording the call.",
            ),
        )
    }

    @Composable
    private fun Call(state: CallState) {
        val mic = AudioEndpoint(1, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, true, "Bluetooth headset mic · BTSB-007NB", "a")
        val sound = AudioEndpoint(2, AudioDeviceInfo.TYPE_USB_HEADSET, false, "USB-C earphones · KT02H20 HIFI Audio", "b")
        val actions = CallActions(
            answer = {}, decline = {}, hangUp = {}, setMuted = {}, chooseInput = {}, chooseOutput = {},
            changeSound = {}, resetSound = {}, openChat = {},
        )
        CallScreen(
            state = state,
            route = RouteStatus(inputs = listOf(mic), outputs = listOf(sound), input = mic, output = sound, actualInput = mic, actualOutput = sound),
            preview = mic to sound,
            sound = SoundParams(),
            actions = actions,
        )
    }

    @Test
    fun settingsLight() = shot("settings_light", height = 1500) { SettingsPage(Appearance(ColorChoice.FOREST, DarkMode.LIGHT)) }

    @Test
    fun settingsDark() = shot("settings_dark", height = 1500) { SettingsPage(Appearance(ColorChoice.ROSE, DarkMode.DARK, lighterEffects = false)) }

    @Composable
    private fun SettingsPage(appearance: Appearance) {
        AudioRouterTheme(appearance) {
            TabPage(selected = 3) {
                item { ScreenHeader("Settings") }
                item { ProfileCard(name = "Prashant Kumar", busy = false, error = null, onRename = {}, onStartEditing = {}) }
                item { SectionHeader("Appearance") }
                item { AppearanceCard(appearance) {} }
                item { SectionHeader("Messages") }
                item {
                    CardColumn {
                        ToggleRow(
                            icon = R.drawable.ic_done_all,
                            title = "Read receipts",
                            subtitle = "Show people when you've read their messages or played their voice notes.",
                            checked = true,
                            onChange = {},
                        )
                    }
                }
                item { SectionHeader("Tools") }
                item {
                    CardColumn {
                        ActionRow(icon = R.drawable.ic_stat_route, title = "Routing Lab", subtitle = "Test your mic and sound devices", onClick = {}, chevron = true)
                        ActionRow(icon = R.drawable.ic_content_copy, title = "Copy call log", subtitle = "If a call misbehaves, share the log", onClick = {})
                    }
                }
                item { SectionHeader("About") }
                item { AboutCard() }
            }
        }
    }

    @Test
    fun rideActive() = shot("ride_active", height = 1300) {
        RidePage(
            Appearance(ColorChoice.LAGOON, DarkMode.LIGHT),
            RideState(
                active = true,
                startedAt = System.currentTimeMillis() - (23 * 60 + 41) * 1000L,
                micReady = true,
                crashWatch = true,
                gpsOn = true,
                distanceM = 12_400.0,
                helmetConnected = true,
            ),
        )
    }

    @Test
    fun rideOff() = shot("ride_off", height = 1300) { RidePage(Appearance(ColorChoice.SUNSET, DarkMode.DARK), RideState()) }

    @Composable
    private fun RidePage(appearance: Appearance, ride: RideState) {
        AudioRouterTheme(appearance) {
            TabPage(selected = 1) {
                item { ScreenHeader("Ride", "Hands-free while you ride, and help if you crash") }
                item { RideHero(ride, crashDetection = true, onStart = {}, onStop = {}) }
                item { SectionHeader("Calls while riding") }
                item {
                    CardColumn {
                        ToggleRow(
                            icon = R.drawable.ic_star,
                            title = "Answer favourites by themselves",
                            subtitle = "After 4 s. Make someone a favourite with the star on their page.",
                            checked = true,
                            onChange = {},
                        )
                        StepperRow(title = "Answer after", value = 4, unit = "s", onMinus = {}, onPlus = {})
                        RowDivider(inset = 16.dp, end = 16.dp)
                        ChoiceRow(
                            icon = R.drawable.ic_call,
                            title = "Everyone else",
                            subtitle = "Rings as usual.",
                            options = listOf(0 to "Ring", 1 to "Send a message"),
                            selected = 0,
                            onSelect = {},
                        )
                    }
                }
                item { SectionHeader("If you crash") }
                item {
                    CardColumn {
                        ChoiceRow(
                            icon = R.drawable.ic_tune,
                            title = "Sensitivity",
                            subtitle = "Recommended.",
                            options = listOf(0 to "Low", 1 to "Medium", 2 to "High"),
                            selected = 1,
                            onSelect = {},
                        )
                    }
                }
            }
        }
    }

    @Test
    fun groupCall() = shot("group_call") {
        Room(
            Appearance(ColorChoice.VIOLET, DarkMode.LIGHT),
            RoomState(
                roomId = "r1", kind = RoomView.KIND_CALL, name = null, createdBy = "a", phase = RoomPhase.IN,
                peers = listOf(
                    RoomPeer("a", "Aarav Shah", joined = true, link = LinkState.CONNECTED, talking = true),
                    RoomPeer("m", "Meera Iyer", joined = true, link = LinkState.CONNECTED),
                    RoomPeer("k", "Kabir Singh", joined = true, link = LinkState.CONNECTED, muted = true),
                    RoomPeer("z", "Zoya Khan", joined = false),
                ),
                joinedAt = SystemClock.elapsedRealtime() - 754_000L,
                online = true,
            ),
        )
    }

    @Test
    fun groupRide() = shot("group_ride", height = 1200) {
        val now = System.currentTimeMillis()
        fun at(dLat: Double, dLng: Double, speed: Float? = 11f) = RoomPosition(12.9716 + dLat, 77.5946 + dLng, 6f, speed, 30f, now)
        Room(
            Appearance(ColorChoice.LAGOON, DarkMode.DARK),
            RoomState(
                roomId = "r2", kind = RoomView.KIND_RIDE, name = "Sunday breakfast", createdBy = "a", phase = RoomPhase.IN,
                peers = listOf(
                    RoomPeer("a", "Aarav Shah", joined = true, link = LinkState.CONNECTED, talking = true, position = at(0.0032, 0.0008)),
                    RoomPeer("m", "Meera Iyer", joined = true, link = LinkState.CONNECTED, position = at(-0.0018, 0.0026)),
                    RoomPeer("k", "Kabir Singh", joined = true, link = LinkState.RECONNECTING, muted = true, position = at(0.0011, -0.0035)),
                ),
                sharing = true,
                me = at(0.0, 0.0, speed = 0f),
                joinedAt = SystemClock.elapsedRealtime() - 2_412_000L,
                online = true,
            ),
        )
    }

    @Composable
    private fun Room(appearance: Appearance, state: RoomState) {
        val mic = AudioEndpoint(1, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, true, "Bluetooth headset mic · BTSB-007NB", "a")
        val sound = AudioEndpoint(2, AudioDeviceInfo.TYPE_USB_HEADSET, false, "USB-C earphones · KT02H20 HIFI Audio", "b")
        AudioRouterTheme(appearance) {
            Page(AuroraMood.Ride) {
                RoomContent(
                    s = state,
                    route = RouteStatus(inputs = listOf(mic), outputs = listOf(sound), input = mic, output = sound),
                    onBack = {}, onInvite = {}, onMute = {}, onShare = {}, onLeave = {}, onChooseInput = {}, onChooseOutput = {},
                )
            }
        }
    }

    @Test
    fun audioLight() = shot("audio_light", height = 1900) { AudioPage(Appearance(ColorChoice.OCEAN, DarkMode.LIGHT)) }

    @Test
    fun audioDark() = shot("audio_dark", height = 1900) { AudioPage(Appearance(ColorChoice.VIOLET, DarkMode.DARK)) }

    @Composable
    private fun AudioPage(appearance: Appearance) {
        val mic = AudioEndpoint(1, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, true, "Bluetooth headset mic · BTSB-007NB", "a")
        val sound = AudioEndpoint(2, AudioDeviceInfo.TYPE_USB_HEADSET, false, "USB-C earphones · KT02H20 HIFI Audio", "b")
        AudioRouterTheme(appearance) {
            TabPage(selected = 2) {
                item { ScreenHeader("Audio", "Pick what calls use, and how they sound.") }
                item { RouteHero(mic, sound, warning = null, title = "Calls will use") }
                item { SectionHeader("Mic") }
                item {
                    CardColumn {
                        OptionRow(R.drawable.ic_bluetooth, "Bluetooth headset", "BTSB-007NB", available = true, selected = true, onClick = {})
                        OptionRow(R.drawable.ic_smartphone, "Phone's own mic", "Built into your phone", available = true, selected = false, onClick = {})
                        OptionRow(
                            R.drawable.ic_headset, "Wired earphones' mic", "Not connected", available = false, selected = false, onClick = {},
                            note = "Only works if your earphones have a mic",
                        )
                    }
                }
                item { SectionHeader("Call sound") }
                item {
                    CardColumn {
                        GlassSegmented(
                            options = listOf("Everyday", "Riding"),
                            selected = 1,
                            onSelect = {},
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp),
                        )
                        SoundControls(
                            SoundParams(boostDb = 4f, bassDb = -3f, clarityDb = 2.5f, windFilter = true, noiseReduction = true),
                            onChange = {},
                            onReset = {},
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            }
        }
    }

    @Test
    fun contactLight() = shot("contact_light", height = 1100) {
        val c = Samples.contact("m", "Meera Iyer", riding = true, favourite = true)
        AudioRouterTheme(Appearance(ColorChoice.ROSE, DarkMode.LIGHT)) {
            Page(AuroraMood.Detail.copy(tint = avatarColor(c.name))) {
                ScreenScaffold(topBar = { GlassTopBar(c.name, onBack = {}, titleVisible = false) }) { padding ->
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        item { ContactHero(c, callEnabled = true, onCall = {}, onMessage = {}) }
                        item { SectionHeader("While you ride") }
                        item {
                            CardColumn {
                                ToggleRow(R.drawable.ic_star, "Favourite", "Ride mode can answer their calls by itself.", checked = true, onChange = {})
                                ToggleRow(R.drawable.ic_shield, "Tell them if I crash", "They get a loud alert with where you are.", checked = true, onChange = {})
                                ToggleRow(R.drawable.ic_home, "Tell them when I arrive", "A \"reached safely\" message.", checked = false, onChange = {})
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun crashCountdown() = shot("crash_countdown") {
        Graph.init(RuntimeEnvironment.getApplication())
        CallTheme(appearance = Appearance(ColorChoice.OCEAN, DarkMode.DARK)) {
            HelpAlertScreen(
                alert = HelpAlert(1, HelpAlert.Kind.CRASH, sendAt = SystemClock.elapsedRealtime() + 17_400L, countdownMs = 30_000L),
                onOk = {}, onSendNow = {}, onTellOk = {}, onText = {}, onEmergencyCall = {},
            )
        }
    }

    @Test
    fun crashSentWithText() = shot("crash_sent_text") { SentAlert(sentTo = listOf("Meera Iyer", "Aarav Sharma")) }

    @Test
    fun crashTextOnly() = shot("crash_text_only") { SentAlert(sentTo = emptyList()) }

    @Composable
    private fun SentAlert(sentTo: List<String>) {
        Graph.init(RuntimeEnvironment.getApplication())
        CallTheme(appearance = Appearance(ColorChoice.OCEAN, DarkMode.DARK)) {
            HelpAlertScreen(
                alert = HelpAlert(
                    2,
                    HelpAlert.Kind.CRASH,
                    sendAt = SystemClock.elapsedRealtime(),
                    phase = HelpAlert.Phase.SENT,
                    sentTo = sentTo,
                    smsTo = listOf("+91 98765 43210"),
                    smsText = "Help alert from Audio Router: you may have crashed.",
                    withLocation = true,
                    problem = if (sentTo.isEmpty()) "Nothing has gone out by itself." else null,
                ),
                onOk = {}, onSendNow = {}, onTellOk = {}, onText = {}, onEmergencyCall = {},
            )
        }
    }

    @Test
    fun welcomeLight() = shot("welcome_light") { Welcome(Appearance(ColorChoice.OCEAN, DarkMode.LIGHT)) }

    @Test
    fun welcomeDark() = shot("welcome_dark") { Welcome(Appearance(ColorChoice.VIOLET, DarkMode.DARK)) }

    @Composable
    private fun Welcome(appearance: Appearance) {
        AudioRouterTheme(appearance) {
            Page(AuroraMood.People) { WelcomeContent(busy = false, error = null, onSignIn = {}, onScan = {}) }
        }
    }

    /** A tab's page as MainTabs shows it: aurora, floating tab bar and a list. */
    @Composable
    private fun TabPage(selected: Int, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
        Page(listOf(AuroraMood.People, AuroraMood.Ride, AuroraMood.Audio, AuroraMood.Settings)[selected]) {
            ScreenScaffold(
                bottomBar = {
                    FloatingTabBar(
                        items = listOf(
                            TabItem("People", R.drawable.ic_people, badge = 3),
                            TabItem("Ride", R.drawable.ic_ride),
                            TabItem("Audio", R.drawable.ic_graphic_eq),
                            TabItem("Settings", R.drawable.ic_settings),
                        ),
                        selected = selected,
                        onSelect = {},
                    )
                },
            ) { padding ->
                CompositionLocalProvider(LocalBottomBarSpace provides padding.calculateBottomPadding()) {
                    LazyColumn(
                        Modifier
                            .fillMaxSize()
                            .statusBarsPadding(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = padding.calculateBottomPadding() + 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        content = content,
                    )
                }
            }
        }
    }

    @Test
    fun palettes() = shot("palettes", width = 400, height = 620) {
        Column(Modifier.background(Color.White).padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ColorChoice.entries.filter { it.seed != null }.forEach { choice ->
                val (light, dark) = Palette.schemes(choice.seed!!)
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(choice.label, Modifier.size(width = 56.dp, height = 28.dp))
                    listOf(
                        light.primary, light.primaryContainer, light.tertiary, light.tertiaryContainer, light.secondaryContainer,
                        light.surfaceContainerLow, dark.primary, dark.primaryContainer, dark.tertiary, dark.surfaceContainer,
                    ).forEach { c -> Box(Modifier.size(28.dp).clip(CircleShape).background(c)) }
                }
            }
        }
    }

    @Composable
    private fun Chat(appearance: Appearance, messages: List<ChatMessage> = Samples.conversation) {
        Graph.init(RuntimeEnvironment.getApplication())
        val name = "Meera Iyer"
        AudioRouterTheme(appearance) {
            Page(AuroraMood.Detail.copy(tint = avatarColor(name))) {
                ScreenScaffold(
                    topBar = { ChatTopBar(Samples.meera, name, onBack = {}, onOpenContact = {}, onCall = {}, callEnabled = true) {} },
                    bottomBar = { Composer(peer = "b", enabled = true, inCall = false) },
                ) { padding ->
                    MessageList(messages, name, padding, rememberLazyListState(), onOpen = {}, onCallBack = {})
                }
            }
        }
    }

    @Composable
    private fun People(appearance: Appearance) {
        AudioRouterTheme(appearance) {
            Page(AuroraMood.People) {
                ScreenScaffold(
                    bottomBar = {
                        FloatingTabBar(
                            items = listOf(
                                TabItem("People", R.drawable.ic_people, badge = 3),
                                TabItem("Ride", R.drawable.ic_ride),
                                TabItem("Audio", R.drawable.ic_graphic_eq),
                                TabItem("Settings", R.drawable.ic_settings),
                            ),
                            selected = 0,
                            onSelect = {},
                        )
                    },
                ) { padding ->
                    CompositionLocalProvider(LocalBottomBarSpace provides padding.calculateBottomPadding()) {
                        LazyColumn(
                            Modifier
                                .fillMaxSize()
                                .statusBarsPadding(),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = padding.calculateBottomPadding() + 16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            item { Greeting("Prashant Kumar") }
                            item {
                                RouteHero(
                                    mic = AudioEndpoint(1, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, true, "Bluetooth headset mic · BTSB-007NB", "a"),
                                    sound = AudioEndpoint(2, AudioDeviceInfo.TYPE_USB_HEADSET, false, "USB-C earphones · KT02H20 HIFI Audio", "b"),
                                    warning = null,
                                    title = "Your calls use",
                                    onClick = {},
                                )
                            }
                            item { SectionHeader("People") }
                            items(Samples.chats.size) { i ->
                                ChatRow(Samples.chats[i], callEnabled = true, onOpen = {}, onCall = {})
                            }
                            item {
                                CardColumn(Modifier.padding(top = 6.dp)) {
                                    ActionRow(
                                        icon = R.drawable.ic_people,
                                        title = "Group call",
                                        subtitle = "Talk with several of your people at once, up to 6 together.",
                                        onClick = {},
                                        chevron = true,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private object Samples {
    private val now = System.currentTimeMillis()

    fun contact(uid: String, name: String, unread: Int = 0, riding: Boolean = false, favourite: Boolean = false) = Contact(
        uid = uid,
        name = name,
        key = null,
        status = if (riding) "riding" else null,
        statusAt = now,
        seenAt = now - 6 * 60_000,
        favourite = favourite,
        sos = false,
        arrival = false,
        lastAt = now,
        unread = unread,
        removed = false,
    )

    private fun message(peer: String, text: String, outgoing: Boolean, minutesAgo: Int, state: Int = MsgState.READ) = ChatMessage(
        id = "$peer-$minutesAgo",
        peer = peer,
        outgoing = outgoing,
        type = MsgType.TEXT,
        text = text,
        data = JSONObject(),
        media = null,
        state = state,
        createdAt = now - minutesAgo * 60_000L,
        sortAt = now - minutesAgo * 60_000L,
    )

    val meera = contact("b", "Meera Iyer").copy(key = "k", seenAt = now - 60_000)

    private fun chatMessage(
        id: String,
        type: MsgType,
        outgoing: Boolean,
        minutesAgo: Int,
        text: String? = null,
        data: JSONObject = JSONObject(),
        media: String? = null,
        state: Int = MsgState.READ,
    ) = ChatMessage(
        id = id,
        peer = "b",
        outgoing = outgoing,
        type = type,
        text = text,
        data = data,
        media = media,
        state = state,
        createdAt = now - minutesAgo * 60_000L,
        sortAt = now - minutesAgo * 60_000L,
    )

    /** A sunset-coloured stand-in photo, written to a temporary file. */
    private fun samplePhoto(): String {
        val file = File.createTempFile("photo", ".jpg")
        file.outputStream().use { sampleBitmap().compress(Bitmap.CompressFormat.JPEG, 90, it) }
        return file.absolutePath
    }

    private fun sampleBitmap(): Bitmap {
        val bitmap = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, 600f, intArrayOf(0xFFFF9A62.toInt(), 0xFFE0457B.toInt(), 0xFF3B2A6B.toInt()), null, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, 800f, 600f, paint)
        paint.shader = null
        paint.color = 0xFF1B1535.toInt()
        canvas.drawRect(0f, 470f, 800f, 600f, paint)
        paint.color = 0xFFFFD48A.toInt()
        canvas.drawCircle(560f, 400f, 70f, paint)
        return bitmap
    }

    fun videos(folder: File): List<ChatMessage> {
        val still = sampleBitmap()
        fun picture(name: String) = File(folder, name).outputStream().use { still.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        val tiny = ByteArrayOutputStream().also { Bitmap.createScaledBitmap(still, 40, 30, true).compress(Bitmap.CompressFormat.JPEG, 50, it) }
        val shape = { JSONObject().put("w", 1280).put("h", 720) }
        picture("v1.jpg")
        picture("v3.jpg")
        picture("v4.jpg")
        val here = File(folder, "v1.mp4").apply { writeBytes(ByteArray(16)) }
        return listOf(
            chatMessage("v0", MsgType.TEXT, false, 30, "Look at this road!"),
            chatMessage("v1", MsgType.VIDEO, false, 29, data = shape().put("dur", 34_000), media = here.absolutePath),
            chatMessage(
                "v2",
                MsgType.VIDEO,
                false,
                28,
                data = shape().put("dur", 95_000).put("size", 21_400_000).put("parts", JSONArray(listOf("p1"))).put("fk", "k")
                    .put("th", Base64.encodeToString(tiny.toByteArray(), Base64.NO_WRAP)),
            ),
            chatMessage("v3", MsgType.VIDEO, true, 5, data = shape().put("dur", 12_000).put("src", "s"), state = MsgState.PENDING),
            chatMessage("v4", MsgType.VIDEO, true, 4, data = shape().put("dur", 8_000).put("src", "s"), state = MsgState.PENDING),
        )
    }

    val conversation: List<ChatMessage> by lazy {
        val voice = File.createTempFile("voice", ".m4a").apply { writeBytes(ByteArray(16)) }.absolutePath
        val day = 24 * 60
        listOf(
            chatMessage("m1", MsgType.TEXT, false, day + 30, "Are we still on for the Lonavala ride tomorrow?"),
            chatMessage("m2", MsgType.TEXT, true, day + 28, "Yes! Leaving at 6 sharp 🏍"),
            chatMessage("m3", MsgType.CALL, false, day + 2, data = JSONObject().put("outcome", "missed")),
            chatMessage("m4", MsgType.TEXT, false, 52, "Morning! Fuelled up and ready"),
            chatMessage("m5", MsgType.TEXT, false, 51, "Where should we meet?"),
            chatMessage("m6", MsgType.LOCATION, true, 47, data = JSONObject().put("lat", 18.7546).put("lng", 73.4062).put("acc", 12)),
            chatMessage("m7", MsgType.TEXT, true, 46, "Here, by the petrol pump on the old highway"),
            chatMessage("m8", MsgType.VOICE, false, 20, data = JSONObject().put("dur", 14_000L), media = voice),
            chatMessage("m9", MsgType.PHOTO, true, 8, "The view from the top 🌄", data = JSONObject().put("w", 4).put("h", 3), media = samplePhoto(), state = MsgState.DELIVERED),
            chatMessage("m10", MsgType.TEXT, true, 2, "On my way, 10 min", state = MsgState.SENT),
        )
    }

    val chats = listOf(
        ChatSummary(contact("a", "Aarav Sharma", unread = 2, favourite = true), message("a", "Leaving in 10, meet at the petrol pump?", false, 3)),
        ChatSummary(contact("b", "Meera Iyer", riding = true), message("b", "On my way!", false, 25)),
        ChatSummary(contact("c", "Kabir Singh"), message("c", "That was a great ride today", true, 90, MsgState.DELIVERED)),
        ChatSummary(contact("d", "Zoya Khan"), null),
    )
}
