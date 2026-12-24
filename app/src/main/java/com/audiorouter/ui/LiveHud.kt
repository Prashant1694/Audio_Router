package com.audiorouter.ui

import android.text.format.DateFormat
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.audiorouter.R
import com.audiorouter.ride.Locator
import com.audiorouter.ride.track.RideText
import com.audiorouter.ui.design.GlassIconButton
import com.audiorouter.ui.design.GlassLevel
import com.audiorouter.ui.design.PulseRings
import com.audiorouter.ui.design.Springs
import com.audiorouter.ui.design.StatusDot
import com.audiorouter.ui.design.glass
import com.audiorouter.ui.design.rememberLast
import com.audiorouter.ui.design.springClick
import com.audiorouter.ui.theme.avatarColor
import com.audiorouter.ui.theme.heroColors
import com.audiorouter.ui.theme.tabular
import com.audiorouter.world.CameraRig
import com.audiorouter.world.Places
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Behind the map until it's drawn. */
internal val MapNight = Color(0xFF10161F)

private val HudGlass = Color(0xFF0B111B).copy(alpha = 0.80f)

/** With the phone on its side, only the map's credit is at the bottom of the free half. */
internal val WIDE_BOTTOM = 48.dp

/** The dark glass that lies on the map: readable in bright sun and at night, on any ground. */
@Composable
internal fun Modifier.hud(shape: Shape): Modifier = glass(shape, GlassLevel.Solid, shadow = false, fill = HudGlass)

/** The map with everything around it: who, how fast, how far, where. */
@Composable
internal fun LiveContent(
    map: WorldMapState,
    riders: List<MapRider>,
    focus: String?,
    header: @Composable () -> Unit,
    numbers: RideNumbers,
    onBack: () -> Unit,
    /** Something that keeps the ride from being shown. */
    notice: String? = null,
    /** Of the rider's phone, in percent. */
    battery: Int? = null,
    /** The riders of a group, to choose from. */
    people: (@Composable RowScope.() -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)?,
    startOpen: Boolean = false,
) {
    var open by rememberSaveable { mutableStateOf(startOpen) }
    var topHeight by remember { mutableIntStateOf(0) }
    var bottomHeight by remember { mutableIntStateOf(0) }
    var leftWidth by remember { mutableIntStateOf(0) }
    BoxWithConstraints(Modifier.fillMaxSize().background(MapNight)) {
        // On its side (on the handlebar, say) the dashboard sits on the left.
        val wide = maxWidth > maxHeight && maxHeight < 560.dp
        val tallest = maxHeight * 0.62f
        WorldMap(
            state = map,
            riders = riders,
            focus = focus,
            coveredTop = if (wide) 0 else topHeight,
            coveredBottom = if (wide) with(LocalDensity.current) { WIDE_BOTTOM.roundToPx() } else bottomHeight,
            coveredLeft = if (wide) leftWidth else 0,
        )
        TopShade()
        val insets = WindowInsets.safeDrawing
        val top: @Composable (Modifier) -> Unit = { modifier ->
            Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HudButton(R.drawable.ic_arrow_back, "Back", onClick = onBack)
                Box(Modifier.weight(1f, fill = false)) { header() }
            }
        }
        if (wide) {
            Column(
                Modifier
                    .fillMaxHeight()
                    .onSizeChanged { leftWidth = it.width }
                    .windowInsetsPadding(insets.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start))
                    .padding(12.dp),
            ) {
                top(Modifier.widthIn(max = 372.dp))
                Spacer(Modifier.weight(1f))
                LivePanel(map, numbers, battery, open, { open = it }, people, actions, Modifier.width(372.dp), credit = false)
            }
            MapCredit(
                Modifier
                    .align(Alignment.BottomEnd)
                    .windowInsetsPadding(insets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(12.dp),
            )
        } else {
            top(
                Modifier
                    .fillMaxWidth()
                    .onSizeChanged { topHeight = it.height }
                    .windowInsetsPadding(insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
            LivePanel(
                map, numbers, battery, open, { open = it }, people, actions,
                Modifier
                    .align(Alignment.BottomCenter)
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .onSizeChanged { bottomHeight = it.height }
                    .windowInsetsPadding(insets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
                    .heightIn(max = tallest),
            )
        }
        CameraButtons(
            map,
            Modifier
                .align(if (wide) Alignment.CenterEnd else Alignment.TopEnd)
                .windowInsetsPadding(insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(end = 12.dp, top = if (wide) 0.dp else 76.dp),
        )
        MapNotice(
            notice ?: if (map.offline) "No internet here: the map can't be loaded." else null,
            Modifier
                .align(if (wide) Alignment.Center else Alignment.TopCenter)
                .windowInsetsPadding(insets.only(WindowInsetsSides.Top))
                .padding(top = if (wide) 0.dp else 236.dp, start = 40.dp, end = 40.dp),
        )
    }
}

/** Makes the clock and the icons at the top readable on a bright sky. */
@Composable
internal fun TopShade() {
    Box(Modifier.fillMaxWidth().height(120.dp).background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.42f), Color.Transparent))))
}

