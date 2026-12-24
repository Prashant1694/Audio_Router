package com.audiorouter.ui

import android.Manifest
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.audiorouter.Graph
import com.audiorouter.R
import com.audiorouter.audio.AudioEndpoint
import com.audiorouter.audio.kind
import com.audiorouter.call.RouteStatus
import com.audiorouter.chat.Contact
import com.audiorouter.data.RoomView
import com.audiorouter.ride.Locator
import com.audiorouter.rooms.Geo
import com.audiorouter.rooms.LinkState
import com.audiorouter.rooms.RoomInvite
import com.audiorouter.rooms.RoomPeer
import com.audiorouter.rooms.RoomPhase
import com.audiorouter.rooms.RoomPosition
import com.audiorouter.rooms.RoomState
import com.audiorouter.ui.design.GlassDialog
import com.audiorouter.ui.design.GlassLevel
import com.audiorouter.ui.design.GlassMenu
import com.audiorouter.ui.design.GlassMenuItem
import com.audiorouter.ui.design.GlassToggle
import com.audiorouter.ui.design.GlassTopBar
import com.audiorouter.ui.design.HeroButton
import com.audiorouter.ui.design.PulseRings
import com.audiorouter.ui.design.ScreenScaffold
import com.audiorouter.ui.design.Springs
import com.audiorouter.ui.design.StatusDot
import com.audiorouter.ui.design.frosted
import com.audiorouter.ui.design.glass
import com.audiorouter.ui.design.glassFill
import com.audiorouter.ui.theme.CallGreen
import com.audiorouter.ui.theme.HangUpBrush
import com.audiorouter.ui.theme.HangUpRed
import com.audiorouter.ui.theme.LocalDarkTheme
import com.audiorouter.ui.theme.LocalEffects
import com.audiorouter.ui.theme.avatarColor
import com.audiorouter.ui.theme.tabular
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The group call or ride you're in: who's there and talking, where they are (rides), mute, leave. */
@Composable
fun RoomScreen(vm: AppViewModel, onBack: () -> Unit, onOpenMap: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by Graph.rooms.state.collectAsStateWithLifecycle()
    val route by Graph.calls.route.collectAsStateWithLifecycle()
    val summaries by vm.chats.collectAsStateWithLifecycle()
    var inviting by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }

    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.any { it }) Graph.rooms.setSharing(true)?.let { context.toast(it) } else context.toast("Sharing where you are needs location access.")
    }

    val s = state
    if (s == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val what = if (s.isRide) "ride" else "call"

    RoomContent(
        s = s,
        route = route,
        onBack = onBack,
        onInvite = { inviting = true },
        onMute = { Graph.rooms.setMuted(it) },
        onShare = { on ->
            if (on && !Locator.hasPermission(context)) {
                locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            } else {
                Graph.rooms.setSharing(on)?.let { context.toast(it) }
            }
        },
        onLeave = { confirmLeave = true },
        onChooseInput = { Graph.calls.chooseInput(it) },
        onChooseOutput = { Graph.calls.chooseOutput(it) },
        onOpenMap = onOpenMap,
    )

    if (inviting) {
        val contacts = summaries.orEmpty().map { it.contact }.filter { !it.removed }
        val already = s.peers.map { it.uid }.toSet()
        PickPeopleDialog(
            title = "Invite to the $what",
            confirm = "Invite",
            contacts = contacts.filter { it.uid !in already },
            // A group has at most 10 people, you included.
            max = (MAX_GROUP - 1 - s.peers.size).coerceAtLeast(0),
            onConfirm = { uids, _ ->
                inviting = false
                scope.launch { Graph.rooms.invite(uids)?.let { context.toast(it) } }
            },
            onDismiss = { inviting = false },
        )
    }
    if (confirmLeave) {
        GlassDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("Leave the group $what?") },
            text = { Text("The others carry on without you. You can join again from their invitation while it lasts.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmLeave = false
                    Graph.rooms.leave()
                }) { Text("Leave") }
            },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("Stay") } },
        )
    }
}

