package com.audiorouter.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.audiorouter.Graph
import com.audiorouter.R
import com.audiorouter.chat.Contact
import com.audiorouter.data.LiveFollower
import com.audiorouter.live.Following
import com.audiorouter.live.LiveFollow
import com.audiorouter.live.Sharing
import com.audiorouter.ride.track.RideLine
import com.audiorouter.ride.track.RideText
import com.audiorouter.ride.track.TrackPoint
import com.audiorouter.rooms.Geo
import com.audiorouter.rooms.RoomPhase
import com.audiorouter.ui.design.GlassButton
import com.audiorouter.ui.design.GlassDialog
import com.audiorouter.ui.design.GlassIconButton
import com.audiorouter.ui.design.HeroButton
import com.audiorouter.ui.design.springClick
import com.audiorouter.ui.theme.CallGreen
import com.audiorouter.ui.theme.CallTheme
import com.audiorouter.ui.theme.HangUpRed
import com.audiorouter.ui.theme.WarningAmber
import com.audiorouter.ui.theme.avatarColor
import com.audiorouter.ui.theme.avatarColors
import com.audiorouter.ui.theme.tabular
import com.audiorouter.world.CameraRig
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/** A ride on the 3D map while it happens: yours ("me"), a friend's (its id) or everyone's in your group ride ("group"). */
@Composable
fun LiveScreen(which: String, vm: AppViewModel, onBack: () -> Unit, onOpenChat: (String) -> Unit, openCall: () -> Unit) {
    val appearance by Graph.appearance.state.collectAsStateWithLifecycle()
    MapScreenWindow()
    when (which) {
        "me" -> CallTheme(appearance = appearance) { MyLiveRide(vm, onBack) }
        "group" -> CallTheme(appearance = appearance) { GroupLiveRide(vm, onBack) }
        else -> {
            var name by rememberSaveable { mutableStateOf<String?>(null) }
            CallTheme(seed = name?.let(::avatarColor), appearance = appearance) {
                FriendLiveRide(which, vm, onName = { name = it }, onBack, onOpenChat, openCall)
            }
        }
    }
}

/** While a map fills the screen: the phone stays on, and the status bar's icons are light ([overMap]: the map is up there, too). */
@Composable
internal fun MapScreenWindow(keepOn: Boolean = true, overMap: Boolean = true) {
    val view = LocalView.current
    val activity = LocalActivity.current as? ComponentActivity
    DisposableEffect(view, keepOn) {
        val before = view.keepScreenOn
        if (keepOn) view.keepScreenOn = true
        onDispose { view.keepScreenOn = before }
    }
    DisposableEffect(activity, overMap) {
        val one = if (overMap) 1 else 0
        SystemBars.map(activity, top = one)
        onDispose { SystemBars.map(activity, top = -one) }
    }
    DisposableEffect(activity, keepOn) {
        val one = if (keepOn) 1 else 0
        SystemBars.map(activity, below = one)
        onDispose { SystemBars.map(activity, below = -one) }
    }
}

// ---------------------------------------------------------------- your own ride

