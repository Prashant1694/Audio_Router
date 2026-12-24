package com.audiorouter.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.audiorouter.Graph
import com.audiorouter.R
import com.audiorouter.chat.Contact
import com.audiorouter.ride.track.RideEvent
import com.audiorouter.ride.track.RideLine
import com.audiorouter.ride.track.RideRecord
import com.audiorouter.ride.track.RideReport
import com.audiorouter.ride.track.RideStats
import com.audiorouter.ride.track.RideText
import com.audiorouter.ui.design.AuroraBackground
import com.audiorouter.ui.design.AuroraMood
import com.audiorouter.ui.design.GlassButton
import com.audiorouter.ui.design.GlassCard
import com.audiorouter.ui.design.GlassDialog
import com.audiorouter.ui.design.GlassIconButton
import com.audiorouter.ui.design.GlassMenu
import com.audiorouter.ui.design.GlassMenuItem
import com.audiorouter.ui.design.GlassTopBar
import com.audiorouter.ui.design.HeroButton
import com.audiorouter.ui.design.LocalHazeState
import com.audiorouter.ui.design.Springs
import com.audiorouter.ui.design.blurSource
import com.audiorouter.ui.design.glass
import com.audiorouter.ui.design.springClick
import com.audiorouter.ui.theme.CallTheme
import com.audiorouter.ui.theme.avatarColor
import com.audiorouter.ui.theme.heroColors
import com.audiorouter.ui.theme.tabular
import com.audiorouter.world.CameraRig
import com.audiorouter.world.SpeedRamp
import com.audiorouter.world.Sun
import dev.chrisbanes.haze.rememberHazeState
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The report of a finished ride: its way on the 3D map, all its numbers, and the ride once more. */
@Composable
fun ReportScreen(id: String, vm: AppViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val history = Graph.ride.history
    val loaded by produceState<Loaded?>(null, id) { value = Loaded(history.report(id)) }
    val rides by history.rides.collectAsStateWithLifecycle()
    val myName by vm.name.collectAsStateWithLifecycle()
    val summaries by vm.chats.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { if (history.rides.value == null) history.refresh() }
    val report = loaded?.report
    if (report == null) {
        Box(Modifier.fillMaxSize().background(MapNight), contentAlignment = Alignment.Center) {
            if (loaded == null) {
                CircularProgressIndicator(color = Color.White)
            } else {
                Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    IconBubble(R.drawable.ic_route, size = 64.dp)
                    Text("This ride isn't here any more", style = MaterialTheme.typography.titleLarge, color = Color.White)
                    GlassButton("Back", onClick = onBack)
                }
            }
        }
        return
    }
    // The names of its places come from the map, once there's internet.
    var named by remember { mutableIntStateOf(0) }
    LaunchedEffect(report) { if (history.nameEnds(report)) named++ }
    val places by produceState(emptyMap<Long, String>(), report, named) {
        val found = HashMap<Long, String>()
        for (stop in report.stats.stops.take(12)) {
            found[stop.from] = history.placeAt(stop.lat, stop.lng) ?: continue
            value = HashMap(found)
        }
    }
    val ride = rides?.firstOrNull { it.id == id } ?: report.ride

    val scope = rememberCoroutineScope()
    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    val map = remember { WorldMapState(CameraRig.Mode.ROUTE) }
    ReportContent(
        report = report,
        ride = ride,
        all = rides.orEmpty(),
        places = places,
        color = avatarColor(myName ?: "Me"),
        map = map,
        onBack = onBack,
        onAsk = { dialog = it },
    )
    when (dialog) {
        RENAME -> TextDialog(
            title = "What's this ride called?",
            initial = ride.title,
            singleLine = true,
            onSave = { text -> Graph.appScope.launch { history.rename(id, text) } },
            onDismiss = { dialog = null },
        )
        DELETE -> GlassDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Delete this ride?") },
            text = { Text("${ride.title}\n${rideDate(context, ride.startedAt)}\n\nIts way and its numbers will be gone for good.") },
            confirmButton = {
                TextButton(onClick = {
                    dialog = null
                    Graph.appScope.launch { history.delete(id) }
                    onBack()
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Keep") } },
        )
        SEND -> {
            val contacts: List<Contact> = summaries.orEmpty().map { it.contact }.filter { !it.removed && it.key != null }
            PickPeopleDialog(
                title = "Send the ride to",
                confirm = "Send",
                contacts = contacts,
                note = "They get a picture of the way on the map with its numbers.",
                onConfirm = { uids, _ ->
                    dialog = null
                    scope.launch {
                        val shot = map.wholeWay()
                        val uri = withContext(Dispatchers.Default) { runCatching { RideShare.picture(context, report, ride, shot, map.middle) }.getOrNull() }
                        if (uri == null) {
                            context.toast("The picture couldn't be made.")
                        } else {
                            uids.forEach { uid -> Graph.chats.sendPicked(uid, uri) { context.applicationContext.toast(it) } }
                            context.toast("Sent")
                        }
                    }
                },
                onDismiss = { dialog = null },
            )
        }
        PICTURE, GPX -> LaunchedEffect(dialog) {
            val what = dialog
            val shot = if (what == PICTURE) map.wholeWay() else null
            val uri = withContext(Dispatchers.Default) {
                runCatching { if (what == PICTURE) RideShare.picture(context, report, ride, shot, map.middle) else RideShare.gpx(context, report, ride) }.getOrNull()
            }
            dialog = null
            if (uri == null) {
                context.toast("The file couldn't be made.")
            } else {
                runCatching { context.startActivity(RideShare.intent(context, uri, ride.title, gpx = what == GPX)) }
                    .onFailure { context.toast("No app here can take it.") }
            }
        }
    }
}

private class Loaded(val report: RideReport?)

internal const val RENAME = "rename"
internal const val DELETE = "delete"
internal const val SEND = "send"
internal const val PICTURE = "picture"
internal const val GPX = "gpx"

/** The ride on the map. */
private const val RIDE = "ride"

/**
 * The map lies behind everything. The report is a sheet over its lower part; played again, the
 * ride has the whole screen.
 */
@Composable
internal fun ReportContent(
    report: RideReport,
    ride: RideRecord,
    all: List<RideRecord>,
    places: Map<Long, String>,
    color: Color,
    map: WorldMapState,
    onBack: () -> Unit,
    onAsk: (String) -> Unit,
    startReplay: Boolean = false,
    scroll: ScrollState = rememberScrollState(),
) {
    val stats = report.stats
    val replay = remember(report) { Replay(stats) }
    var replaying by rememberSaveable { mutableStateOf(startReplay) }
    val riders = remember(report, color) { listOf(MapRider(RIDE, "", RideLine().apply { append(stats.points) }, color, finished = true)) }

    val open = {
        replaying = true
        map.show(CameraRig.Mode.RIDE)
        map.post { camera.turntable = false }
        if (replay.atEnd) replay.seek(0f)
        replay.play()
    }
    val close = {
        replaying = false
        replay.seekToEnd()
        map.show(CameraRig.Mode.ROUTE)
        map.post { camera.turntable = true }
    }
    BackHandler(enabled = replaying) { close() }

    LaunchedEffect(report) {
        map.post {
            rider(RIDE).apply {
                bySpeed = true
                fullSpeed = max(stats.topMps.toFloat() * 0.92f, 5f)
                wholeLine = true
            }
            camera.turntable = !startReplay
        }
    }
    // The map follows the replay. The whole way is seen in daylight, the ride in the light there was.
    val daylight = remember(report) { daylightNear(stats) }
    LaunchedEffect(report) {
        snapshotFlow { Moment(replay.at, replay.rate, replay.playing, replaying) }.collect { m ->
            map.post {
                val clock = rider(RIDE).clock
                clock.replay = m.at
                clock.rate = m.rate
                clock.paused = !m.playing
                lightAt = if (m.open) m.at else daylight
            }
        }
    }
    LaunchedEffect(replay.playing) {
        var last = 0L
        while (replay.playing) {
            withFrameNanos { now ->
                if (last != 0L) replay.step((now - last) / 1e9f)
                last = now
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(MapNight)) {
        val density = LocalDensity.current
        val screenPx = with(density) { maxHeight.toPx() }
        val window = maxHeight * (if (maxWidth > maxHeight) 0.62f else 0.50f)
        val sheetPx = with(density) { window.toPx() }
        val barPx = with(density) { (WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 64.dp).toPx() }
        // The legend and the replay button lie on the map's lower edge.
        val legendPx = with(density) { 78.dp.toPx() }
        val covered by remember(sheetPx, barPx) { derivedStateOf { scroll.value > sheetPx - barPx } }
        var panel by remember { mutableIntStateOf(0) }
        var panelLeft by remember { mutableIntStateOf(0) }
        MapScreenWindow(keepOn = replaying, overMap = replaying || !covered)

        WorldMap(
            state = map,
            riders = riders,
            focus = RIDE,
            coveredTop = barPx.roundToInt(),
            coveredBottom = if (replaying) panel else (screenPx - sheetPx + legendPx).roundToInt(),
            coveredLeft = if (replaying) panelLeft else 0,
            interactive = replaying,
            past = true,
            running = replaying || !covered,
        )
        TopShade()

        // ------------------------------------------------ the sheet
        val away by animateFloatAsState(if (replaying) 1f else 0f, Springs.gentle(), label = "sheet")
        if (away < 0.995f) {
            CompositionLocalProvider(LocalHazeState provides rememberHazeState()) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer { translationY = away * (size.height - sheetPx + scroll.value) },
                ) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                shape = BelowShape(sheetPx - scroll.value)
                                clip = true
                            },
                    ) { AuroraBackground(AuroraMood.Ride, Modifier.blurSource(zIndex = 0f)) }
                    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                        Column(
                            Modifier
                                .fillMaxSize()
                                .blurSource(zIndex = 1f)
                                .verticalScroll(scroll, enabled = !replaying),
                        ) {
                            MapWindow(window, stats, onPlay = open)
                            ReportSheet(report, ride, all, places, onAsk)
                        }
                    }
                    AnimatedVisibility(covered, enter = fadeIn(), exit = fadeOut()) {
                        GlassTopBar(ride.title, onBack = onBack, solid = true) { ReportMenu(onAsk, over = false) }
                    }
                }
            }
        }
        AnimatedVisibility(!covered && !replaying, enter = fadeIn(), exit = fadeOut()) {
            HudBar(onBack) { ReportMenu(onAsk, over = true) }
        }

        // ------------------------------------------------ the ride once more
        AnimatedVisibility(replaying, enter = fadeIn(), exit = fadeOut()) {
            CallTheme(appearance = Graph.appearance.state.collectAsStateWithLifecycle().value) {
                ReplayHud(map, stats, replay, onClose = close, onPanel = { bottom, left ->
                    panel = bottom
                    panelLeft = left
                })
            }
        }
    }
}

