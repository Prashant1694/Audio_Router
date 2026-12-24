package com.audiorouter.ui

import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.audiorouter.R
import com.audiorouter.ride.track.RideStats
import com.audiorouter.ride.track.RideText
import com.audiorouter.ui.design.springClick
import com.audiorouter.ui.theme.heroColors
import com.audiorouter.ui.theme.tabular
import kotlin.math.max

/** What's around the map while a ride is played: the moment, the speed then, and the way to slide along. */
@Composable
internal fun ReplayHud(
    map: WorldMapState,
    stats: RideStats,
    replay: Replay,
    onClose: () -> Unit,
    /** How many pixels it covers at the bottom and, with the phone on its side, on the left. */
    onPanel: (bottom: Int, left: Int) -> Unit,
) {
    val context = LocalContext.current
    val clock = remember(context) { DateFormat.getTimeFormat(context) }
    val insets = WindowInsets.safeDrawing
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > maxHeight && maxHeight < 560.dp
        val low = with(LocalDensity.current) { WIDE_BOTTOM.roundToPx() }
        Row(
            Modifier
                .windowInsetsPadding(insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HudButton(R.drawable.ic_arrow_back, "Back to the report", onClick = onClose)
            Column(
                Modifier
                    .hud(CircleShape)
                    .padding(horizontal = 20.dp, vertical = 7.dp),
            ) {
                Text(clock.format(replay.at), style = MaterialTheme.typography.titleMedium.tabular(), color = Color.White)
                Text("Replay", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.7f))
            }
        }
        CameraButtons(
            map,
            Modifier
                .align(if (wide) Alignment.CenterEnd else Alignment.TopEnd)
                .windowInsetsPadding(insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(end = 12.dp, top = if (wide) 0.dp else 76.dp),
        )
        MapNotice(
            replay.skipped?.let { "A break of ${RideText.duration(it.ms)}" } ?: if (map.offline) "No internet here: the map can't be loaded." else null,
            Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(insets.only(WindowInsetsSides.Top))
                .padding(top = 84.dp, start = 72.dp, end = 72.dp),
        )
        if (wide) {
            MapCredit(
                Modifier
                    .align(Alignment.BottomEnd)
                    .windowInsetsPadding(insets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(12.dp),
            )
        }
        Column(
            Modifier
                .align(if (wide) Alignment.BottomStart else Alignment.BottomCenter)
                .onSizeChanged { if (wide) onPanel(low, it.width) else onPanel(it.height, 0) }
                .windowInsetsPadding(insets.only(WindowInsetsSides.Bottom + if (wide) WindowInsetsSides.Start else WindowInsetsSides.Horizontal))
                .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
                .widthIn(max = if (wide) 372.dp else 536.dp)
                .fillMaxWidth(),
        ) {
            if (!wide) MapCredit(Modifier.padding(start = 6.dp, bottom = 8.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .hud(RoundedCornerShape(30.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    SpeedDial(map.speed)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Column {
                            Text(map.road ?: map.place ?: "On the way", style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                if (map.road != null) map.place.orEmpty() else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.75f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            LiveNumber(RideText.distance(replay.metres), "of ${RideText.distance(stats.distanceM)}", Modifier.weight(1f))
                            LiveNumber(RideText.clock(replay.at - stats.startedAt), "since the start", Modifier.weight(1f))
                        }
                    }
                }
                WaySlider(stats, replay)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(width = 64.dp, height = 44.dp)
                            .springClick(pressed = 0.92f, onClickLabel = "Change how fast it's played", surface = Modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.12f)), onClick = replay::nextRate),
                        contentAlignment = Alignment.Center,
                    ) { Text("×${replay.rate.toInt()}", style = MaterialTheme.typography.titleSmall.tabular(), color = Color.White, textAlign = TextAlign.Center) }
                    Spacer(Modifier.weight(1f))
                    PlayPause(replay.playing, replay.atEnd, replay::toggle)
                    Spacer(Modifier.weight(1f))
                    Box(
                        Modifier
                            .size(width = 64.dp, height = 44.dp)
                            .springClick(pressed = 0.92f, onClickLabel = "Back to the start", surface = Modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.12f))) {
                                replay.seek(0f)
                                replay.play()
                            },
                        contentAlignment = Alignment.Center,
                    ) { Icon(painterResource(R.drawable.ic_replay), contentDescription = "From the start", tint = Color.White, modifier = Modifier.size(22.dp)) }
                }
            }
        }
    }
}

@Composable
private fun PlayPause(playing: Boolean, atEnd: Boolean, onClick: () -> Unit) {
    val what = if (playing) "Pause" else if (atEnd) "Play again" else "Play"
    Box(
        Modifier
            .size(60.dp)
            .springClick(
                pressed = 0.9f,
                haptic = true,
                onClickLabel = what,
                surface = Modifier.clip(CircleShape).background(Brush.linearGradient(MaterialTheme.colorScheme.heroColors())),
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play), contentDescription = what, tint = Color.White, modifier = Modifier.size(30.dp))
    }
}

/** The whole way as a strip of its speeds; slide along it to any place. */
@Composable
private fun WaySlider(stats: RideStats, replay: Replay) {
    val profile = remember(stats) { stats.profile(120) }
    val top = remember(profile) { max(profile.mps.max(), 1f) }
    val hero = MaterialTheme.colorScheme.heroColors()
    val move by rememberUpdatedState { x: Float, width: Int -> replay.seek((x / width).coerceIn(0f, 1f)) }
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(46.dp)
            .semantics {
                contentDescription = "Place on the way"
                stateDescription = "${RideText.distance(replay.metres)} of ${RideText.distance(stats.distanceM)}"
                progressBarRangeInfo = ProgressBarRangeInfo(replay.part, 0f..1f)
                setProgress {
                    replay.seek(it)
                    true
                }
            }
            .pointerInput(stats) { detectTapGestures { move(it.x, size.width) } }
            .pointerInput(stats) {
                var before = false
                detectHorizontalDragGestures(
                    onDragStart = {
                        before = replay.playing
                        replay.pause()
                        move(it.x, size.width)
                    },
                    onDragEnd = { if (before && !replay.atEnd) replay.play() },
                    onDragCancel = { if (before && !replay.atEnd) replay.play() },
                ) { change, _ ->
                    change.consume()
                    move(change.position.x, size.width)
                }
            },
    ) {
        val bottom = size.height - 6.dp.toPx()
        val area = Path().apply {
            moveTo(0f, bottom)
            profile.mps.forEachIndexed { i, v -> lineTo(size.width * i / (profile.size - 1), bottom - (bottom - 4.dp.toPx()) * (v / top)) }
            lineTo(size.width, bottom)
            close()
        }
        val x = size.width * replay.part
        drawPath(area, Color.White.copy(alpha = 0.18f))
        clipRect(right = x) { drawPath(area, Brush.horizontalGradient(hero, 0f, size.width)) }
        drawLine(Color.White.copy(alpha = 0.35f), Offset(0f, bottom), Offset(size.width, bottom), 2.dp.toPx(), StrokeCap.Round)
        drawLine(Color.White, Offset(x, 2.dp.toPx()), Offset(x, bottom), 2.dp.toPx(), StrokeCap.Round)
        drawCircle(Color.White, 7.dp.toPx(), Offset(x, bottom))
    }
}