@Composable
private fun MyLiveRide(vm: AppViewModel, onBack: () -> Unit) {
    val ride by Graph.ride.state.collectAsStateWithLifecycle()
    val recording by Graph.ride.recorder.current.collectAsStateWithLifecycle()
    val sharing by Graph.live.sharing.collectAsStateWithLifecycle()
    val name by vm.name.collectAsStateWithLifecycle()
    val summaries by vm.chats.collectAsStateWithLifecycle()
    val map = remember { WorldMapState() }
    var sharingOpen by rememberSaveable { mutableStateOf(false) }
    var ending by rememberSaveable { mutableStateOf(false) }

    // The ride is over: its report comes up by itself.
    val active by rememberUpdatedState(ride.active)
    LaunchedEffect(ride.active) {
        if (ride.active) return@LaunchedEffect
        delay(2_500)
        if (!active) onBack()
    }
    // Your rides aren't recorded: this one is while it's looked at here.
    LifecycleStartEffect(Unit) {
        if (Graph.live.sharing.value == null) Graph.ride.wantLine(true)
        onStopOrDispose { if (Graph.live.sharing.value == null) Graph.ride.wantLine(false) }
    }

    val line = recording?.line
    val color = avatarColor(name ?: "Me")
    val riders = remember(line, name, color) { listOfNotNull(line?.let { MapRider(ME, name ?: "You", it, color) }) }
    val numbers = rideNumbers(line, ride.startedAt.takeIf { it > 0 } ?: recording?.startedAt ?: 0L, running = ride.active)
    LiveContent(
        map = map,
        riders = riders,
        focus = ME,
        header = {
            LiveTitle(
                name = name ?: "You",
                title = "Your ride",
                status = when {
                    !ride.active -> "Ride over"
                    numbers.last == null -> "Waiting for GPS…"
                    map.late > 20_000 -> "No GPS for ${RideText.duration(map.late)}"
                    else -> sharingLine(sharing)
                },
                live = sharing?.online == true,
                dot = when (sharing?.online) {
                    null -> null
                    true -> HangUpRed
                    false -> WarningAmber
                },
            )
        },
        numbers = numbers,
        notice = when {
            !ride.active -> null
            !ride.locationReady -> "Allow location, so your ride can be shown."
            numbers.last == null -> "Waiting for the first position. It's quicker under the open sky."
            else -> null
        },
        onBack = onBack,
        actions = {
            val watching = sharing?.watching?.size ?: 0
            if (sharing == null) {
                HeroButton("Share live", onClick = { sharingOpen = true }, icon = R.drawable.ic_share, enabled = ride.active, modifier = Modifier.weight(1f))
            } else {
                GlassButton(
                    when (watching) {
                        0 -> "Shared with ${sharing?.followers?.size ?: 0}"
                        1 -> "1 watching"
                        else -> "$watching watching"
                    },
                    onClick = { sharingOpen = true },
                    icon = R.drawable.ic_visibility,
                    modifier = Modifier.weight(1f),
                )
            }
            GlassButton("End ride", onClick = { ending = true }, icon = R.drawable.ic_stop, color = EndRed, enabled = ride.active, modifier = Modifier.weight(1f))
        },
    )
    if (sharingOpen) {
        ShareLiveDialog(
            contacts = summaries.orEmpty().map { it.contact }.filter { !it.removed },
            onDismiss = { sharingOpen = false },
        )
    }
    if (ending) {
        GlassDialog(
            onDismissRequest = { ending = false },
            title = { Text("End the ride?") },
            text = { Text("Ride mode goes off" + (if (sharing != null) ", nobody can follow you any more" else "") + ", and your ride report opens.") },
            confirmButton = {
                TextButton(onClick = {
                    ending = false
                    Graph.ride.stop()
                }) { Text("End ride") }
            },
            dismissButton = { TextButton(onClick = { ending = false }) { Text("Ride on") } },
        )
    }
}

/** Who can see your ride right now, in a line. */
internal fun sharingLine(sharing: Sharing?): String {
    if (sharing == null) return "Only you can see this"
    if (!sharing.online) return "Live, connecting…"
    val watching = sharing.watching
    return when {
        watching.isEmpty() -> "Live, nobody is watching right now"
        watching.size == 1 -> "${watching[0].name} is watching"
        watching.size == 2 -> "${watching[0].name.substringBefore(' ')} and ${watching[1].name.substringBefore(' ')} are watching"
        else -> "${watching.size} people are watching"
    }
}

// ---------------------------------------------------------------- a friend's ride