/** The room's page, drawn from its state (the screen above wires it to the app). */
@Composable
internal fun RoomContent(
    s: RoomState,
    route: RouteStatus,
    onBack: () -> Unit,
    onInvite: () -> Unit,
    onMute: (Boolean) -> Unit,
    onShare: (Boolean) -> Unit,
    onLeave: () -> Unit,
    onChooseInput: (String) -> Unit,
    onChooseOutput: (String) -> Unit,
    onOpenMap: () -> Unit = {},
) {
    val scroll = rememberScrollState()
    val scrolled by remember { derivedStateOf { scroll.value > 0 } }
    ScreenScaffold(
        topBar = { GlassTopBar(roomTitle(s), onBack = onBack, solid = scrolled) },
        bottomBar = { RoomDock(s, onMute, onShare, onLeave) },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(
                    start = 16.dp,
                    end = 16.dp,
                    top = padding.calculateTopPadding() + 4.dp,
                    bottom = padding.calculateBottomPadding() + 16.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (s.isRide) {
                StatusLine(s, Modifier.align(Alignment.CenterHorizontally))
                RadarCard(s, onShare, onOpenMap)
            } else {
                GroupHero(s)
            }
            SectionHeader("People")
            CardColumn {
                if (s.peers.isEmpty()) {
                    Text(
                        "Nobody else yet. Invite people to join.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                s.peers.forEachIndexed { i, peer ->
                    if (i > 0) RowDivider()
                    PeerRow(peer, s)
                }
                if (s.phase != RoomPhase.ENDED) {
                    RowDivider(inset = if (s.peers.isEmpty()) 16.dp else 72.dp)
                    ActionRow(
                        icon = R.drawable.ic_person_add,
                        title = "Invite more people",
                        subtitle = "Up to 6 can be in at once",
                        onClick = onInvite,
                    )
                }
            }
            SectionHeader("Your devices")
            DevicesCard(
                route.inputs,
                route.input ?: route.actualInput,
                route.outputs,
                route.output ?: route.actualOutput,
                onChooseInput,
                onChooseOutput,
            )
            if (s.lowData) Footnote("Using less data (Settings): voices are a little less full.")
        }
    }
}

/** Calls: everyone's faces, overlapping, the ones talking ringed in green; and how long it's been. */
@Composable
private fun GroupHero(s: RoomState) {
    val people = s.peers.sortedByDescending { it.joined }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 16.dp, bottom = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        AvatarStack(people)
        if (people.isNotEmpty()) {
            Text(
                namesLine(people),
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        StatusLine(s)
    }
}

/** "Meera", "Meera and Aarav", "Meera, Aarav and 3 more". */
private fun namesLine(peers: List<RoomPeer>): String {
    val names = peers.map { it.name.trim().substringBefore(' ') }
    return when (names.size) {
        0 -> ""
        1 -> names[0]
        2 -> "${names[0]} and ${names[1]}"
        3 -> "${names[0]}, ${names[1]} and ${names[2]}"
        else -> "${names[0]}, ${names[1]} and ${names.size - 2} more"
    }
}

@Composable
private fun AvatarStack(peers: List<RoomPeer>) {
    if (peers.isEmpty()) {
        PulseRings(MaterialTheme.colorScheme.primary, Modifier.size(76.dp), reach = 0.35f) {
            Box(
                Modifier
                    .size(76.dp)
                    .glass(CircleShape, GlassLevel.Card),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(R.drawable.ic_people), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(34.dp))
            }
        }
        return
    }
    val shown = peers.take(MAX_FACES)
    val extra = peers.size - shown.size
    val rim = glassFill(GlassLevel.Solid)
    Row(horizontalArrangement = Arrangement.spacedBy((-18).dp), verticalAlignment = Alignment.CenterVertically) {
        shown.forEach { p ->
            val ring by animateColorAsState(if (p.talking) CallGreen else rim, Springs.effect(), label = "faceRing")
            val grow by animateFloatAsState(if (p.talking) 1.08f else 1f, Springs.bouncy(), label = "faceGrow")
            PulseRings(
                CallGreen,
                Modifier
                    .size(FACE)
                    .zIndex(if (p.talking) 1f else 0f),
                active = p.talking,
                rings = 2,
                periodMs = 1500,
                reach = 0.25f,
            ) {
                Avatar(
                    p.name,
                    Modifier
                        .graphicsLayer {
                            scaleX = grow
                            scaleY = grow
                            alpha = if (p.joined) 1f else 0.45f
                        }
                        .border(3.dp, ring, CircleShape),
                    size = FACE,
                )
            }
        }
        if (extra > 0) {
            Box(
                Modifier
                    .size(FACE)
                    .glass(CircleShape, GlassLevel.Solid, shadow = false),
                contentAlignment = Alignment.Center,
            ) {
                Text("+$extra", style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

/** "With Meera · 12:31", "Joining…", "Reconnecting…", or why it ended, on a glass pill. */
@Composable
private fun StatusLine(s: RoomState, modifier: Modifier = Modifier) {
    val now = rememberElapsed()
    val colors = MaterialTheme.colorScheme
    val here = s.peers.count { it.joined }
    val ended = s.phase == RoomPhase.ENDED
    val text = when {
        ended -> s.endReason ?: "It's over"
        s.phase == RoomPhase.JOINING -> "Joining…"
        !s.online -> "Reconnecting to the server… (the voices carry on)"
        else -> {
            val time = s.joinedAt?.let { " · " + clockText(now - it) }.orEmpty()
            when (here) {
                0 -> "Waiting for the others$time"
                1 -> "With ${s.peers.first { it.joined }.name}$time"
                else -> "With $here others$time"
            }
        }
    }
    Row(
        modifier
            .glass(CircleShape, GlassLevel.Card, shadow = false)
            .padding(start = 10.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        when {
            s.phase == RoomPhase.JOINING -> CircularProgressIndicator(
                Modifier
                    .padding(horizontal = 4.dp)
                    .size(14.dp),
                strokeWidth = 2.dp,
            )
            ended -> StatusDot(colors.error, size = 8.dp)
            !s.online -> StatusDot(colors.tertiary, size = 8.dp, pulse = true)
            else -> StatusDot(CallGreen, size = 8.dp, pulse = here > 0)
        }
        Text(
            text,
            style = MaterialTheme.typography.titleSmall.tabular(),
            color = if (ended) colors.error else colors.onSurface,
        )
    }
}

/** Someone in the group: talking (green rings), muted, connecting…, and on rides how far and which way. */
@Composable
private fun PeerRow(peer: RoomPeer, s: RoomState) {
    val now = rememberWallClock()
    val colors = MaterialTheme.colorScheme
    val (status, dot) = when {
        !peer.joined -> "Invited, not in yet" to colors.outline
        peer.link == LinkState.CONNECTING || peer.link == null -> "Connecting…" to colors.tertiary
        peer.link == LinkState.RECONNECTING -> "Reconnecting…" to colors.error
        peer.talking -> "Talking" to CallGreen
        peer.muted -> "Muted" to colors.outline
        else -> "Connected" to CallGreen.copy(alpha = 0.6f)
    }
    val statusColor = when {
        peer.talking -> CallGreen
        peer.link == LinkState.RECONNECTING -> colors.error
        else -> colors.onSurfaceVariant
    }
    val where = positionText(peer.position, s.me, now)
    val ring by animateColorAsState(if (peer.talking) CallGreen else Color.Transparent, Springs.effect(), label = "talkRing")
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PulseRings(CallGreen, Modifier.size(48.dp), active = peer.talking, rings = 2, periodMs = 1400, reach = 0.22f) {
            Avatar(
                peer.name,
                Modifier
                    .graphicsLayer { alpha = if (peer.joined) 1f else 0.5f }
                    .border(2.5.dp, ring, CircleShape)
                    .padding(4.dp),
                size = 40.dp,
            )
        }
        Column(Modifier.weight(1f)) {
            Text(
                peer.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (peer.joined) colors.onSurface else colors.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(dot, size = 6.dp, pulse = peer.talking)
                Text(status, style = MaterialTheme.typography.bodySmall, color = statusColor)
            }
            if (where != null) Text(where, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        if (peer.muted && peer.joined) {
            Box(
                Modifier
                    .size(34.dp)
                    .glass(CircleShape, GlassLevel.Clear, shadow = false),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(R.drawable.ic_mic_off), contentDescription = "Muted", tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** "1.2 km ahead · 42 km/h · 1 min ago". */
private fun positionText(pos: RoomPosition?, me: RoomPosition?, nowMs: Long): String? {
    pos ?: return null
    val parts = mutableListOf<String>()
    if (me != null) {
        val d = Geo.distanceM(me.lat, me.lng, pos.lat, pos.lng)
        val b = Geo.bearingDeg(me.lat, me.lng, pos.lat, pos.lng)
        val heading = headingOf(me)
        parts += if (d < NEAR_M) {
            "Right by you"
        } else if (heading != null) {
            "${Geo.distanceText(d)} ${Geo.sideText(Geo.relativeDeg(b, heading))}"
        } else {
            "${Geo.distanceText(d)} ${Geo.compassText(b)}"
        }
    }
    pos.speedMps?.takeIf { it >= 1f }?.let { parts += "${(it * 3.6f).roundToInt()} km/h" }
    val age = (nowMs - pos.atMs).coerceAtLeast(0)
    if (age > STALE_MS) parts += "${age / 60_000} min ago"
    return parts.joinToString(" · ").ifEmpty { null }
}

/** Your heading while you're moving (the radar turns so it points up), else null (north up). */
private fun headingOf(me: RoomPosition): Double? = me.bearing?.takeIf { (me.speedMps ?: 0f) >= MOVING_MPS }?.toDouble()

/** Rides: the radar while you share where you are, or why there's none and how to start. */
@Composable
private fun RadarCard(s: RoomState, onShare: (Boolean) -> Unit, onOpenMap: () -> Unit) {
    CardColumn {
        AnimatedContent(
            targetState = s.sharing,
            transitionSpec = {
                fadeIn(tween(240, delayMillis = 60)).togetherWith(fadeOut(tween(60)))
                    .using(SizeTransform(clip = false) { _, _ -> Springs.spatial() })
            },
            label = "radar",
        ) { sharing ->
            if (sharing) {
                Column {
                    Radar(s, Modifier.padding(12.dp))
                    ActionRow(
                        icon = R.drawable.ic_map,
                        title = "See everyone on the 3D map",
                        subtitle = "Ride along with each of them",
                        onClick = onOpenMap,
                        chevron = true,
                    )
                }
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    IconBubble(R.drawable.ic_place, size = 52.dp)
                    Text("You're not sharing where you are", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                    Text(
                        "Share it to see everyone on the radar, and to let them see you. It only goes to the people in this ride, and stops when you leave.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    if (s.phase != RoomPhase.ENDED) {
                        HeroButton("Share where I am", onClick = { onShare(true) }, icon = R.drawable.ic_place, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
        }
    }
}

/**
 * Everyone around you: you in the middle; up is where you're heading while you move (north
 * when you're stopped). Rings show the distance; a slow sweep goes round while there's motion to spare.
 */
@Composable
private fun Radar(s: RoomState, modifier: Modifier = Modifier) {
    val me = s.me
    val now = rememberWallClock()
    val measurer = rememberTextMeasurer()
    val colors = MaterialTheme.colorScheme
    val dark = LocalDarkTheme.current
    val label = MaterialTheme.typography.labelSmall.copy(color = colors.onSurfaceVariant)
    val nameStyle = MaterialTheme.typography.labelMedium.copy(color = colors.onSurface, fontWeight = FontWeight.Medium)
    val initialStyle = TextStyle(color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    val tag = glassFill(GlassLevel.Solid)
    val others = s.peers.filter { it.joined && it.position != null }
    val heading = me?.let(::headingOf)
    val sweep = if (LocalEffects.current.ambient && me != null) {
        rememberInfiniteTransition(label = "sweep").animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(5200, easing = LinearEasing)),
            label = "angle",
        )
    } else {
        null
    }
    val dash = remember { PathEffect.dashPathEffect(floatArrayOf(8f, 12f)) }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val c = center
                val radius = size.minDimension / 2 * 0.86f
                val points = if (me == null) {
                    emptyList()
                } else {
                    others.map { p ->
                        val pos = p.position!!
                        Triple(p, Geo.distanceM(me.lat, me.lng, pos.lat, pos.lng), Geo.bearingDeg(me.lat, me.lng, pos.lat, pos.lng))
                    }
                }
                val range = Geo.rangeFor(points.maxOfOrNull { it.second } ?: 0.0)

                // A glow from the middle, the sweep, then the distance rings and cross.
                drawCircle(
                    Brush.radialGradient(
                        listOf(colors.primary.copy(alpha = if (dark) 0.24f else 0.15f), colors.primary.copy(alpha = 0.03f)),
                        center = c,
                        radius = radius,
                    ),
                    radius = radius,
                    center = c,
                )
                if (sweep != null) {
                    rotate(sweep.value, pivot = c) {
                        drawCircle(
                            Brush.sweepGradient(0f to Color.Transparent, 0.8f to Color.Transparent, 1f to colors.primary.copy(alpha = 0.3f), center = c),
                            radius = radius,
                            center = c,
                        )
                    }
                }
                for (i in 1..3) {
                    drawCircle(
                        colors.outline.copy(alpha = if (i == 3) 0.45f else 0.28f),
                        radius = radius * i / 3,
                        center = c,
                        style = Stroke(1.dp.toPx(), pathEffect = if (i == 3) null else dash),
                    )
                }
                val cross = colors.outline.copy(alpha = 0.16f)
                drawLine(cross, Offset(c.x - radius, c.y), Offset(c.x + radius, c.y), strokeWidth = 1.dp.toPx())
                drawLine(cross, Offset(c.x, c.y - radius), Offset(c.x, c.y + radius), strokeWidth = 1.dp.toPx())
                val rangeText = measurer.measure(Geo.distanceText(range), label)
                drawText(rangeText, topLeft = Offset(c.x + 6.dp.toPx(), c.y - radius + 2.dp.toPx()))

                // North, wherever it is with the radar turned.
                val north = Math.toRadians(-(heading ?: 0.0))
                val n = measurer.measure("N", label.copy(fontWeight = FontWeight.Bold, color = colors.primary))
                val nx = c.x + (sin(north) * (radius + 12.dp.toPx())).toFloat()
                val ny = c.y - (cos(north) * (radius + 12.dp.toPx())).toFloat()
                drawText(n, topLeft = Offset(nx - n.size.width / 2f, ny - n.size.height / 2f))

                // You.
                drawCircle(colors.primary.copy(alpha = 0.18f), radius = 17.dp.toPx(), center = c)
                if (heading != null) {
                    val tip = 11.dp.toPx()
                    val path = Path().apply {
                        moveTo(c.x, c.y - tip)
                        lineTo(c.x + tip * 0.7f, c.y + tip * 0.7f)
                        lineTo(c.x, c.y + tip * 0.3f)
                        lineTo(c.x - tip * 0.7f, c.y + tip * 0.7f)
                        close()
                    }
                    drawPath(path, Color.White, style = Stroke(3.dp.toPx()))
                    drawPath(path, colors.primary)
                } else {
                    drawCircle(Color.White, radius = 9.dp.toPx(), center = c)
                    drawCircle(colors.primary, radius = 7.dp.toPx(), center = c)
                }

                val dotR = 15.dp.toPx()
                for ((p, d, b) in points) {
                    val angle = Math.toRadians(b - (heading ?: 0.0))
                    val r = (d / range).coerceAtMost(1.0) * radius
                    val at = Offset(c.x + (sin(angle) * r).toFloat(), c.y - (cos(angle) * r).toFloat())
                    val stale = now - p.position!!.atMs > STALE_MS
                    val fade = if (stale) 0.45f else 1f
                    drawCircle(Color.Black.copy(alpha = 0.16f * fade), radius = dotR + 2.dp.toPx(), center = at + Offset(0f, 2.dp.toPx()))
                    if (p.talking) drawCircle(CallGreen, radius = dotR + 6.dp.toPx(), center = at, style = Stroke(3.dp.toPx()))
                    drawCircle(Color.White.copy(alpha = fade), radius = dotR + 2.dp.toPx(), center = at)
                    drawCircle(avatarColor(p.name).copy(alpha = fade), radius = dotR, center = at)
                    val initial = measurer.measure(p.name.trim().take(1).uppercase(), initialStyle)
                    drawText(initial, topLeft = Offset(at.x - initial.size.width / 2f, at.y - initial.size.height / 2f))
                    val name = measurer.measure(p.name.trim().substringBefore(' ').take(12), nameStyle)
                    val w = name.size.width + 12.dp.toPx()
                    val h = name.size.height + 4.dp.toPx()
                    val top = at.y + dotR + 6.dp.toPx()
                    drawRoundRect(tag, topLeft = Offset(at.x - w / 2f, top), size = Size(w, h), cornerRadius = CornerRadius(h / 2f))
                    drawText(name, topLeft = Offset(at.x - name.size.width / 2f, top + 2.dp.toPx()))
                }
            }
            if (me == null) {
                Text(
                    "Finding where you are…",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .glass(CircleShape, GlassLevel.Solid, shadow = false)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
        val waiting = s.peers.count { it.joined && it.position == null }
        if (me != null && waiting > 0) {
            Footnote(
                if (waiting == 1) {
                    "${s.peers.first { it.joined && it.position == null }.name} isn't sharing where they are."
                } else {
                    "$waiting people aren't sharing where they are."
                },
            )
        }
    }
}

/** Mic and sound for the group, changeable on the spot. */
@Composable
private fun DevicesCard(
    inputs: List<AudioEndpoint>,
    input: AudioEndpoint?,
    outputs: List<AudioEndpoint>,
    output: AudioEndpoint?,
    onChooseInput: (String) -> Unit,
    onChooseOutput: (String) -> Unit,
) {
    CardColumn {
        DevicePicker("Mic", R.drawable.ic_mic, inputs, input, onChooseInput)
        RowDivider()
        DevicePicker("Sound", R.drawable.ic_headset, outputs, output, onChooseOutput)
    }
}

@Composable
private fun DevicePicker(role: String, icon: Int, devices: List<AudioEndpoint>, chosen: AudioEndpoint?, onChoose: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        ActionRow(
            icon = chosen?.kind?.icon ?: icon,
            title = chosen?.shortName ?: "Phone's choice",
            subtitle = role,
            onClick = { open = true },
            enabled = devices.isNotEmpty(),
            chevron = true,
        )
        GlassMenu(expanded = open, onDismissRequest = { open = false }, offset = DpOffset(16.dp, 0.dp)) {
            devices.forEach { device ->
                val picked = device.key == chosen?.key
                GlassMenuItem(
                    text = device.shortName,
                    icon = if (picked) R.drawable.ic_check else device.kind.icon,
                    color = if (picked) MaterialTheme.colorScheme.primary else Color.Unspecified,
                    onClick = {
                        open = false
                        onChoose(device.key)
                    },
                )
            }
        }
    }
}

/** The floating glass dock at the bottom: mute, share where you are (rides), and leave. */
@Composable
private fun RoomDock(state: RoomState, onMute: (Boolean) -> Unit, onShare: (Boolean) -> Unit, onLeave: () -> Unit) {
    val live = state.phase != RoomPhase.ENDED
    val shape = RoundedCornerShape(32.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .dropShadow(shape, Shadow(radius = 24.dp, color = Color.Black, offset = DpOffset(0.dp, 8.dp), alpha = 0.16f))
                .frosted(shape, GlassLevel.Bar)
                .padding(horizontal = 18.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DockToggle(
                icon = R.drawable.ic_mic,
                checkedIcon = R.drawable.ic_mic_off,
                label = if (state.muted) "Muted" else "Mute",
                description = "Mute",
                checked = state.muted,
                enabled = live,
                onChange = onMute,
            )
            if (state.isRide) {
                DockToggle(
                    icon = R.drawable.ic_place,
                    label = if (state.sharing) "Sharing" else "Location",
                    description = "Share where you are",
                    checked = state.sharing,
                    enabled = live,
                    onChange = onShare,
                )
            }
            Spacer(Modifier.weight(1f))
            HeroButton(
                "Leave",
                onClick = onLeave,
                icon = R.drawable.ic_call_end,
                enabled = live,
                brush = HangUpBrush,
                glow = HangUpRed,
            )
        }
    }
}

@Composable
private fun DockToggle(
    @DrawableRes icon: Int,
    label: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
    @DrawableRes checkedIcon: Int = icon,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        GlassToggle(icon, description, checked, onChange, size = 50.dp, enabled = enabled, checkedIcon = checkedIcon)
        Text(label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.clearAndSetSemantics { })
    }
}

/** Choose people (contacts) with checkboxes; optionally a name for the group. */
@Composable
fun PickPeopleDialog(
    title: String,
    confirm: String,
    contacts: List<Contact>,
    /** The uids picked, and the name typed (null without [nameField], or left empty). */
    onConfirm: (uids: List<String>, name: String?) -> Unit,
    onDismiss: () -> Unit,
    nameField: Boolean = false,
    max: Int = 9,
    /** Picked already when it opens. */
    initial: List<String> = emptyList(),
    note: String? = null,
) {
    var picked by rememberSaveable { mutableStateOf(initial.filter { uid -> contacts.any { it.uid == uid } }.take(max)) }
    var name by rememberSaveable { mutableStateOf("") }
    GlassDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (note != null) Text(note, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 8.dp))
                if (nameField) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(40) },
                        label = { Text("Name (optional)") },
                        singleLine = true,
                        shape = MaterialTheme.shapes.medium,
                        colors = glassFieldColors(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                    )
                }
                if (contacts.isEmpty()) {
                    Text("No one to add. Add people first, on the People tab.", style = MaterialTheme.typography.bodyMedium)
                }
                contacts.forEach { c ->
                    val checked = c.uid in picked
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(enabled = checked || picked.size < max) {
                                picked = if (checked) picked - c.uid else picked + c.uid
                            }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Avatar(c.name, size = 32.dp)
                        Text(c.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Checkbox(checked = checked, onCheckedChange = null)
                    }
                }
                if (picked.size >= max) Footnote("That's the most for one group.")
            }
        },
        confirmButton = {
            TextButton(
                enabled = picked.isNotEmpty(),
                onClick = { onConfirm(picked, name.trim().ifEmpty { null }.takeIf { nameField }) },
            ) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** "Rahul asks you to ride together": Join / Not now. */
@Composable
fun RoomInviteBanner(invite: RoomInvite, onJoin: () -> Unit) {
    InfoBanner(
        title = if (invite.isRide) "${invite.fromName} asks you to ride together" else "Group call from ${invite.fromName}",
        text = invite.name ?: if (invite.isRide) "Talk on the way and see where everyone is." else "Join to talk with everyone.",
        tone = Tone.INFO,
    ) {
        HeroButton("Join", onClick = onJoin, contentPadding = PaddingValues(horizontal = 22.dp, vertical = 10.dp))
        BannerTextButton("Not now") { Graph.rooms.dismissInvite(invite.roomId) }
    }
}

/** Over the tabs while you're in a group call or ride: tap to go back to it. */
@Composable
fun OngoingRoomBar(state: RoomState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val here = state.peers.count { it.joined }
    val status = buildString {
        append(
            when {
                state.phase == RoomPhase.JOINING -> "Joining…"
                here == 0 -> "Waiting for the others"
                here == 1 -> "With ${state.peers.first { it.joined }.name}"
                else -> "With $here others"
            },
        )
        if (state.muted) append(" · You're muted")
    }
    LiveBar(
        icon = if (state.isRide) R.drawable.ic_ride else R.drawable.ic_people,
        title = roomTitle(state),
        status = status,
        onClick = onClick,
        modifier = modifier,
    )
}

/** "Group ride: Sunday breakfast", or just "Group ride". */
fun roomTitle(state: RoomState): String {
    val what = if (state.isRide) "Group ride" else "Group call"
    return state.name?.let { "$what: $it" } ?: what
}

/**
 * Starts or joins a group call or ride, asking for the microphone first if needed. Returns
 * functions to start one ([RoomView.KIND_RIDE] or [RoomView.KIND_CALL], with uids and a
 * name) and to accept an invitation; [onIn] runs once you're in.
 */
@Composable
fun rememberRoomLauncher(onIn: () -> Unit): RoomLauncher {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val opened by rememberUpdatedState(onIn)
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val run = pending
        pending = null
        if (result[Manifest.permission.RECORD_AUDIO] == true) run?.invoke() else context.toast("Group calls and rides need the microphone.")
    }
    fun withMic(block: () -> Unit) {
        if (context.isGranted(Manifest.permission.RECORD_AUDIO)) {
            block()
        } else {
            pending = block
            mic.launch(callPermissions().toTypedArray())
        }
    }
    return remember {
        RoomLauncher(
            start = { kind, uids, name ->
                withMic {
                    scope.launch {
                        val problem = Graph.rooms.create(kind, name, uids)
                        if (problem != null) context.toast(problem) else opened()
                    }
                }
            },
            accept = { invite ->
                withMic {
                    val problem = Graph.rooms.accept(invite)
                    if (problem != null) context.toast(problem) else opened()
                }
            },
        )
    }
}

class RoomLauncher(
    val start: (kind: String, uids: List<String>, name: String?) -> Unit,
    val accept: (RoomInvite) -> Unit,
)

/** SystemClock.elapsedRealtime(), every second. */
@Composable
private fun rememberElapsed(): Long {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            now = SystemClock.elapsedRealtime()
        }
    }
    return now
}

/** System.currentTimeMillis(), every few seconds (how old positions are). */
@Composable
private fun rememberWallClock(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(5000)
            now = System.currentTimeMillis()
        }
    }
    return now
}

private fun clockText(ms: Long): String {
    val seconds = (ms / 1000).coerceAtLeast(0)
    return if (seconds >= 3600) {
        String.format(java.util.Locale.US, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    } else {
        String.format(java.util.Locale.US, "%d:%02d", seconds / 60, seconds % 60)
    }
}

private const val MAX_GROUP = 10
private const val MAX_FACES = 4
private val FACE = 68.dp
private const val STALE_MS = 2 * 60_000L
private const val NEAR_M = 30.0
private const val MOVING_MPS = 2f