private data class Moment(val at: Long, val rate: Float, val playing: Boolean, val open: Boolean)

/** Everything below [top], with round corners there. */
private class BelowShape(private val top: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val y = top.coerceIn(0f, size.height)
        val r = CornerRadius(with(density) { 32.dp.toPx() } * (y / with(density) { 48.dp.toPx() }).coerceAtMost(1f))
        return Outline.Rounded(RoundRect(0f, y, size.width, size.height, topLeftCornerRadius = r, topRightCornerRadius = r))
    }
}

/** A time close to the middle of the ride when the sun is well up: a way at night can hardly be seen. */
internal fun daylightNear(stats: RideStats): Long {
    val middle = stats.startedAt + stats.totalMs / 2
    val p = stats.points[stats.points.size / 2]
    var best = middle
    var highest = -90.0
    for (k in 0..28) for (sign in intArrayOf(1, -1)) {
        val t = middle + sign * k * 30 * 60_000L
        val up = Sun.at(t, p.lat, p.lng).elevation
        if (up > 18) return t
        if (up > highest) {
            highest = up
            best = t
        }
    }
    return best // a winter far in the north: the best that day has
}

/** Back on the left, more on the right, over the map. */
@Composable
private fun HudBar(onBack: () -> Unit, actions: @Composable RowScope.() -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(WindowInsets.statusBars.asPaddingValues())
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HudButton(R.drawable.ic_arrow_back, "Back", onClick = onBack)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), content = actions)
    }
}