@Composable
private fun FriendLiveRide(
    liveId: String,
    vm: AppViewModel,
    onName: (String) -> Unit,
    onBack: () -> Unit,
    onOpenChat: (String) -> Unit,
    openCall: () -> Unit,
) {
    // Null: still looking. Without a ride in it: it's over, or was never shared with this phone.
    val found by produceState<Found?>(null, liveId) { value = Found(Graph.live.follow(liveId)) }
    val follow = found?.follow
    if (follow == null) {
        Box(Modifier.fillMaxSize().background(MapNight), contentAlignment = Alignment.Center) {
            if (found == null) {
                CircularProgressIndicator(color = Color.White)
            } else {
                Column(
                    Modifier.padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    IconBubble(R.drawable.ic_ride, size = 64.dp)
                    Text("This ride is over", style = MaterialTheme.typography.titleLarge, color = Color.White)
                    GlassButton("Back", onClick = onBack)
                }
            }
        }
        return
    }
    LaunchedEffect(follow) { onName(follow.offer.name) }
    LifecycleStartEffect(follow) {
        follow.open()
        onStopOrDispose { follow.pause() }
    }
    val state by follow.state.collectAsStateWithLifecycle()
    val offer = follow.offer
    val map = remember { WorldMapState() }
    val callPerson = rememberCallLauncher(vm, openCall)
    val summaries by vm.chats.collectAsStateWithLifecycle()
    val contact = summaries?.firstOrNull { it.contact.uid == offer.uid }?.contact
    // The last stretch may be missing here, but the rider's phone says how far it was in the end.
    val totals by produceState<Pair<Int, Long>?>(null, offer, state.over) {
        if (state.over) Graph.chats.changes.onStart { emit(offer.uid) }.collect { value = Graph.chats.liveTotals(offer.liveId, offer.uid) ?: value }
    }
    val numbers = rideNumbers(follow.line, offer.startedAt, running = !state.over).let { n ->
        totals?.let { (metres, ms) -> n.copy(distanceM = metres.toDouble(), elapsedMs = ms) } ?: n
    }
    LaunchedEffect(state.over) {
        // The whole way once more, slowly from all sides.
        if (state.over && follow.line.size > 1) {
            map.show(CameraRig.Mode.ROUTE)
            map.post { camera.turntable = true }
        }
    }
    val color = avatarColor(offer.name)
    val ended = state.phase == Following.Phase.ENDED
    LiveContent(
        map = map,
        riders = remember(follow, ended, color) { listOf(MapRider(offer.uid, offer.name, follow.line, color, finished = ended)) },
        focus = offer.uid,
        header = {
            val live = state.phase == Following.Phase.LIVE && state.connected && state.riderOnline
            LiveTitle(
                name = offer.name,
                title = offer.name,
                status = followStatus(state, numbers.last, offer.name),
                live = live,
                dot = if (state.over) null else if (live) HangUpRed else WarningAmber,
            )
        },
        numbers = numbers,
        notice = when {
            state.phase == Following.Phase.NOT_INVITED -> "${offer.name} doesn't share this ride with you any more."
            ended && numbers.last == null -> "This ride is over."
            state.phase == Following.Phase.CONNECTING -> "Connecting…"
            state.caughtUp && numbers.last == null -> "Waiting for ${offer.name}'s first position…"
            else -> null
        },
        battery = state.battery,
        onBack = onBack,
        actions = {
            GlassButton(
                "Call",
                onClick = { contact?.let { callPerson(it.toPerson()) } },
                icon = R.drawable.ic_call,
                color = CallGreen,
                enabled = contact != null && !contact.removed,
                modifier = Modifier.weight(1f),
            )
            GlassButton("Message", onClick = { onOpenChat(offer.uid) }, icon = R.drawable.ic_chat, modifier = Modifier.weight(1f))
        },
    )
}

private class Found(val follow: LiveFollow?)

/** "Live", "No signal, last seen 3 min ago", … */
private fun followStatus(state: Following, last: TrackPoint?, name: String): String = when {
    state.phase == Following.Phase.ENDED -> "Ride over"
    state.phase == Following.Phase.NOT_INVITED -> "No longer shared with you"
    state.phase == Following.Phase.CONNECTING -> "Connecting…"
    !state.connected -> "Reconnecting…"
    !state.riderOnline -> {
        val ago = last?.let { System.currentTimeMillis() - it.t } ?: 0
        if (ago > 60_000) "No signal, last seen ${RideText.duration(ago)} ago" else "$name's phone has no signal"
    }
    else -> "Live"
}

