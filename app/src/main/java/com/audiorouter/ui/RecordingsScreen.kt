package com.audiorouter.ui

import android.text.format.DateUtils
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.audiorouter.Graph
import com.audiorouter.R
import com.audiorouter.call.Recording
import com.audiorouter.call.Recordings
import com.audiorouter.media.VoicePlayer
import com.audiorouter.ui.design.GlassCard
import com.audiorouter.ui.design.GlassDialog
import com.audiorouter.ui.design.GlassIconButton
import com.audiorouter.ui.design.GlassLevel
import com.audiorouter.ui.design.GlassSlider
import com.audiorouter.ui.design.GlassTopBar
import com.audiorouter.ui.design.PulseRings
import com.audiorouter.ui.design.ScreenScaffold
import com.audiorouter.ui.design.Springs
import com.audiorouter.ui.design.springClick
import com.audiorouter.ui.theme.heroColors
import com.audiorouter.ui.theme.tabular
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Calls you recorded (only ever with the other person's OK): play, share or delete. Kept on this phone only. */
@Composable
fun RecordingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<Recording>?>(null) }
    var confirmDelete by remember { mutableStateOf<Recording?>(null) }
    val playing by Graph.player.playing.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        items = withContext(Dispatchers.IO) { Recordings.list(context) }
    }
    // Leaving the screen stops a recording that is playing.
    DisposableEffect(Unit) {
        onDispose { if (Graph.player.playing.value?.id?.startsWith(ID_PREFIX) == true) Graph.player.stop() }
    }

    val listState = rememberLazyListState()
    val scrolled by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 } }
    ScreenScaffold(
        topBar = { GlassTopBar("Recordings", onBack = onBack, solid = scrolled) },
    ) { padding ->
        val list = items
        val bottom = 24.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        when {
            list == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            list.isEmpty() -> Box(
                Modifier
                    .fillMaxSize()
                    .padding(top = padding.calculateTopPadding(), bottom = bottom, start = 24.dp, end = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                GlassCard(padding = PaddingValues(24.dp)) {
                    Column(
                        Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        PulseRings(MaterialTheme.colorScheme.primary, Modifier.size(84.dp), reach = 0.3f) {
                            IconBubble(R.drawable.ic_record, size = 56.dp)
                        }
                        Text("No recordings yet", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "During a call, tap \"Record the call\". The other person is asked first, and the call is only " +
                                "recorded if they agree. Either of you can stop it at any time.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            else -> LazyColumn(
                state = listState,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 4.dp, bottom = bottom),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item { Footnote("Recordings stay on this phone, and go if you uninstall the app. Share one to keep it somewhere else.") }
                items(list, key = { it.file.path }) { rec ->
                    val id = ID_PREFIX + rec.file.name
                    RecordingRow(
                        modifier = Modifier.animateItem(fadeInSpec = null),
                        rec = rec,
                        playing = playing?.takeIf { it.id == id },
                        onPlay = { Graph.player.toggle(id, rec.file) },
                        onSeek = { Graph.player.seekTo(it) },
                        onShare = {
                            runCatching { context.startActivity(Recordings.shareIntent(context, rec)) }
                                .onFailure { context.toast("No app here can take the recording.") }
                        },
                        onDelete = { confirmDelete = rec },
                    )
                }
            }
        }
    }

    confirmDelete?.let { rec ->
        GlassDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete this recording?") },
            text = { Text("The call with ${rec.peerName} on ${dateText(context, rec.startedAt)}. This can't be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    if (Graph.player.playing.value?.id == ID_PREFIX + rec.file.name) Graph.player.stop()
                    scope.launch {
                        withContext(Dispatchers.IO) { Recordings.delete(rec) }
                        items = items?.filterNot { it.file == rec.file }
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
internal fun RecordingRow(
    modifier: Modifier = Modifier,
    rec: Recording,
    playing: VoicePlayer.Playing?,
    onPlay: () -> Unit,
    onSeek: (Float) -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    CardColumn(modifier) {
        // (Inside the card: it cuts off whatever is drawn outside it, like the card's shadow.)
        Column(Modifier.animateContentSize(Springs.spatial())) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = if (playing != null) 0.dp else 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val active = playing != null && !playing.paused
                PlayButton(active, onPlay)
                Column(Modifier.weight(1f)) {
                    Text(rec.peerName, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${dateText(context, rec.startedAt)} · ${clockText(rec.durationMs)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                GlassIconButton(R.drawable.ic_share, "Share", size = 40.dp, level = GlassLevel.Card, onClick = onShare)
                GlassIconButton(R.drawable.ic_delete, "Delete", size = 40.dp, level = GlassLevel.Card, onClick = onDelete)
            }
            if (playing != null) {
                val total = playing.durationMs.coerceAtLeast(1)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 6.dp, end = 16.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GlassSlider(
                        value = (playing.positionMs.toFloat() / total).coerceIn(0f, 1f),
                        onValueChange = onSeek,
                        range = 0f..1f,
                        description = "Position",
                        valueText = clockText(playing.positionMs),
                        modifier = Modifier.weight(1f),
                    )
                    Text(clockText(playing.positionMs), style = MaterialTheme.typography.labelMedium.tabular())
                }
            }
        }
    }
}

/** Play / pause on the palette's gradient, the icon morphing between the two. */
@Composable
private fun PlayButton(active: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val hero = remember(colors.primary, colors.tertiary, colors.primaryContainer) { colors.heroColors() }
    Box(
        Modifier
            .size(48.dp)
            .springClick(
                pressed = 0.9f,
                haptic = true,
                onClickLabel = if (active) "Pause" else "Play",
                surface = Modifier
                    .dropShadow(CircleShape, Shadow(radius = 12.dp, color = hero.first(), offset = DpOffset(0.dp, 4.dp), alpha = 0.35f))
                    .clip(CircleShape)
                    .background(Brush.linearGradient(hero)),
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = active,
            transitionSpec = {
                (scaleIn(Springs.bouncy(), initialScale = 0.5f) + fadeIn(Springs.effect()))
                    .togetherWith(scaleOut(Springs.effect(), targetScale = 0.5f) + fadeOut(Springs.effect()))
            },
            label = "play",
        ) { on ->
            Icon(
                painterResource(if (on) R.drawable.ic_pause else R.drawable.ic_play),
                contentDescription = if (on) "Pause" else "Play",
                tint = Color.White,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

private const val ID_PREFIX = "rec:"

private fun dateText(context: android.content.Context, at: Long): String =
    DateUtils.formatDateTime(
        context,
        at,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
    )

private fun clockText(ms: Long): String {
    val seconds = (ms / 1000).coerceAtLeast(0)
    return if (seconds >= 3600) {
        String.format(Locale.US, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    } else {
        String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)
    }
}