@Composable
private fun ReportMenu(onAsk: (String) -> Unit, over: Boolean) {
    var sharing by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(if (over) 8.dp else 0.dp)) {
        Box {
            if (over) HudButton(R.drawable.ic_share, "Share") { sharing = true } else GlassIconButton(R.drawable.ic_share, "Share") { sharing = true }
            GlassMenu(sharing, onDismissRequest = { sharing = false }) {
                ShareItems { what ->
                    sharing = false
                    onAsk(what)
                }
            }
        }
        Box {
            if (over) HudButton(R.drawable.ic_more_vert, "More") { more = true } else GlassIconButton(R.drawable.ic_more_vert, "More") { more = true }
            GlassMenu(more, onDismissRequest = { more = false }) {
                GlassMenuItem("Rename", icon = R.drawable.ic_edit, onClick = {
                    more = false
                    onAsk(RENAME)
                })
                GlassMenuItem("Delete the ride", icon = R.drawable.ic_delete, color = MaterialTheme.colorScheme.error, onClick = {
                    more = false
                    onAsk(DELETE)
                })
            }
        }
    }
}

@Composable
private fun ShareItems(onAsk: (String) -> Unit) {
    GlassMenuItem("Send to a contact here", icon = R.drawable.ic_send, onClick = { onAsk(SEND) })
    GlassMenuItem("Share as a picture", icon = R.drawable.ic_photo, onClick = { onAsk(PICTURE) })
    GlassMenuItem("Save as a GPX file", icon = R.drawable.ic_download, onClick = { onAsk(GPX) })
}