// ---------------------------------------------------------------- the group ride

@Composable
private fun GroupLiveRide(vm: AppViewModel, onBack: () -> Unit) {
    val state by Graph.rooms.state.collectAsStateWithLifecycle()
    val recording by Graph.ride.recorder.current.collectAsStateWithLifecycle()
    val myName by vm.name.collectAsStateWithLifecycle()
    val s = state
    if (s == null || !s.isRide) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val map = remember { WorldMapState() }
    var focus by rememberSaveable { mutableStateOf(ME) }
    // Ride mode's own line is finer than what's sent to the group.
    val mine = recording?.line ?: s.myLine
    val shown = s.peers.filter { it.joined && it.position != null && it.line != null }
    val line = mine?.takeIf { s.sharing }
    // Two people can have the same colour elsewhere, but not here.
    val colors = avatarColors(listOfNotNull(line?.let { myName ?: "Me" }) + shown.map { it.name })
    val riders = listOfNotNull(line?.let { MapRider(ME, myName ?: "You", it, colors.first()) }) +
        shown.mapIndexed { i, p -> MapRider(p.uid, p.name, p.line!!, colors[if (line != null) i + 1 else i]) }
    val current = riders.firstOrNull { it.id == focus } ?: riders.firstOrNull()
    val numbers = rideNumbers(current?.line, current?.line?.first?.t ?: 0L, running = s.phase != RoomPhase.ENDED)
    LiveContent(
        map = map,
        riders = riders,
        focus = current?.id,
        header = {
            LiveTitle(
                name = current?.name ?: "Group",
                title = s.name ?: "Group ride",
                status = when (shown.size) {
                    0 -> "Nobody else shares where they are"
                    1 -> "With ${shown[0].name}"
                    else -> "With ${shown.size} others"
                },
                live = shown.isNotEmpty(),
                dot = if (shown.isEmpty()) null else HangUpRed,
                color = current?.color ?: avatarColor("Group"),
            )
        },
        numbers = numbers,
        notice = if (riders.isEmpty()) "Waiting for the first position…" else null,
        onBack = onBack,
        people = {
            for (r in riders) {
                val me = s.me
                val at = s.peers.firstOrNull { it.uid == r.id }?.position
                RiderChip(
                    r,
                    selected = r.id == current?.id,
                    detail = when {
                        r.id == ME -> "You"
                        me != null && at != null -> RideText.distance(Geo.distanceM(me.lat, me.lng, at.lat, at.lng))
                        else -> null
                    },
                ) {
                    focus = r.id
                    map.recenter()
                }
            }
        },
        actions = null,
    )
}

/** Someone in the group: tap to ride along with them. */
@Composable
internal fun RiderChip(rider: MapRider, selected: Boolean, detail: String?, onClick: () -> Unit) {
    Row(
        Modifier
            .springClick(
                pressed = 0.94f,
                onClickLabel = "Show ${rider.name}",
                surface = Modifier
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = if (selected) 0.22f else 0.08f))
                    .border(1.5.dp, if (selected) rider.color else Color.Transparent, CircleShape),
                onClick = onClick,
            )
            .semantics { this.selected = selected }
            .padding(start = 5.dp, end = 14.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Avatar(rider.name, size = 34.dp, color = rider.color)
        Column {
            Text(rider.name.substringBefore(' '), style = MaterialTheme.typography.labelLarge, color = Color.White, maxLines = 1)
            if (detail != null) Text(detail, style = MaterialTheme.typography.labelSmall.tabular(), color = Color.White.copy(alpha = 0.75f), maxLines = 1)
        }
    }
}

// ---------------------------------------------------------------- numbers

/** A ride's numbers at this moment. */
internal data class RideNumbers(
    val distanceM: Double = 0.0,
    val elapsedMs: Long = 0,
    val movingMs: Long = 0,
    val topMps: Double = 0.0,
    val startedAt: Long = 0,
    val last: TrackPoint? = null,
    val avgMovingMps: Double = 0.0,
    val over: Boolean = false,
)