/** A round button on the map, big enough for gloves. */
@Composable
internal fun HudButton(@DrawableRes icon: Int, description: String, modifier: Modifier = Modifier, size: Dp = 50.dp, onClick: () -> Unit) {
    Box(
        modifier
            .size(size)
            .springClick(pressed = 0.9f, onClickLabel = description, surface = Modifier.hud(CircleShape), onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), contentDescription = description, tint = Color.White, modifier = Modifier.size(size * 0.48f))
    }
}

/** A few words in the middle of the map: what it's waiting for. */
@Composable
internal fun MapNotice(text: String?, modifier: Modifier = Modifier) {
    AnimatedVisibility(
        visible = text != null,
        enter = fadeIn() + scaleIn(initialScale = 0.92f),
        exit = fadeOut() + scaleOut(targetScale = 0.92f),
        modifier = modifier,
    ) {
        val shown = rememberLast(text)
        Row(
            Modifier
                .hud(RoundedCornerShape(22.dp))
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PulseRings(Color.White, Modifier.size(22.dp), rings = 2, reach = 0.6f) { StatusDot(Color.White, size = 8.dp) }
            Text(shown.orEmpty(), style = MaterialTheme.typography.titleSmall, color = Color.White)
        }
    }
}

/** Who it is and how it's going. */
@Composable
internal fun LiveTitle(name: String, title: String, status: String, live: Boolean, dot: Color?, color: Color = avatarColor(name)) {
    Row(
        Modifier
            .hud(CircleShape)
            .padding(start = 6.dp, end = 20.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Avatar(name, size = 38.dp, color = color)
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (dot != null) StatusDot(dot, size = 7.dp, pulse = live)
                Text(status, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Behind the bike, from above, the whole way; and back to the rider after looking around. */
@Composable
internal fun CameraButtons(map: WorldMapState, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(
            Modifier
                .onGloballyPositioned { map.keepClear(it) }
                .hud(CircleShape)
                .padding(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            CameraButton(R.drawable.ic_ride, "Behind the bike", map.mode == CameraRig.Mode.RIDE) { map.show(CameraRig.Mode.RIDE) }
            CameraButton(R.drawable.ic_map, "Map from above", map.mode == CameraRig.Mode.MAP) { map.show(CameraRig.Mode.MAP) }
            CameraButton(R.drawable.ic_route, "The whole way", map.mode == CameraRig.Mode.ROUTE) { map.show(CameraRig.Mode.ROUTE) }
        }
        AnimatedVisibility(visible = map.away, enter = fadeIn() + scaleIn(Springs.bouncy()), exit = fadeOut() + scaleOut()) {
            HudButton(R.drawable.ic_my_location, "Back to the rider", size = 54.dp) { map.recenter() }
        }
    }
}

@Composable
private fun CameraButton(@DrawableRes icon: Int, description: String, selected: Boolean, onClick: () -> Unit) {
    val hero = MaterialTheme.colorScheme.heroColors()
    val lit by animateFloatAsState(if (selected) 1f else 0f, Springs.effect(), label = "camera")
    Box(
        Modifier
            .size(46.dp)
            .springClick(
                pressed = 0.9f,
                onClickLabel = description,
                surface = Modifier
                    .clip(CircleShape)
                    .background(Brush.linearGradient(hero), alpha = lit),
                onClick = onClick,
            )
            .semantics { this.selected = selected },
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), contentDescription = description, tint = Color.White.copy(alpha = 0.72f + 0.28f * lit), modifier = Modifier.size(24.dp))
    }
}

/** The dashboard: speed, road, how far and how long; opened, everything else. */
@Composable
private fun LivePanel(
    map: WorldMapState,
    numbers: RideNumbers,
    battery: Int?,
    open: Boolean,
    onOpen: (Boolean) -> Unit,
    people: (@Composable RowScope.() -> Unit)?,
    actions: (@Composable RowScope.() -> Unit)?,
    modifier: Modifier = Modifier,
    credit: Boolean = true,
) {
    Column(modifier) {
        if (credit) MapCredit(Modifier.padding(start = 6.dp, bottom = 8.dp))
        Column(
            Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .hud(RoundedCornerShape(30.dp))
                .nestedScroll(rememberPull(onOpen))
                .animateContentSize(Springs.spatial())
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(22.dp)
                    .springClick(pressed = 1f, onClickLabel = if (open) "Less" else "More", surface = Modifier) { onOpen(!open) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(width = 38.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.32f)),
                )
            }
            if (people != null) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), content = people)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                if (numbers.over) {
                    SpeedDial(numbers.avgMovingMps.toFloat(), "average")
                } else {
                    SpeedDial(if (map.failed) numbers.last?.speed?.takeIf { !it.isNaN() } ?: 0f else map.speed)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    WhereLine(map, known = numbers.last != null, over = numbers.over)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        LiveNumber(RideText.distance(numbers.distanceM), "ridden", Modifier.weight(1f))
                        LiveNumber(RideText.clock(numbers.elapsedMs), "on the way", Modifier.weight(1f))
                    }
                }
            }
            if (open) MoreNumbers(map, numbers, battery)
            if (actions != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
            }
        }
    }
}

