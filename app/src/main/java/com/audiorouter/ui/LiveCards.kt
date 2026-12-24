package com.audiorouter.ui

import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.audiorouter.R
import com.audiorouter.chat.ChatMessage
import com.audiorouter.live.LiveOffer
import com.audiorouter.ride.track.RideText
import com.audiorouter.ui.design.StatusDot
import com.audiorouter.ui.design.springClick
import com.audiorouter.ui.theme.HangUpRed
import com.audiorouter.ui.theme.LocalEffects
import com.audiorouter.ui.theme.heroColors
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay

/** A ride shared live lasts a day at most: after that its message is history, whatever it says. */
private const val LIVE_MAX_MS = 24 * 60 * 60_000L

internal fun ChatMessage.liveIsOver(now: Long = System.currentTimeMillis()): Boolean = data.optBoolean("over") || now - sortAt > LIVE_MAX_MS

/** A ride shared live, in the chat: follow it while it lasts, afterwards how long it was. */
@Composable
internal fun LiveRideBody(m: ChatMessage, peerName: String, inset: Dp, onOpen: () -> Unit, onMenu: () -> Unit) {
    val context = LocalContext.current
    val over = m.liveIsOver()
    val metres = m.data.optInt("m")
    Column(Modifier.width(248.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(128.dp)
                .springClick(
                    pressed = 0.97f,
                    onClickLabel = if (over) null else "Open the live ride",
                    onLongClickLabel = MESSAGE_OPTIONS,
                    onLongClick = onMenu,
                    surface = Modifier.clip(RoundedCornerShape(18.dp)),
                    onClick = { if (!over) onOpen() },
                ),
        ) {
            RoadScene(Modifier.matchParentSize(), riding = !over)
            LiveTag(
                if (over) "Ended" else "Live",
                live = !over,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp),
            )
        }
        Row(Modifier.padding(horizontal = inset), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        m.outgoing -> if (over) "Your ride" else "Your ride, live"
                        over -> "$peerName's ride"
                        else -> "$peerName is riding"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    when {
                        !over -> "Since ${DateFormat.getTimeFormat(context).format(m.data.optLong("since", m.createdAt))}"
                        metres > 0 -> "${RideText.distance(metres.toDouble())} in ${RideText.duration(m.data.optLong("ms"))}"
                        else -> "The ride is over"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalContentColor.current.copy(alpha = 0.78f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!over) BubbleChip(if (m.outgoing) "Open" else "Follow", strong = !m.outgoing, onClick = onOpen)
        }
    }
}

/** "● Live" on a dark pill; it can lie on any picture. */
@Composable
internal fun LiveTag(text: String, live: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(CircleShape)
            .background(Color(0xFF0B0F18).copy(alpha = 0.55f))
            .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (live) StatusDot(HangUpRed, size = 7.dp, pulse = true)
        Text(text, style = MaterialTheme.typography.labelMedium, color = Color.White)
    }
}

/** "Asha is riding · Follow", over the tabs: one bar for each friend on the way. */
@Composable
internal fun LiveOfferBars(offers: List<LiveOffer>, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (offer in offers) {
            LiveBar(
                icon = R.drawable.ic_ride,
                title = "${offer.name} is riding",
                status = "Live since ${DateFormat.getTimeFormat(context).format(offer.startedAt)}",
                onClick = { onOpen(offer.liveId) },
                action = "Follow",
            )
        }
    }
}

/** A road into the evening in the app's colours. It comes closer while someone is [riding] on it. */
@Composable
internal fun RoadScene(modifier: Modifier = Modifier, riding: Boolean = true) {
    val hero = MaterialTheme.colorScheme.heroColors()
    val moving = riding && LocalEffects.current.ambient
    val time = remember { mutableFloatStateOf(0f) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(moving, lifecycle) {
        if (!moving) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var last = 0L
            while (true) {
                withFrameNanos { now ->
                    if (last != 0L) time.floatValue = (time.floatValue + ((now - last) / 1e9f).coerceAtMost(0.1f)) % 3600f
                    last = now
                }
                delay(25)
            }
        }
    }
    val rider = ImageBitmap.imageResource(R.drawable.rider)
    Canvas(modifier.clipToBounds()) {
        roadScene(time.floatValue, hero[0], hero[1], riding)
        rider(rider, if (riding) time.floatValue else 0f)
    }
}

