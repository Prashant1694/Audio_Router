package com.audiorouter.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.audiorouter.Graph
import com.audiorouter.R
import com.audiorouter.call.CallPhase
import com.audiorouter.data.FriendCode
import com.audiorouter.data.Person
import com.audiorouter.rooms.RoomPhase
import com.audiorouter.ui.design.AuroraMood
import com.audiorouter.ui.design.Emphasized
import com.audiorouter.ui.design.FloatingTabBar
import com.audiorouter.ui.design.LocalBottomBarSpace
import com.audiorouter.ui.design.LocalScreenShownAt
import com.audiorouter.ui.design.Page
import com.audiorouter.ui.design.ScreenScaffold
import com.audiorouter.ui.design.Springs
import com.audiorouter.ui.design.TabItem
import com.audiorouter.ui.design.rememberLast
import com.audiorouter.ui.theme.AudioRouterTheme
import com.audiorouter.ui.theme.LocalDarkTheme
import com.audiorouter.ui.theme.avatarColor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        volumeControlStream = AudioManager.STREAM_VOICE_CALL
        // First, so that the app can open on the chat it was started for.
        val fresh = savedInstanceState == null
        if (fresh) handleIntent(intent)
        setContent {
            val appearance by Graph.appearance.state.collectAsStateWithLifecycle()
            AudioRouterTheme(appearance) {
                SystemBarsFollowTheme(this)
                BackgroundFirst(fresh) {
                    AppRoot(vm, openCall = { startActivity(CallActivity.intent(this)) })
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    /** Notifications and links: call back, open a chat, add someone by their friend code. */
    private fun handleIntent(intent: Intent?) {
        intent ?: return
        intent.getStringExtra(EXTRA_CALL_UID)?.let { uid ->
            val name = intent.getStringExtra(EXTRA_CALL_NAME) ?: "Someone"
            intent.removeExtra(EXTRA_CALL_UID)
            vm.requestCall(Person(uid, name, null))
        }
        intent.getStringExtra(EXTRA_CHAT_UID)?.let { uid ->
            intent.removeExtra(EXTRA_CHAT_UID)
            vm.openChat(uid, record = intent.getBooleanExtra(EXTRA_RECORD, false))
            intent.removeExtra(EXTRA_RECORD)
        }
        if (intent.getBooleanExtra(EXTRA_RIDE, false)) {
            intent.removeExtra(EXTRA_RIDE)
            vm.openRoute(Routes.RIDE_TAB)
        }
        if (intent.getBooleanExtra(EXTRA_START_RIDE, false)) {
            intent.removeExtra(EXTRA_START_RIDE)
            vm.requestRideStart()
            vm.openRoute(Routes.RIDE_TAB)
        }
        intent.getStringExtra(EXTRA_REPORT)?.let { id ->
            intent.removeExtra(EXTRA_REPORT)
            vm.openRoute(Routes.report(id))
        }
        intent.getStringExtra(EXTRA_LIVE)?.let { id ->
            intent.removeExtra(EXTRA_LIVE)
            vm.openRoute(Routes.live(id))
        }
        if (intent.getBooleanExtra(EXTRA_ROOM, false)) {
            intent.removeExtra(EXTRA_ROOM)
            vm.openRoute(Routes.ROOM)
        }
        val data = intent.data
        if (intent.action == Intent.ACTION_VIEW && data != null) {
            intent.data = null
            val code = FriendCode.normalize(data.toString())
            vm.openRoute(if (code != null) Routes.add(code) else Routes.ADD)
        }
    }

    companion object {
        private const val EXTRA_CALL_UID = "callUid"
        private const val EXTRA_CALL_NAME = "callName"
        private const val EXTRA_CHAT_UID = "chatUid"
        private const val EXTRA_RIDE = "ride"
        private const val EXTRA_RECORD = "record"
        private const val EXTRA_ROOM = "room"
        private const val EXTRA_START_RIDE = "startRide"
        private const val EXTRA_REPORT = "report"
        private const val EXTRA_LIVE = "live"

        fun intent(context: Context): Intent = screenIntent(context, MainActivity::class.java)

        fun callBackIntent(context: Context, uid: String, name: String): Intent =
            intent(context).putExtra(EXTRA_CALL_UID, uid).putExtra(EXTRA_CALL_NAME, name).setAction("call:$uid")

        /** Opens the conversation with [uid] (from a message notification). [record]: start a voice message. */
        fun chatIntent(context: Context, uid: String, record: Boolean = false): Intent =
            intent(context).putExtra(EXTRA_CHAT_UID, uid).putExtra(EXTRA_RECORD, record).setAction("chat:$uid")

        /** Opens the Ride tab (from ride mode's notifications). */
        fun rideIntent(context: Context): Intent = intent(context).putExtra(EXTRA_RIDE, true).setAction("ride")

        /** The "Start ride" shortcut: the Ride tab, starting ride mode (asking for what it needs first). */
        fun startRideIntent(context: Context): Intent = intent(context).putExtra(EXTRA_START_RIDE, true).setAction("startRide")

        /** Opens the report of a finished ride. */
        fun reportIntent(context: Context, ride: String): Intent = intent(context).putExtra(EXTRA_REPORT, ride).setAction("report:$ride")

        /** Follows a friend's ride on the map. */
        fun liveIntent(context: Context, liveId: String): Intent = intent(context).putExtra(EXTRA_LIVE, liveId).setAction("live:$liveId")

        /** Opens the group call or ride you're in. */
        fun roomIntent(context: Context): Intent = intent(context).putExtra(EXTRA_ROOM, true).setAction("room")
    }
}

/**
 * At a fresh start, the first frame is only the window's plain background; [content] is ready, but
 * drawn from the second one on. Android takes its start screen away as soon as the first frame is
 * on its way, and the glass needs a moment to draw for the first time: until then the window would
 * be black.
 */
@Composable
private fun BackgroundFirst(fresh: Boolean, content: @Composable () -> Unit) {
    var drawn by remember { mutableStateOf(!fresh) }
    LaunchedEffect(Unit) { withFrameNanos { drawn = true } }
    Box(
        Modifier
            .fillMaxSize()
            .drawWithContent { if (drawn) drawContent() },
    ) { content() }
}

/** Light or dark status-bar icons to match the app's theme (which can differ from the phone's). */
@Composable
fun SystemBarsFollowTheme(activity: ComponentActivity) {
    val dark = LocalDarkTheme.current
    // (When the phone is turned, enableEdgeToEdge() goes back to how it was called first.)
    LaunchedEffect(dark, LocalConfiguration.current) { SystemBars.theme(activity, dark) }
}

/**
 * Light or dark icons in the system bars: as the app's theme wants them, but always light over a
 * map. It counts the maps: while one makes way for another, both are there.
 */
internal object SystemBars {
    private var mapsOnTop = 0
    private var mapsBelow = 0
    private var dark = false

    fun theme(activity: ComponentActivity, dark: Boolean) {
        this.dark = dark
        apply(activity)
    }

    fun map(activity: ComponentActivity?, top: Int = 0, below: Int = 0) {
        mapsOnTop += top
        mapsBelow += below
        activity?.let(::apply)
    }

    private fun apply(activity: ComponentActivity) =
        activity.enableEdgeToEdge(style(dark || mapsOnTop > 0), style(dark || mapsBelow > 0))

    private fun style(dark: Boolean) =
        if (dark) SystemBarStyle.dark(AndroidColor.TRANSPARENT) else SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
}

/** Screens shown over the tabs, as text (so they survive the app being recreated). */
object Routes {
    const val LAB = "lab"
    const val ADD = "add"
    const val TRANSFER = "transfer"
    const val RECORDINGS = "recordings"
    /** The group call or ride you're in. */
    const val ROOM = "room"
    /** Not a screen: switches to the Ride tab. */
    const val RIDE_TAB = "tab:ride"

    fun chat(uid: String) = "chat:$uid"

    fun contact(uid: String) = "contact:$uid"

    fun add(code: String) = "add:$code"

    /** Your sticker packs, and getting more. */
    const val STICKERS = "stickers"

    /** Your recorded rides. */
    const val RIDES = "rides"

    /** The report of a finished ride. */
    fun report(ride: String) = "report:$ride"

    /** Your own ride on the map while you ride. */
    const val LIVE_ME = "live:me"

    /** The group ride you're in on the map. */
    const val LIVE_GROUP = "live:group"

    /** A friend's ride on the map. */
    fun live(liveId: String) = "live:$liveId"
}

/** The tabs along the bottom of the main screen. */
private enum class Tab(val label: String, @DrawableRes val icon: Int, val mood: AuroraMood) {
    PEOPLE("People", R.drawable.ic_people, AuroraMood.People),
    RIDE("Ride", R.drawable.ic_ride, AuroraMood.Ride),
    AUDIO("Audio", R.drawable.ic_graphic_eq, AuroraMood.Audio),
    SETTINGS("Settings", R.drawable.ic_settings, AuroraMood.Settings),
}

/** What fills the window: the tabs, sign-up, or a screen over the tabs. [depth]: how far in. */
@Immutable
private data class Shown(val key: String, val depth: Int)

private const val SHOWN_TABS = "tabs"
private const val SHOWN_WELCOME = "welcome"

@Composable
private fun AppRoot(vm: AppViewModel, openCall: () -> Unit) {
    val signedIn by vm.signedIn.collectAsStateWithLifecycle()
    val route by vm.route.collectAsStateWithLifecycle()
    val chats by vm.chats.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(Tab.PEOPLE) }
    // Screens over the tabs, newest last, one per line. Started from a message's notification, the
    // app opens on that chat instead of sliding to it from the tabs.
    var stackText by rememberSaveable {
        mutableStateOf(route?.takeIf { signedIn && it.startsWith("chat:") }.orEmpty())
    }
    val stack = stackText.split('\n').filter { it.isNotEmpty() }
    val push: (String) -> Unit = { r -> if (stack.lastOrNull() != r) stackText = (stack + r).joinToString("\n") }
    val pop: () -> Unit = { stackText = stack.dropLast(1).joinToString("\n") }
    val replace: (String) -> Unit = { r -> stackText = (stack.dropLast(1) + r).joinToString("\n") }
    val clear: () -> Unit = { stackText = "" }
    // Keeps each tab's scroll position while another one (or a screen over them) is showing.
    val tabStates = rememberSaveableStateHolder()
    // The same for the screens over the tabs, as long as you can go back to them: a half-written
    // message is still there after a look at the contact or the stickers.
    val screenStates = rememberSaveableStateHolder()
    val kept = remember { mutableSetOf<String>() }
    LaunchedEffect(stackText) {
        kept.filter { it !in stack }.forEach { screenStates.removeState(it) }
        kept.retainAll(stack)
    }

    // A notification or link asked for a screen: show it once signed in.
    LaunchedEffect(route, signedIn) {
        val r = route ?: return@LaunchedEffect
        if (r == Routes.RIDE_TAB) {
            stackText = ""
            tab = Tab.RIDE
            vm.consumeRoute()
            return@LaunchedEffect
        }
        if (!signedIn && r != Routes.LAB) return@LaunchedEffect
        tab = if (r.startsWith("report:") || r == Routes.LIVE_ME) Tab.RIDE else Tab.PEOPLE
        if (r.startsWith("chat:")) stackText = r else push(r)
        vm.consumeRoute()
    }

    // A ride just ended: its report, instead of the ride's map if that's open.
    val report by Graph.ride.report.collectAsStateWithLifecycle()
    LaunchedEffect(report, signedIn) {
        val id = report?.takeIf { signedIn } ?: return@LaunchedEffect
        Graph.ride.consumeReport()
        if (route != null) return@LaunchedEffect // asked for something else
        stackText = (stack.filter { it != Routes.LIVE_ME && it != Routes.report(id) } + Routes.report(id)).joinToString("\n")
    }

    fun shownFor(s: List<String>): Shown {
        val top = s.lastOrNull()
        return when {
            top == Routes.LAB -> Shown(top, s.size)
            vm.callingReady && !signedIn -> Shown(SHOWN_WELCOME, 0)
            top != null -> Shown(top, s.size)
            else -> Shown(SHOWN_TABS, 0)
        }
    }
    val shown = shownFor(stack)
    val below = shownFor(stack.dropLast(1))

    // Screen changes animate; the back gesture drags the current screen away (predictive back).
    val screens = remember { SeekableTransitionState(shown) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(shown) {
        if (screens.currentState != shown || screens.targetState != shown) screens.animateTo(shown)
    }
    PredictiveBackHandler(enabled = shown.depth > 0 && below != shown) { progress ->
        try {
            progress.collect { event -> screens.seekTo(event.progress, below) }
            pop()
        } catch (e: CancellationException) {
            scope.launch { screens.animateTo(shown) }
            throw e
        }
    }

    val transition = rememberTransition(screens, label = "screens")
    transition.AnimatedContent(
        transitionSpec = { screenChange(forward = targetState.depth > initialState.depth) },
        contentKey = { it.key },
    ) { s ->
        val shownAt = remember { SystemClock.elapsedRealtime() }
        if (s.depth > 0) kept += s.key
        CompositionLocalProvider(LocalScreenShownAt provides shownAt) {
            screenStates.SaveableStateProvider(s.key) {
                when {
                    s.key == Routes.LAB -> Page(AuroraMood.Detail) { LabScreen(onBack = pop) }
                    s.key == SHOWN_WELCOME -> Page(AuroraMood.People) { WelcomeScreen(vm) }
                    s.key == SHOWN_TABS -> MainTabs(vm, tab, onTab = { tab = it }, tabStates, openCall, push = push)
                    s.key.startsWith("chat:") -> {
                        val peer = s.key.removePrefix("chat:")
                        val tint = chats?.firstOrNull { it.contact.uid == peer }?.contact?.name?.let(::avatarColor)
                        Page(AuroraMood.Detail.copy(tint = tint)) {
                            ChatScreen(
                                peer = peer,
                                vm = vm,
                                onBack = pop,
                                onOpenContact = { push(Routes.contact(peer)) },
                                openCall = openCall,
                                onOpenLive = { id -> push(if (id == null) Routes.LIVE_ME else Routes.live(id)) },
                                onOpenStickers = { push(Routes.STICKERS) },
                            )
                        }
                    }
                    s.key.startsWith("contact:") -> {
                        val peer = s.key.removePrefix("contact:")
                        val tint = chats?.firstOrNull { it.contact.uid == peer }?.contact?.name?.let(::avatarColor)
                        Page(AuroraMood.Detail.copy(tint = tint)) {
                            ContactScreen(
                                peer = peer,
                                vm = vm,
                                onBack = pop,
                                onMessage = { if (stack.getOrNull(stack.size - 2) == Routes.chat(peer)) pop() else replace(Routes.chat(peer)) },
                                onRemoved = clear,
                                openCall = openCall,
                            )
                        }
                    }
                    s.key == Routes.ADD || s.key.startsWith("add:") -> Page(AuroraMood.Detail) {
                        AddPeopleScreen(
                            vm = vm,
                            initialCode = s.key.substringAfter("add:", "").ifEmpty { null },
                            onBack = pop,
                            onAdded = { uid -> replace(Routes.chat(uid)) },
                        )
                    }
                    s.key == Routes.TRANSFER -> Page(AuroraMood.Settings) { TransferScreen(onBack = pop, onSignedOut = clear) }
                    s.key == Routes.STICKERS -> Page(AuroraMood.Detail) { StickersScreen(onBack = pop) }
                    s.key == Routes.RECORDINGS -> Page(AuroraMood.Detail) { RecordingsScreen(onBack = pop) }
                    s.key == Routes.ROOM -> Page(AuroraMood.Ride) { RoomScreen(vm, onBack = pop, onOpenMap = { push(Routes.LIVE_GROUP) }) }
                    s.key == Routes.RIDES -> Page(AuroraMood.Ride) { RidesScreen(onBack = pop, onOpen = { push(Routes.report(it)) }) }
                    s.key.startsWith("report:") -> ReportScreen(s.key.removePrefix("report:"), vm, onBack = pop)
                    s.key.startsWith("live:") -> LiveScreen(
                        which = s.key.removePrefix("live:"),
                        vm = vm,
                        onBack = pop,
                        onOpenChat = { uid -> if (stack.getOrNull(stack.size - 2) == Routes.chat(uid)) pop() else push(Routes.chat(uid)) },
                        openCall = openCall,
                    )
                    else -> LaunchedEffect(s.key) { if (shown == s) pop() }
                }
            }
        }
    }
}

/**
 * Going in: the new screen slides over from the right while the old one eases back. Going back
 * (or dragging with the back gesture): the reverse, following the finger.
 */
private fun screenChange(forward: Boolean): ContentTransform {
    val ms = 420
    return if (forward) {
        ContentTransform(
            targetContentEnter = slideInHorizontally(tween(ms, easing = Emphasized)) { it } + fadeIn(tween(ms / 2)),
            initialContentExit = slideOutHorizontally(tween(ms, easing = Emphasized)) { -it / 4 } +
                scaleOut(tween(ms, easing = Emphasized), targetScale = 0.94f) + fadeOut(tween(ms), targetAlpha = 0.4f),
            targetContentZIndex = 1f,
        )
    } else {
        ContentTransform(
            targetContentEnter = slideInHorizontally(tween(ms, easing = Emphasized)) { -it / 4 } +
                scaleIn(tween(ms, easing = Emphasized), initialScale = 0.94f) + fadeIn(tween(ms), initialAlpha = 0.4f),
            initialContentExit = slideOutHorizontally(tween(ms, easing = Emphasized)) { it } + fadeOut(tween(ms, delayMillis = ms / 2)),
            targetContentZIndex = -1f,
        )
    }
}

@Composable
private fun MainTabs(
    vm: AppViewModel,
    tab: Tab,
    onTab: (Tab) -> Unit,
    tabStates: SaveableStateHolder,
    openCall: () -> Unit,
    push: (String) -> Unit,
) {
    val call by vm.call.collectAsStateWithLifecycle()
    val chats by vm.chats.collectAsStateWithLifecycle()
    val room by Graph.rooms.state.collectAsStateWithLifecycle()
    val invites by Graph.rooms.invites.collectAsStateWithLifecycle()
    val unread = chats?.sumOf { it.contact.unread } ?: 0
    BackHandler(enabled = tab != Tab.PEOPLE) { onTab(Tab.PEOPLE) }
    val openLab = { push(Routes.LAB) }
    val openRoom = { push(Routes.ROOM) }
    val rooms = rememberRoomLauncher(onIn = openRoom)

    Page(tab.mood) {
        ScreenScaffold(
            bottomBar = {
                FloatingTabBar(
                    items = Tab.entries.map { TabItem(it.label, it.icon, badge = if (it == Tab.PEOPLE) unread else 0) },
                    selected = tab.ordinal,
                    onSelect = { onTab(Tab.entries[it]) },
                )
            },
        ) { padding ->
            CompositionLocalProvider(LocalBottomBarSpace provides padding.calculateBottomPadding()) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .statusBarsPadding(),
                ) {
                    val current = call?.takeIf { it.phase != CallPhase.ENDED }
                    // The last value stays on screen while a bar slides away.
                    val shownCall = rememberLast(current)
                    AnimatedVisibility(
                        visible = tab != Tab.PEOPLE && current != null,
                        enter = fadeIn() + expandVertically(Springs.spatial()),
                        exit = fadeOut() + shrinkVertically(Springs.spatial()),
                    ) {
                        shownCall?.let { OngoingCallBar(it, openCall, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) }
                    }
                    val group = room?.takeIf { it.phase != RoomPhase.ENDED }
                    val shownGroup = rememberLast(group)
                    AnimatedVisibility(
                        visible = group != null,
                        enter = fadeIn() + expandVertically(Springs.spatial()),
                        exit = fadeOut() + shrinkVertically(Springs.spatial()),
                    ) {
                        shownGroup?.let { OngoingRoomBar(it, openRoom, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) }
                    }
                    // The newest invitation to a group call or ride (not the one you're in).
                    val invite = invites.lastOrNull { it.roomId != group?.roomId }
                    val shownInvite = rememberLast(invite)
                    AnimatedVisibility(
                        visible = invite != null,
                        enter = fadeIn() + expandVertically(Springs.spatial()),
                        exit = fadeOut() + shrinkVertically(Springs.spatial()),
                    ) {
                        shownInvite?.let {
                            Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
                                RoomInviteBanner(it, onJoin = { rooms.accept(it) })
                            }
                        }
                    }
                    // Friends whose rides you can follow.
                    val offers by Graph.live.offers.collectAsStateWithLifecycle()
                    val riding = offers.orEmpty().take(3)
                    val shownRiding = rememberLast(riding.ifEmpty { null })
                    AnimatedVisibility(
                        visible = riding.isNotEmpty() && (tab == Tab.PEOPLE || tab == Tab.RIDE),
                        enter = fadeIn() + expandVertically(Springs.spatial()),
                        exit = fadeOut() + shrinkVertically(Springs.spatial()),
                    ) {
                        LiveOfferBars(shownRiding.orEmpty(), onOpen = { push(Routes.live(it)) }, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
                    }
                    AnimatedContent(
                        targetState = tab,
                        transitionSpec = {
                            (fadeIn(tween(260, delayMillis = 70)) + scaleIn(tween(380, delayMillis = 40, easing = Emphasized), initialScale = 0.97f))
                                .togetherWith(fadeOut(tween(110)))
                        },
                        label = "tab",
                        modifier = Modifier.weight(1f),
                    ) { shownTab ->
                        val shownAt = remember { SystemClock.elapsedRealtime() }
                        CompositionLocalProvider(LocalScreenShownAt provides shownAt) {
                            tabStates.SaveableStateProvider(shownTab.name) {
                                when (shownTab) {
                                    Tab.PEOPLE ->
                                        if (vm.callingReady) {
                                            PeopleScreen(
                                                vm,
                                                openCall,
                                                onOpenAudio = { onTab(Tab.AUDIO) },
                                                onOpenChat = { push(Routes.chat(it)) },
                                                onAddPeople = { push(Routes.ADD) },
                                                onOpenRoom = openRoom,
                                            )
                                        } else {
                                            SetupScreen(
                                                pushReady = vm.pushReady,
                                                serverReady = vm.serverReady,
                                                onOpenAudio = { onTab(Tab.AUDIO) },
                                                onOpenLab = openLab,
                                            )
                                        }
                                    Tab.RIDE -> RideScreen(
                                        vm,
                                        onOpenContact = { push(Routes.contact(it)) },
                                        onOpenRoom = openRoom,
                                        onOpenLive = { push(Routes.LIVE_ME) },
                                        onOpenRides = { push(Routes.RIDES) },
                                        onOpenReport = { push(Routes.report(it)) },
                                    )
                                    Tab.AUDIO -> AudioScreen(vm, onOpenLab = openLab)
                                    Tab.SETTINGS -> SettingsScreen(
                                        vm,
                                        onOpenLab = openLab,
                                        onOpenTransfer = { push(Routes.TRANSFER) },
                                        onOpenRecordings = { push(Routes.RECORDINGS) },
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