/** Pulled up, the dashboard opens; pulled down, it closes. What's in it scrolls first. */
@Composable
private fun rememberPull(onOpen: (Boolean) -> Unit): NestedScrollConnection {
    val setOpen by rememberUpdatedState(onOpen)
    val enough = with(LocalDensity.current) { 24.dp.toPx() }
    return remember(enough) {
        object : NestedScrollConnection {
            private var pulled = 0f

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                if (consumed.y != 0f) pulled = 0f
                pulled += available.y
                if (abs(pulled) > enough) {
                    setOpen(pulled < 0)
                    pulled = 0f
                }
                return Offset(0f, available.y)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                pulled = 0f
                return Velocity.Zero
            }
        }
    }
}

/** The road, and the place and direction under it. */
@Composable
private fun WhereLine(map: WorldMapState, known: Boolean, over: Boolean) {
    val moving by remember(map) { derivedStateOf { map.speed > 1.5f } }
    Column {
        Text(
            map.road ?: map.place ?: if (known) "On the way" else "…",
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val more = listOfNotNull(
            map.place.takeIf { map.road != null },
            if (moving && !over) "heading ${Places.direction(map.heading)}" else null,
        ).joinToString(" · ")
        Text(
            more.ifEmpty { if (over) "arrived" else if (known) "standing" else " " },
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.75f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun MoreNumbers(map: WorldMapState, numbers: RideNumbers, battery: Int?) {
    val context = LocalContext.current
    val last = numbers.last
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        LiveNumber(if (numbers.movingMs < 10_000) "–" else RideText.speed(numbers.avgMovingMps), "average", Modifier.weight(1f))
        LiveNumber(RideText.speed(numbers.topMps), "top speed", Modifier.weight(1f))
        LiveNumber(RideText.clock(numbers.movingMs), "moving", Modifier.weight(1f))
    }
    val rest = listOfNotNull(
        if (numbers.startedAt > 0) DateFormat.getTimeFormat(context).format(numbers.startedAt) to "started" else null,
        last?.alt?.takeIf { !it.isNaN() }?.let { "${it.roundToInt()} m" to "height" },
        battery?.let { "$it %" to "phone battery" },
    )
    if (rest.isNotEmpty()) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for ((value, label) in rest) LiveNumber(value, label, Modifier.weight(1f))
            repeat(3 - rest.size) { Spacer(Modifier.weight(1f)) }
        }
    }
    if (last != null) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Color.White.copy(alpha = 0.07f))
                .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    String.format(Locale.US, "%.5f, %.5f", last.lat, last.lng),
                    style = MaterialTheme.typography.titleSmall.tabular(),
                    color = Color.White,
                    maxLines = 1,
                )
                val exact = last.acc.takeIf { !it.isNaN() }?.let { " to about ${it.roundToInt().coerceAtLeast(1)} m" }.orEmpty()
                val ago = map.late.takeIf { it >= 20_000 }?.let { ", ${RideText.duration(it)} ago" }.orEmpty()
                Text(
                    "Exact position$exact$ago",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.7f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            GlassIconButton(R.drawable.ic_content_copy, "Copy a map link", tint = Color.White) {
                context.copyText("Location", Locator.mapLink(last.lat, last.lng))
                context.toast("Map link copied")
            }
            GlassIconButton(R.drawable.ic_navigation, "Open in a map app", tint = Color.White) { openMap(context, last.lat, last.lng, "Rider") }
        }
    }
}

