package com.audiorouter.ui

import android.media.AudioManager
import android.view.TextureView
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.audiorouter.Graph
import com.audiorouter.R
import com.audiorouter.call.CallPhase
import com.audiorouter.chat.ChatMessage
import com.audiorouter.chat.ChatText
import com.audiorouter.chat.MsgState
import com.audiorouter.chat.VideoLanes
import com.audiorouter.media.Photos
import com.audiorouter.media.VideoPlayer
import com.audiorouter.media.Videos
import com.audiorouter.rooms.RoomPhase
import com.audiorouter.ui.design.BlurBehindWindow
import com.audiorouter.ui.design.GlassIconButton
import com.audiorouter.ui.design.Springs
import com.audiorouter.ui.design.springClick
import com.audiorouter.ui.theme.tabular
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** On top of pictures: dark glass that white text and icons stand out on. */
private val Shade = Color.Black.copy(alpha = 0.45f)

/** A video in the chat: its picture, and a play button, how far it is, or a button to get it. [onMenu]: long press. */
@Composable
internal fun VideoThumb(m: ChatMessage, onOpen: (File) -> Unit, onMenu: () -> Unit) {
    val lanes = Graph.chats.videos
    val progress by remember(m.id) { lanes.progress.map { it[m.id] }.distinctUntilChanged() }.collectAsStateWithLifecycle(null)
    val file = m.media?.let(::File)?.takeIf { it.exists() }
    val picture by produceState<ImageBitmap?>(null, m.id, m.media, m.mediaPending) {
        value = withContext(Dispatchers.IO) {
            (lanes.poster(m)?.let { Photos.thumbnail(it, 720) } ?: Videos.tiny(m.data.optString("th")))?.asImageBitmap()
        }
    }
    val noRoom by produceState(false, m.id, m.mediaPending, progress == null) {
        value = m.mediaPending && progress == null && withContext(Dispatchers.IO) { lanes.noRoomFor(m) }
    }
    val waiting = if (m.outgoing) m.state == MsgState.PENDING && file == null else m.mediaPending
    val w = m.data.optInt("w", 16).coerceAtLeast(1)
    val h = m.data.optInt("h", 9).coerceAtLeast(1)
    val action: (() -> Unit)? = when {
        file != null -> ({ onOpen(file) })
        m.mediaPending && progress == null -> ({ lanes.get(m.id) })
        else -> null
    }
    val shape = RoundedCornerShape(18.dp)
    val ground = Color.Black.copy(alpha = 0.28f)
    Box(
        Modifier
            .width(248.dp)
            .aspectRatio((w.toFloat() / h).coerceIn(0.6f, 1.8f))
            .then(
                if (action != null) {
                    Modifier.springClick(
                        pressed = 0.97f,
                        onClickLabel = if (file != null) "Play video" else "Get video",
                        onLongClickLabel = MESSAGE_OPTIONS,
                        onLongClick = onMenu,
                        surface = Modifier
                            .clip(shape)
                            .background(ground),
                        onClick = action,
                    )
                } else {
                    Modifier
                        .clip(shape)
                        .background(ground)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Crossfade(targetState = picture, animationSpec = tween(300), label = "poster") { image ->
            if (image != null) {
                Image(image, contentDescription = "Video", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Box(Modifier.fillMaxSize())
            }
        }
        val now = progress
        when {
            now != null -> ProgressDisc(now.fraction)
            file != null -> Disc(R.drawable.ic_play, "Play video")
            m.mediaPending -> Disc(R.drawable.ic_arrow_downward, "Get video")
        }
        val size = m.data.optLong("size")
        val label = when {
            now != null -> "${stageText(now.stage)} ${(now.fraction * 100).toInt()}%"
            noRoom -> "No room on this phone (${sizeText(size)})"
            waiting && m.outgoing -> "Waiting…"
            m.mediaPending -> "${ChatText.length(m.durationMs)} · ${sizeText(size)}"
            file == null && !m.outgoing -> "Video no longer available"
            else -> ChatText.length(m.durationMs)
        }
        Text(
            label,
            style = MaterialTheme.typography.labelMedium.tabular(),
            color = Color.White,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(8.dp)
                .clip(CircleShape)
                .background(Shade)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

private fun stageText(stage: VideoLanes.Stage): String = when (stage) {
    VideoLanes.Stage.PREPARING -> "Preparing"
    VideoLanes.Stage.SENDING -> "Sending"
    VideoLanes.Stage.GETTING -> "Getting"
}

private fun sizeText(bytes: Long): String = if (bytes >= 1_000_000) "${(bytes + 500_000) / 1_000_000} MB" else "${maxOf(1, bytes / 1000)} KB"

@Composable
private fun Disc(@DrawableRes icon: Int, description: String) {
    Box(
        Modifier
            .size(54.dp)
            .clip(CircleShape)
            .background(Shade)
            .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), contentDescription = description, tint = Color.White, modifier = Modifier.size(28.dp))
    }
}

/** A ring that fills up; turns by itself until there is something to show. */
@Composable
private fun ProgressDisc(fraction: Float) {
    val shown by animateFloatAsState(fraction, tween(400, easing = LinearEasing), label = "progress")
    Box(
        Modifier
            .size(54.dp)
            .clip(CircleShape)
            .background(Shade),
        contentAlignment = Alignment.Center,
    ) {
        if (fraction <= 0.01f) {
            CircularProgressIndicator(Modifier.size(38.dp), color = Color.White, strokeWidth = 3.dp)
        } else {
            Canvas(Modifier.size(38.dp)) {
                val stroke = Stroke(3.dp.toPx(), cap = StrokeCap.Round)
                val inset = stroke.width / 2
                val area = Size(size.width - stroke.width, size.height - stroke.width)
                drawArc(Color.White.copy(alpha = 0.25f), 0f, 360f, false, Offset(inset, inset), area, style = stroke)
                drawArc(Color.White, -90f, 360f * shown.coerceIn(0f, 1f), false, Offset(inset, inset), area, style = stroke)
            }
        }
    }
}

/** A video over the darkened chat, with its own controls. Tap it to show or hide them. */
@Composable
internal fun VideoViewer(file: File, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BlurBehindWindow(radius = 36.dp)
        val context = LocalContext.current
        val view = LocalView.current
        // On a call its sound would get in the way (and into the microphone).
        val muted = remember {
            val call = Graph.calls.state.value
            val room = Graph.rooms.state.value
            (call != null && call.phase != CallPhase.ENDED) || (room != null && room.phase != RoomPhase.ENDED)
        }
        val player = remember(file) { VideoPlayer(context.applicationContext, file, muted) }
        DisposableEffect(player) { onDispose { player.release() } }
        LifecycleStartEffect(player) { onStopOrDispose { player.pause() } }
        val s by player.state.collectAsStateWithLifecycle()
        LaunchedEffect(view) {
            // The volume keys change the video's sound here (in the rest of the app: the call's).
            (view.parent as? DialogWindowProvider)?.window?.volumeControlStream = AudioManager.STREAM_MUSIC
        }
        LaunchedEffect(s.playing) { view.keepScreenOn = s.playing }

        var controls by remember { mutableStateOf(true) }
        var touches by remember { mutableIntStateOf(0) }
        LaunchedEffect(controls, s.playing, touches) {
            if (controls && s.playing) {
                delay(3_000)
                controls = false
            }
        }
        val shown = remember { Animatable(0f) }
        LaunchedEffect(Unit) { shown.animateTo(1f, Springs.spatial()) }

        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = shown.value.coerceIn(0f, 1f) }
                .background(Color.Black.copy(alpha = 0.94f))
                .pointerInput(Unit) { detectTapGestures { controls = !controls } },
            contentAlignment = Alignment.Center,
        ) {
            AndroidView(
                factory = { TextureView(it).apply { surfaceTextureListener = player } },
                // Its real shape is known a moment later; until then it isn't drawn.
                modifier = if (s.width > 0 && s.height > 0) {
                    Modifier.aspectRatio(s.width.toFloat() / s.height, matchHeightConstraintsFirst = false).align(Alignment.Center)
                } else {
                    Modifier.size(1.dp)
                },
            )
            when {
                s.failed -> Text(
                    "This phone can't play this video.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White,
                    modifier = Modifier.padding(32.dp),
                )
                !s.ready -> CircularProgressIndicator(color = Color.White)
            }
            AnimatedVisibility(
                visible = controls || !s.playing,
                enter = fadeIn(tween(160)),
                exit = fadeOut(tween(260)),
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .safeDrawingPadding(),
                ) {
                    GlassIconButton(
                        R.drawable.ic_close,
                        "Close",
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(12.dp),
                        tint = Color.White,
                        onClick = onClose,
                    )
                    if (s.ready && !s.failed) {
                        PlayPause(
                            playing = s.playing,
                            onClick = {
                                touches++
                                player.toggle()
                            },
                            modifier = Modifier.align(Alignment.Center),
                        )
                        Column(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (muted) {
                                Text("No sound during a call", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.8f))
                            }
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(CircleShape)
                                    .background(Shade)
                                    .padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                val time = MaterialTheme.typography.labelMedium.tabular()
                                Text(ChatText.duration(s.positionMs), style = time, color = Color.White)
                                SeekBar(
                                    positionMs = s.positionMs,
                                    durationMs = s.durationMs,
                                    onSeek = {
                                        touches++
                                        player.seekTo(it)
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                                Text(ChatText.length(s.durationMs), style = time, color = Color.White)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayPause(playing: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(72.dp)
            .springClick(
                pressed = 0.88f,
                onClickLabel = if (playing) "Pause" else "Play",
                surface = Modifier
                    .clip(CircleShape)
                    .background(Shade)
                    .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape),
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = playing,
            transitionSpec = {
                (scaleIn(Springs.bouncy(), initialScale = 0.4f) + fadeIn(Springs.effect()))
                    .togetherWith(scaleOut(Springs.effect(), targetScale = 0.4f) + fadeOut(Springs.effect()))
            },
            label = "playPause",
        ) { p ->
            Icon(
                painterResource(if (p) R.drawable.ic_pause else R.drawable.ic_play),
                contentDescription = if (p) "Pause" else "Play",
                tint = Color.White,
                modifier = Modifier.size(36.dp),
            )
        }
    }
}

/** Where the video is; tap or slide along it to jump. */
@Composable
private fun SeekBar(positionMs: Long, durationMs: Long, onSeek: (Long) -> Unit, modifier: Modifier = Modifier) {
    var width by remember { mutableIntStateOf(1) }
    var dragging by remember { mutableStateOf(false) }
    var dragTo by remember { mutableFloatStateOf(0f) }
    val at = if (dragging) dragTo else if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val knob by animateFloatAsState(if (dragging) 1.4f else 1f, Springs.bouncy(), label = "knob")
    fun jump(x: Float) {
        dragTo = (x / width).coerceIn(0f, 1f)
        onSeek((dragTo * durationMs).toLong())
    }
    Canvas(
        modifier
            .height(44.dp)
            .onSizeChanged { width = it.width.coerceAtLeast(1) }
            .semantics {
                contentDescription = "Position in the video"
                stateDescription = "${ChatText.duration(positionMs)} of ${ChatText.length(durationMs)}"
                progressBarRangeInfo = ProgressBarRangeInfo(at, 0f..1f)
                setProgress { to ->
                    onSeek((to.coerceIn(0f, 1f) * durationMs).toLong())
                    true
                }
            }
            .pointerInput(durationMs) { detectTapGestures { jump(it.x) } }
            .pointerInput(durationMs) {
                detectHorizontalDragGestures(
                    onDragStart = {
                        dragging = true
                        jump(it.x)
                    },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                ) { change, _ ->
                    change.consume()
                    jump(change.position.x)
                }
            },
    ) {
        val line = 4.dp.toPx()
        val top = (size.height - line) / 2
        val round = CornerRadius(line / 2)
        drawRoundRect(Color.White.copy(alpha = 0.28f), Offset(0f, top), Size(size.width, line), round)
        drawRoundRect(Color.White, Offset(0f, top), Size(size.width * at, line), round)
        drawCircle(Color.White, 7.dp.toPx() * knob, Offset(size.width * at, size.height / 2))
    }
}
