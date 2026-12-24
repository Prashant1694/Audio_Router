package com.audiorouter.ui

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.audiorouter.Graph
import com.audiorouter.R
import com.audiorouter.ride.track.RideRecord
import com.audiorouter.ride.track.RideText
import com.audiorouter.ui.design.GlassCard
import com.audiorouter.ui.design.GlassTopBar
import com.audiorouter.ui.design.ScreenScaffold
import com.audiorouter.ui.theme.heroColors
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Every ride you recorded, the newest first. */
@Composable
fun RidesScreen(onBack: () -> Unit, onOpen: (String) -> Unit) {
    val rides by Graph.ride.history.rides.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { Graph.ride.loadHistory() }
    RidesContent(rides, onBack, onOpen)
}

@Composable
internal fun RidesContent(rides: List<RideRecord>?, onBack: () -> Unit, onOpen: (String) -> Unit, now: Long = System.currentTimeMillis()) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    val scrolled by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 } }
    ScreenScaffold(topBar = { GlassTopBar("Your rides", onBack = onBack, solid = scrolled) }) { padding ->
        val bottom = 24.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        when {
            rides == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            rides.isEmpty() -> Box(
                Modifier
                    .fillMaxSize()
                    .padding(top = padding.calculateTopPadding(), bottom = bottom, start = 24.dp, end = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                GlassCard(padding = PaddingValues(0.dp)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        RoadScene(Modifier.fillMaxWidth().height(150.dp))
                        Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("No rides yet", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Start ride mode before you set off. When you end it, the ride's report is here: the way on a 3D map, your speeds, the climbs and the stops.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
            else -> LazyColumn(
                state = listState,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 4.dp, bottom = bottom),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item { TotalsCard(rides, now) }
                val zone = ZoneId.systemDefault()
                val months = rides.groupBy { YearMonth.from(Instant.ofEpochMilli(it.startedAt).atZone(zone)) }
                for ((month, of) in months) {
                    item(key = "$month") {
                        SectionHeader(monthName(context, of.first().startedAt)) {
                            Text(
                                RideText.distance(of.sumOf { it.summary?.distanceM ?: 0.0 }),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(end = 4.dp),
                            )
                        }
                    }
                    items(of, key = { it.id }) { ride ->
                        RideCard(ride, onClick = { onOpen(ride.id) }, modifier = Modifier.animateItem(fadeInSpec = null))
                    }
                }
                item { Footnote("Your rides are only on this phone. Moving to a new phone doesn't take them along; a ride's report can save it as a GPX file.") }
            }
        }
    }
}

/** One ride: the shape of its way, its name and its numbers. */
@Composable
internal fun RideCard(ride: RideRecord, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val s = ride.summary
    GlassCard(modifier = modifier.fillMaxWidth(), onClick = onClick, padding = PaddingValues(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(
                Modifier
                    .size(78.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(colors.primaryContainer.copy(alpha = 0.55f)),
            ) {
                RouteShape(s?.shape.orEmpty(), colors.primary, colors.primaryContainer, Modifier.fillMaxSize().padding(8.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(ride.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(rideDate(context, ride.startedAt), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (s != null) {
                    Text(
                        "${RideText.distance(s.distanceM)}  ·  ${RideText.duration(s.totalMs)}  ·  top ${RideText.speed(s.topMps)}",
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

/** Everything together, and how much it was each week lately. */
@Composable
private fun TotalsCard(rides: List<RideRecord>, now: Long) {
    val metres = rides.sumOf { it.summary?.distanceM ?: 0.0 }
    val ms = rides.sumOf { it.summary?.totalMs ?: 0L }
    val weeks = remember(rides, now) { weekly(rides, now) }
    val hero = MaterialTheme.colorScheme.heroColors()
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(30.dp))
            .background(Brush.linearGradient(hero))
            .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.14f), Color.Transparent))),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column {
                Text(RideText.distance(metres), style = MaterialTheme.typography.displayMedium, color = Color.White, maxLines = 1)
                Text(
                    "${if (rides.size == 1) "1 ride" else "${rides.size} rides"}, ${RideText.duration(ms)} on the way",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.88f),
                )
            }
            if (weeks.count { it > 0 } >= 2) WeekColumns(weeks)
        }
    }
}

/** Metres in each of the last eight weeks (seven days each), the present one last. */
internal fun weekly(rides: List<RideRecord>, now: Long, weeks: Int = 8): List<Double> {
    val zone = ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val sums = DoubleArray(weeks)
    for (r in rides) {
        val days = ChronoUnit.DAYS.between(Instant.ofEpochMilli(r.startedAt).atZone(zone).toLocalDate(), today)
        val back = (days / 7).toInt()
        if (days >= 0 && back < weeks) sums[weeks - 1 - back] += r.summary?.distanceM ?: 0.0
    }
    return sums.toList()
}

@Composable
private fun WeekColumns(weeks: List<Double>) {
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelSmall.copy(color = Color.White.copy(alpha = 0.85f))
    val strong = MaterialTheme.typography.labelMedium.copy(color = Color.White)
    val most = weeks.max()
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(96.dp)
            .semantics { contentDescription = "Kilometres in the last ${weeks.size} weeks: " + weeks.joinToString { "${(it / 1000).roundToInt()}" } },
    ) {
        val bottom = size.height - 18.dp.toPx()
        val top = 20.dp.toPx()
        val slot = size.width / weeks.size
        val w = min(24.dp.toPx(), slot * 0.62f)
        drawLine(Color.White.copy(alpha = 0.35f), Offset(0f, bottom), Offset(size.width, bottom), 1.dp.toPx())
        weeks.forEachIndexed { i, m ->
            if (m <= 0) return@forEachIndexed
            val x = slot * i + (slot - w) / 2
            val h = max(((bottom - top) * (m / most)).toFloat(), 3.dp.toPx())
            val round = CornerRadius(min(4.dp.toPx(), h / 2))
            val now = i == weeks.lastIndex
            drawPath(
                Path().apply { addRoundRect(RoundRect(Rect(x, bottom - h, x + w, bottom), topLeft = round, topRight = round)) },
                Color.White.copy(alpha = if (now) 1f else 0.62f),
            )
            // The best week and the present one have their number.
            if (now || m == most) {
                val text = measurer.measure(RideText.distance(m), strong)
                val at = (x + w / 2 - text.size.width / 2).coerceIn(0f, size.width - text.size.width)
                val besideLast = !now && i == weeks.lastIndex - 1 && weeks.last() > 0
                if (!besideLast) drawText(text, topLeft = Offset(at, bottom - h - text.size.height - 2.dp.toPx()))
            }
        }
        val first = measurer.measure("${weeks.size} weeks ago", style)
        val last = measurer.measure("Last 7 days", style)
        drawText(first, topLeft = Offset(0f, bottom + 3.dp.toPx()))
        drawText(last, topLeft = Offset(size.width - last.size.width, bottom + 3.dp.toPx()))
    }
}

/** "Today, 08:12", "Thu 24 Dec, 08:12". */
internal fun rideDate(context: Context, at: Long): String {
    val time = DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_TIME)
    if (DateUtils.isToday(at)) return "Today, $time"
    if (DateUtils.isToday(at + DateUtils.DAY_IN_MILLIS)) return "Yesterday, $time"
    return DateUtils.formatDateTime(
        context,
        at,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY or DateUtils.FORMAT_ABBREV_MONTH,
    ) + ", $time"
}

private fun monthName(context: Context, at: Long): String =
    DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_MONTH_DAY or DateUtils.FORMAT_SHOW_YEAR)