@Composable
internal fun LiveNumber(value: String, label: String, modifier: Modifier = Modifier) {
    Column(modifier.semantics(mergeDescendants = true) { }) {
        Text(value, style = MaterialTheme.typography.titleMedium.tabular(), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(label, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.65f), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A speedometer. Its scale grows with the speed. */
@Composable
internal fun SpeedDial(mps: Float, label: String = "km/h", modifier: Modifier = Modifier, size: Dp = 116.dp) {
    val kmh = mps * 3.6f
    var scale by remember { mutableIntStateOf(100) }
    if (kmh > scale * 0.95f) scale = ((kmh / 40).toInt() + 2) * 40
    val shown by animateFloatAsState(kmh, spring(stiffness = Spring.StiffnessLow), label = "speed")
    val full by animateFloatAsState(scale.toFloat(), Springs.gentle(), label = "scale")
    val low = MaterialTheme.colorScheme.primary
    val high = MaterialTheme.colorScheme.tertiary
    Box(
        modifier
            .size(size)
            .clearAndSetSemantics { contentDescription = "${kmh.roundToInt()} kilometres per hour${if (label == "km/h") "" else ", $label"}" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = 9.dp.toPx()
            val r = this.size.minDimension / 2 - w / 2 - 1.dp.toPx()
            val box = Size(r * 2, r * 2)
            val at = Offset(center.x - r, center.y - r)
            // Turned so that the gradient begins where the scale does.
            rotate(FROM_DEG) {
                drawArc(Color.White.copy(alpha = 0.12f), 0f, SWEEP_DEG, false, at, box, style = Stroke(w, cap = StrokeCap.Round))
                val part = (shown / full).coerceIn(0f, 1f)
                if (part > 0.004f) {
                    val brush = Brush.sweepGradient(0f to low, 0.5f to high, 0.8f to high, 0.93f to low, 1f to low, center = center)
                    drawArc(brush, 0f, SWEEP_DEG * part, false, at, box, style = Stroke(w, cap = StrokeCap.Round))
                }
            }
            val step = if (full > 220) 40 else 20
            for (k in 0..full.roundToInt() step step) {
                val a = Math.toRadians((FROM_DEG + SWEEP_DEG * k / full).toDouble())
                val dir = Offset(cos(a).toFloat(), sin(a).toFloat())
                val outer = r - w * 1.05f
                drawLine(Color.White.copy(alpha = 0.38f), center + dir * (outer - 3.dp.toPx()), center + dir * outer, 1.4.dp.toPx(), StrokeCap.Round)
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("${shown.roundToInt().coerceAtLeast(0)}", style = MaterialTheme.typography.displaySmall.tabular(), color = Color.White, maxLines = 1)
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.graphicsLayer { translationY = -5.dp.toPx() },
            )
        }
    }
}

private const val FROM_DEG = 140f
private const val SWEEP_DEG = 260f