@Composable
private fun rideNumbers(line: RideLine?, startedAt: Long, running: Boolean): RideNumbers {
    val totals = line?.totals?.collectAsState()?.value
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running) {
        while (running) {
            now = System.currentTimeMillis()
            delay(1_000 - now % 1_000)
        }
    }
    val last = remember(line, totals?.points) { line?.last }
    val until = maxOf(if (running) now else 0L, last?.t ?: 0L)
    return RideNumbers(
        distanceM = totals?.distanceM ?: 0.0,
        elapsedMs = if (startedAt > 0) (until - startedAt).coerceAtLeast(0) else 0L,
        movingMs = totals?.movingMs ?: 0L,
        topMps = totals?.topMps ?: 0.0,
        startedAt = startedAt,
        last = last,
        avgMovingMps = totals?.takeIf { it.movingMs >= 10_000 }?.let { it.distanceM / (it.movingMs / 1000.0) } ?: 0.0,
        over = !running && last != null,
    )
}

// ---------------------------------------------------------------- sharing

/** Choosing who may follow; once it's shared: who does, and stopping it. */
@Composable
internal fun ShareLiveDialog(contacts: List<Contact>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val sharing by Graph.live.sharing.collectAsStateWithLifecycle()
    var adding by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    // Goes on when this dialog is closed.
    fun share(uids: List<String>) {
        busy = true
        Graph.appScope.launch {
            val problem = Graph.live.share(uids)
            busy = false
            adding = false
            if (problem == null) {
                val names = Graph.live.sharing.value?.followers?.filter { it.uid in uids }?.joinToString { it.name }
                context.applicationContext.toast("Your ride is live for ${names?.ifEmpty { null } ?: "them"}")
                onDismiss()
            } else {
                context.applicationContext.toast(problem)
            }
        }
    }
    val s = sharing
    when {
        busy -> GlassDialog(
            onDismissRequest = onDismiss,
            title = { Text("Sharing your ride…") },
            text = {
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text("Hide") } },
        )
        s == null || adding -> PickPeopleDialog(
            title = if (s == null) "Share your ride live" else "Who else may follow?",
            confirm = "Share",
            contacts = contacts.filter { c -> c.key != null && s?.followers.orEmpty().none { it.uid == c.uid } },
            initial = if (s == null) Graph.ride.prefs.current.liveWith else emptyList(),
            note = if (s == null) "They see your ride on the 3D map: where you are, how fast, and the way since the start. Only the people you pick, and only until the ride ends." else null,
            max = MAX_FOLLOWERS - (s?.followers?.size ?: 0),
            onConfirm = { uids, _ -> share(uids) },
            onDismiss = { if (adding) adding = false else onDismiss() },
        )
        else -> GlassDialog(
            onDismissRequest = onDismiss,
            title = { Text("Your ride is live") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    s.followers.forEach { FollowerRow(it) }
                    if (s.followers.isEmpty()) Text("Nobody can follow it any more.", style = MaterialTheme.typography.bodyMedium)
                    ActionRow(icon = R.drawable.ic_person_add, title = "Add people", subtitle = null, onClick = { adding = true })
                    ActionRow(
                        icon = R.drawable.ic_stop,
                        title = "Stop sharing",
                        subtitle = "The ride itself goes on.",
                        onClick = {
                            Graph.live.stop()
                            onDismiss()
                        },
                    )
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        )
    }
}

@Composable
private fun FollowerRow(f: LiveFollower) {
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Avatar(f.name, size = 36.dp)
        Column(Modifier.weight(1f)) {
            Text(f.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (f.watching) "Watching now" else "Can follow",
                style = MaterialTheme.typography.bodySmall,
                color = if (f.watching) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        GlassIconButton(R.drawable.ic_close, "Stop sharing with ${f.name}", size = 38.dp) {
            Graph.appScope.launch { Graph.live.remove(f.uid)?.let { context.applicationContext.toast(it) } }
        }
    }
}

internal const val ME = "me"

/** How many can follow one ride (the server's rule). */
private const val MAX_FOLLOWERS = 20

private val EndRed = Color(0xFFFF8A8A)