/** The part of the screen where the map is seen: a tap plays the ride. */
@Composable
private fun MapWindow(height: Dp, stats: RideStats, onPlay: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(height)
            .springClick(pressed = 1f, onClickLabel = "Play the ride", surface = Modifier, onClick = onPlay),
    ) {
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.SpaceBetween) {
                SpeedLegend(stats.topMps)
                Row(
                    Modifier
                        .springClick(pressed = 0.94f, haptic = true, onClickLabel = "Play the ride", surface = Modifier.hud(CircleShape), onClick = onPlay)
                        .padding(start = 7.dp, end = 18.dp, top = 7.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        Modifier.size(38.dp).clip(CircleShape).background(Brush.linearGradient(MaterialTheme.colorScheme.heroColors())),
                        contentAlignment = Alignment.Center,
                    ) { Icon(painterResource(R.drawable.ic_play), contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp)) }
                    Text("Replay", style = MaterialTheme.typography.titleSmall, color = Color.White, maxLines = 1, softWrap = false)
                }
            }
            MapCredit()
        }
    }
}

/** What the colours of the line mean. */
@Composable
internal fun SpeedLegend(topMps: Double, modifier: Modifier = Modifier) {
    Row(
        modifier
            .hud(CircleShape)
            .semantics(mergeDescendants = true) { }
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("0", style = MaterialTheme.typography.labelSmall.tabular(), color = Color.White.copy(alpha = 0.85f))
        Box(Modifier.width(72.dp).height(6.dp).clip(CircleShape).background(Brush.horizontalGradient(SpeedRamp.COLORS.map { Color(0xFF000000 or it.toLong()) })))
        Text(RideText.speed(topMps), style = MaterialTheme.typography.labelSmall.tabular(), color = Color.White.copy(alpha = 0.85f))
    }
}