/** The rider in the left lane of it, swaying a little. */
private fun DrawScope.rider(picture: ImageBitmap, t: Float) {
    val tall = size.height * 0.60f
    val wide = tall * picture.width / picture.height
    val at = Offset(size.width * 0.5f - size.height * 0.29f + sin(t * 0.7f) * size.height * 0.018f, size.height * 0.955f)
    drawOval(Color.Black.copy(alpha = 0.34f), Offset(at.x - wide * 0.36f, at.y - tall * 0.045f), Size(wide * 0.72f, tall * 0.075f))
    rotate(sin(t * 0.7f + 1.4f) * 1.6f, at) {
        drawImage(
            picture,
            dstOffset = IntOffset((at.x - wide / 2).roundToInt(), (at.y - tall).roundToInt()),
            dstSize = IntSize(wide.roundToInt(), tall.roundToInt()),
            filterQuality = FilterQuality.Medium,
        )
    }
}

private fun DrawScope.roadScene(t: Float, first: Color, second: Color, riding: Boolean) {
    val w = size.width
    val h = size.height
    val horizon = h * 0.52f
    val night = Color(0xFF0A0F1E)
    // Sky, warm where the sun goes down.
    drawRect(
        Brush.verticalGradient(
            0f to lerp(first, night, 0.55f),
            0.55f to lerp(second, Color(0xFFFF9E6B), 0.45f),
            1f to Color(0xFFFFD7A3),
            endY = horizon * 1.02f,
        ),
        size = Size(w, horizon + 1),
    )
    val sun = Offset(w * 0.66f, horizon - h * 0.05f)
    drawCircle(Brush.radialGradient(listOf(Color(0xFFFFF1D0).copy(alpha = 0.95f), Color(0xFFFFC98A).copy(alpha = 0.35f), Color.Transparent), sun, h * 0.42f), h * 0.42f, sun)
    drawCircle(Color(0xFFFFF6E0), h * 0.075f, sun)
    // Two rows of hills.
    hills(horizon, h * 0.17f, 0.9f, lerp(lerp(second, night, 0.45f), Color(0xFFFF9E6B), 0.12f))
    hills(horizon, h * 0.09f, 2.3f, lerp(first, night, 0.68f))
    // The land, and the road running to the middle of the horizon.
    drawRect(Brush.verticalGradient(listOf(lerp(first, night, 0.70f), lerp(first, night, 0.88f)), horizon, h), Offset(0f, horizon), Size(w, h - horizon))
    val end = w * 0.5f
    fun x(side: Float, depth: Float) = end + side * w * 0.40f * depth // depth 1: at the lower edge
    fun y(depth: Float) = horizon + (h - horizon) * depth
    drawPath(
        Path().apply {
            moveTo(x(-1f, 0.02f), y(0.0f))
            lineTo(x(1f, 0.02f), y(0.0f))
            lineTo(x(1f, 1.05f), y(1.05f))
            lineTo(x(-1f, 1.05f), y(1.05f))
            close()
        },
        Brush.verticalGradient(listOf(Color(0xFF4A4E5C), Color(0xFF242833)), horizon, h),
    )
    for (side in floatArrayOf(-0.93f, 0.93f)) line(::x, ::y, side, 0.014f, 0.02f, 1.05f, Color.White.copy(alpha = 0.55f))
    // The dashes in the middle come towards you.
    val roll = if (riding) (t * 1.5f) % 1f else 0.35f
    for (k in 0..9) {
        val near = 1f / (0.55f + (k + 1 - roll) * 0.62f)
        val far = 1f / (0.55f + (k + 1.45f - roll) * 0.62f)
        if (far < 1.05f) line(::x, ::y, 0f, 0.016f, far.pow(1.35f), near.pow(1.35f).coerceAtMost(1.05f), Color.White.copy(alpha = 0.9f))
    }
    drawRect(Brush.verticalGradient(listOf(Color(0xFFFFC98A).copy(alpha = 0.28f), Color.Transparent), horizon, horizon + h * 0.2f), Offset(0f, horizon), Size(w, h * 0.2f))
}

/** A painted line on the road from one depth to another. */
private inline fun DrawScope.line(x: (Float, Float) -> Float, y: (Float) -> Float, side: Float, half: Float, far: Float, near: Float, color: Color) {
    val path = Path().apply {
        moveTo(x(side - half, far), y(far))
        lineTo(x(side + half, far), y(far))
        lineTo(x(side + half, near), y(near))
        lineTo(x(side - half, near), y(near))
        close()
    }
    drawPath(path, color)
}

private fun DrawScope.hills(base: Float, tall: Float, phase: Float, color: Color) {
    val path = Path().apply {
        moveTo(0f, base + 1)
        var x = 0f
        while (x <= size.width + 4f) {
            val u = x / size.width * 6.28f
            lineTo(x, base - tall * (0.55f + 0.28f * sin(u * 0.8f + phase) + 0.17f * sin(u * 2.1f + phase * 2.3f)))
            x += 4f
        }
        lineTo(size.width, base + 1)
        close()
    }
    drawPath(path, color)
}