// ---------------------------------------------------------------- the report itself

@Composable
private fun ReportSheet(report: RideReport, ride: RideRecord, all: List<RideRecord>, places: Map<Long, String>, onAsk: (String) -> Unit) {
    val context = LocalContext.current
    val stats = report.stats
    val colors = MaterialTheme.colorScheme
    var picked by rememberSaveable { mutableStateOf<Float?>(null) }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 22.dp, bottom = 28.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(ride.title, style = MaterialTheme.typography.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                GlassIconButton(R.drawable.ic_edit, "Rename", size = 38.dp) { onAsk(RENAME) }
            }
            Text(
                rideDate(context, stats.startedAt) + " to " + timeText(context, stats.endedAt),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
        }
        NumbersCard(stats)
        val notes = remember(ride, all) { highlights(ride, all) }
        if (notes.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                notes.forEach { HighlightChip(it) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HeroButton("Share picture", onClick = { onAsk(PICTURE) }, icon = R.drawable.ic_share, modifier = Modifier.weight(1f))
            GlassButton("Send here", onClick = { onAsk(SEND) }, icon = R.drawable.ic_send, modifier = Modifier.weight(1f))
        }

        // ------------------------------------------------ along the way
        val profile = remember(stats) { stats.profile(160) }
        val average = stats.avgMovingMps
        val at = picked?.let { it * stats.distanceM }
        ChartCard(
            title = "Speed",
            unit = "km/h",
            reading = at?.let { m ->
                val i = ((picked ?: 0f) * (profile.size - 1)).roundToInt()
                "${RideText.kmh(profile.mps[i].toDouble())} km/h" to "${RideText.distance(m)}, ${timeText(context, stats.points[stats.indexAt(m)].t)}"
            },
        ) {
            WayChart(
                values = remember(profile) { FloatArray(profile.size) { profile.mps[it] * 3.6f } },
                lengthM = stats.distanceM,
                color = colors.primary,
                description = "Speed along the way. Average ${RideText.speed(average)}, top ${RideText.speed(stats.topMps)}.",
                picked = picked,
                onPick = { picked = it },
                mark = remember(profile) { if (profile.topAt < 0) null else ChartMark(profile.topAt, "top ${RideText.kmh(stats.topMps)}") },
                reference = (average * 3.6).toFloat() to "average ${RideText.kmh(average)}",
                leastSpan = 20f,
            )
        }
        val high = stats.highestM
        val low = stats.lowestM
        if (high != null && low != null) {
            ChartCard(
                title = if (ride.seaLevel) "Height above sea level" else "Height",
                unit = "m",
                reading = at?.let { m ->
                    val i = ((picked ?: 0f) * (profile.size - 1)).roundToInt()
                    "${profile.alt[i].roundToInt()} m" to RideText.distance(m)
                },
            ) {
                WayChart(
                    values = profile.alt,
                    lengthM = stats.distanceM,
                    color = colors.tertiary,
                    description = "Height along the way, from ${low.roundToInt()} to ${high.roundToInt()} metres.",
                    picked = picked,
                    onPick = { picked = it },
                    mark = remember(profile) { profile.alt.indices.maxBy { profile.alt[it] }.let { ChartMark(it, "${profile.alt[it].roundToInt()} m") } },
                    fromZero = false,
                    leastSpan = 30f,
                    height = 140.dp,
                )
                Text(
                    "${RideText.metres(stats.climbM ?: 0.0)} up, ${RideText.metres(stats.descentM ?: 0.0)} down",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }

        // ------------------------------------------------ parts and speeds
        if (stats.splits.size > 1) SplitsCard(stats)
        if (stats.zones.size > 1) ZonesCard(stats)

        // ------------------------------------------------ what happened
        SectionHeader("Step by step")
        TimelineCard(report, ride, places)
        StyleCard(stats)

        SectionHeader("Keep it")
        CardColumn {
            ActionRow(R.drawable.ic_share, "Share as a picture", "The way on the map with its numbers", onClick = { onAsk(PICTURE) })
            ActionRow(R.drawable.ic_send, "Send to a contact here", "As a photo in your chat", onClick = { onAsk(SEND) })
            ActionRow(R.drawable.ic_download, "Save as a GPX file", "Other map and ride apps can open it", onClick = { onAsk(GPX) })
            ActionRow(R.drawable.ic_delete, "Delete the ride", null, onClick = { onAsk(DELETE) })
        }
        Footnote("This report is only on your phone. The map shows real roads, buildings and names; trees, lamps and the look of the houses are decoration.")
    }
}

/** What stands out about a ride, compared with the others. */
internal data class Highlight(@get:DrawableRes val icon: Int, val text: String)

internal fun highlights(ride: RideRecord, all: List<RideRecord>): List<Highlight> {
    val mine = ride.summary ?: return emptyList()
    val before = all.filter { it.id != ride.id && it.startedAt < ride.startedAt }.mapNotNull { it.summary }
    return buildList {
        if (all.isNotEmpty() && before.isEmpty()) add(Highlight(R.drawable.ic_flag, "Your first recorded ride"))
        if (before.size >= 2) {
            when {
                before.all { it.distanceM < mine.distanceM } -> add(Highlight(R.drawable.ic_star, "Your longest ride so far"))
                before.takeLast(10).size >= 4 && before.sortedByDescending { it.distanceM }.take(3).last().distanceM < mine.distanceM -> add(Highlight(R.drawable.ic_star, "One of your 3 longest rides"))
            }
            val climb = mine.climbM ?: 0.0
            if (climb >= 100 && before.all { (it.climbM ?: 0.0) < climb }) add(Highlight(R.drawable.ic_terrain, "Your biggest climb so far"))
        }
        val week = all.filter { it.startedAt <= ride.startedAt && ride.startedAt - it.startedAt < WEEK_MS }
        if (week.size >= 2) add(Highlight(R.drawable.ic_history, "${RideText.distance(week.sumOf { it.summary?.distanceM ?: 0.0 })} in 7 days"))
    }
}

private const val WEEK_MS = 7 * 24 * 3600_000L

@Composable
private fun HighlightChip(h: Highlight) {
    Row(
        Modifier
            .glass(CircleShape, shadow = false)
            .padding(start = 10.dp, end = 14.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Icon(painterResource(h.icon), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        Text(h.text, style = MaterialTheme.typography.labelLarge)
    }
}

/** The numbers everybody asks for first. */
@Composable
private fun NumbersCard(stats: RideStats) {
    val colors = MaterialTheme.colorScheme
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                val far = RideText.distance(stats.distanceM)
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(far.substringBefore(' '), style = MaterialTheme.typography.displayLarge, maxLines = 1)
                        Text(far.substringAfter(' '), style = MaterialTheme.typography.titleLarge, color = colors.onSurfaceVariant, modifier = Modifier.padding(bottom = 9.dp))
                    }
                }
                Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(bottom = 8.dp)) {
                    Text(RideText.duration(stats.totalMs), style = MaterialTheme.typography.titleLarge)
                    Text("${RideText.duration(stats.movingMs)} moving", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
            RowDivider(inset = 0.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                NumberTile("${RideText.kmh(stats.avgMovingMps)}", "km/h", "average, moving", Modifier.weight(1f))
                NumberTile("${RideText.kmh(stats.topMps)}", "km/h", "top speed", Modifier.weight(1f))
                val climb = stats.climbM
                if (climb != null) {
                    NumberTile("${climb.roundToInt()}", "m", "climbed", Modifier.weight(1f))
                } else {
                    NumberTile("${stats.stops.size}", null, if (stats.stops.size == 1) "break" else "breaks", Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun ChartCard(title: String, unit: String, reading: Pair<String, String>?, content: @Composable () -> Unit) {
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().height(24.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(unit, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp, top = 3.dp).weight(1f))
                if (reading != null) {
                    Text(reading.first, style = MaterialTheme.typography.titleMedium.tabular())
                    Text(reading.second, style = MaterialTheme.typography.labelMedium.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
                }
            }
            content()
        }
    }
}

/** How fast each part of the way was. */
@Composable
private fun SplitsCard(stats: RideStats) {
    val step = stats.splits.first().let { it.toM - it.fromM }
    val most = stats.splits.maxOf { it.mps }
    val climbs = stats.climbM != null
    GlassCard(Modifier.fillMaxWidth()) {
        Column {
            Text(if (step > 1_400) "Every ${(step / 1000).roundToInt()} km" else "Kilometre by kilometre", style = MaterialTheme.typography.titleMedium)
            Text(
                "Average speed without the breaks" + if (climbs) ", and metres climbed" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            val km = (step / 1000).roundToInt().coerceAtLeast(1)
            stats.splits.forEachIndexed { i, s ->
                val end = if (i == stats.splits.lastIndex) kmText(s.toM) else "${(i + 1) * km}"
                BarRow(
                    label = if (km > 1) "${i * km}–$end km" else "km $end",
                    value = "${RideText.kmh(s.mps)} km/h",
                    part = (s.mps / most).toFloat(),
                    color = MaterialTheme.colorScheme.primary,
                    note = if (s.climbM >= 1) "↑ ${s.climbM.roundToInt()} m" else null,
                    noteWidth = if (climbs) 52.dp else 0.dp,
                    labelWidth = if (km > 1) 74.dp else 48.dp,
                )
            }
        }
    }
}

private fun kmText(m: Double): String {
    val tenths = (m / 100).roundToInt()
    return if (tenths % 10 == 0) "${tenths / 10}" else "${tenths / 10}.${tenths % 10}"
}

/** How long it was ridden how fast. */
@Composable
private fun ZonesCard(stats: RideStats) {
    val most = stats.zones.maxOf { it.ms }
    GlassCard(Modifier.fillMaxWidth()) {
        Column {
            Text("Time at each speed", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
            for (z in stats.zones) {
                BarRow(
                    label = z.toKmh?.let { "${z.fromKmh}–$it km/h" } ?: "over ${z.fromKmh} km/h",
                    value = RideText.duration(z.ms),
                    part = z.ms.toFloat() / most,
                    color = MaterialTheme.colorScheme.primary,
                    labelWidth = 100.dp,
                )
            }
        }
    }
}

/** How smoothly it was ridden, as far as the GPS can tell. */
@Composable
private fun StyleCard(stats: RideStats) {
    val tiles = buildList {
        add(Triple("${stats.hardBrakes}×", null, "braked hard"))
        add(Triple("${stats.quickStarts}×", null, "quick starts"))
        if (stats.leanLeft >= 3 || stats.leanRight >= 3) {
            add(Triple("${stats.leanLeft.roundToInt()}°", null, "leaned left"))
            add(Triple("${stats.leanRight.roundToInt()}°", null, "leaned right"))
        }
        if (stats.darkMs > 60_000) RideText.duration(stats.darkMs).let { add(Triple(it, null, "in the dark")) }
    }
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("How you rode", style = MaterialTheme.typography.titleMedium)
            // Four of them look better as two and two.
            val across = if (tiles.size == 4) 2 else 3
            for (row in tiles.chunked(across)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { (value, unit, label) -> NumberTile(value, unit, label, Modifier.weight(1f)) }
                    repeat(across - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            Text(
                "Worked out from one GPS position a second: a hint, not a measurement.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ---------------------------------------------------------------- step by step

/** One line of the ride's story. */
internal data class Happening(val at: Long, @get:DrawableRes val icon: Int, val title: String, val detail: String? = null, val big: Boolean = false)

internal fun happenings(report: RideReport, ride: RideRecord, places: Map<Long, String>): List<Happening> {
    val stats = report.stats
    val from = ride.summary?.from
    val to = ride.summary?.to
    val list = ArrayList<Happening>()
    list += Happening(stats.startedAt, R.drawable.ic_play, if (from != null) "Set off, $from" else "Set off", big = true)
    for (s in stats.stops) {
        val place = places[s.from]
        list += Happening(s.from, R.drawable.ic_pause, "Break of ${RideText.duration(s.ms)}", listOfNotNull(place, "after ${RideText.distance(s.atM)}").joinToString(", "))
    }
    if (stats.topAt >= 0) list += Happening(stats.points[stats.topAt].t, R.drawable.ic_speed, "Fastest, ${RideText.speed(stats.topMps)}", if (stats.along[stats.topAt] < 50) "right at the start" else "after ${RideText.distance(stats.along[stats.topAt])}")
    // Several messages from one person in a row are one line.
    val events = report.events.filter { it.at <= stats.endedAt + 120_000 }
    var i = 0
    while (i < events.size) {
        val e = events[i]
        var n = 1
        while (e.kind == RideEvent.Kind.MESSAGE && i + n < events.size && events[i + n].kind == e.kind && events[i + n].detail == e.detail && events[i + n].at - e.at < 15 * 60_000) n++
        val who = e.detail ?: "someone"
        list += when (e.kind) {
            RideEvent.Kind.CALL -> Happening(e.at, R.drawable.ic_call, "Call with $who")
            RideEvent.Kind.MESSAGE -> Happening(e.at, R.drawable.ic_chat, if (n > 1) "$n messages from $who" else "Message from $who")
            RideEvent.Kind.REPLY -> Happening(e.at, R.drawable.ic_send, "Replied to $who")
            RideEvent.Kind.HELP -> Happening(e.at, R.drawable.ic_warning, "Help alert sent", e.detail)
            RideEvent.Kind.ARRIVED -> Happening(e.at, R.drawable.ic_home, "Reached $who")
            RideEvent.Kind.WATCHED -> Happening(e.at, R.drawable.ic_visibility, "$who followed the ride live")
        }
        i += n
    }
    val sorted = list.sortedBy { it.at }
    return sorted + Happening(stats.endedAt, R.drawable.ic_flag, if (to != null) "Arrived, $to" else "Arrived", RideText.distance(stats.distanceM), big = true)
}

@Composable
private fun TimelineCard(report: RideReport, ride: RideRecord, places: Map<Long, String>) {
    val context = LocalContext.current
    val steps = remember(report, ride, places) { happenings(report, ride, places) }
    val line = MaterialTheme.colorScheme.outlineVariant
    GlassCard(Modifier.fillMaxWidth()) {
        Column {
            steps.forEachIndexed { i, h ->
                Row(Modifier.height(IntrinsicSize.Min).semantics(mergeDescendants = true) { }, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        timeText(context, h.at),
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.width(62.dp).padding(top = 8.dp),
                    )
                    Box(Modifier.width(32.dp).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                        Column(Modifier.fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.width(2.dp).height(16.dp).background(if (i == 0) Color.Transparent else line))
                            Box(Modifier.width(2.dp).weight(1f).background(if (i == steps.lastIndex) Color.Transparent else line))
                        }
                        IconBubble(h.icon, size = 32.dp)
                    }
                    Column(Modifier.weight(1f).padding(top = 5.dp, bottom = 18.dp)) {
                        Text(h.title, style = if (h.big) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium)
                        if (h.detail != null) Text(h.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

private fun timeText(context: android.content.Context, at: Long): String = android.text.format.DateFormat.getTimeFormat(context).format(at)
