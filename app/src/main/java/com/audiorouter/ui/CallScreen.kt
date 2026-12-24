package com.audiorouter.ui

import android.os.SystemClock
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.audiorouter.APP_NAME
import com.audiorouter.R
import com.audiorouter.audio.AudioEndpoint
import com.audiorouter.audio.fx.SoundParams
import com.audiorouter.audio.fx.SoundProfile
import com.audiorouter.audio.kind
import com.audiorouter.call.CallPhase
import com.audiorouter.call.CallQuality
import com.audiorouter.call.CallState
import com.audiorouter.call.RecordState
import com.audiorouter.call.RouteStatus
import com.audiorouter.ui.design.AuroraMood
import com.audiorouter.ui.design.BlurBehindWindow
import com.audiorouter.ui.design.GlassButton
import com.audiorouter.ui.design.GlassDialog
import com.audiorouter.ui.design.GlassLevel
import com.audiorouter.ui.design.GlassToggle
import com.audiorouter.ui.design.HeroButton
import com.audiorouter.ui.design.Page
import com.audiorouter.ui.design.PulseRings
import com.audiorouter.ui.design.Springs
import com.audiorouter.ui.design.StatusDot
import com.audiorouter.ui.design.dialogColor
import com.audiorouter.ui.design.glass
import com.audiorouter.ui.design.glassEdge
import com.audiorouter.ui.design.glassFill
import com.audiorouter.ui.design.pressScale
import com.audiorouter.ui.design.rememberLast
import com.audiorouter.ui.design.springClick
import com.audiorouter.ui.theme.Appearance
import com.audiorouter.ui.theme.CallGreen
import com.audiorouter.ui.theme.CallGreenBrush
import com.audiorouter.ui.theme.CallTheme
import com.audiorouter.ui.theme.HangUpBrush
import com.audiorouter.ui.theme.HangUpRed
import com.audiorouter.ui.theme.InUseGreen
import com.audiorouter.ui.theme.LocalEffects
import com.audiorouter.ui.theme.WarningAmber
import com.audiorouter.ui.theme.avatarColor
import com.audiorouter.ui.theme.tabular
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class CallActions(
    val answer: () -> Unit,
    val decline: () -> Unit,
    val hangUp: () -> Unit,
    val setMuted: (Boolean) -> Unit,
    val chooseInput: (String) -> Unit,
    val chooseOutput: (String) -> Unit,
    val changeSound: ((SoundParams) -> SoundParams) -> Unit,
    val resetSound: () -> Unit,
    /** Riding: don't answer by itself after all. */
    val cancelAutoAnswer: () -> Unit = {},
    /** Asks them to agree to recording. Returns why it can't, or null. */
    val requestRecording: () -> String? = { null },
    val answerRecording: (Boolean) -> Unit = {},
    val stopRecording: () -> Unit = {},
    val learnNoise: () -> Unit = {},
    val forgetNoise: () -> Unit = {},
    /** Not answered: record a voice message for them instead. */
    val leaveVoiceMessage: () -> Unit = {},
    /** Closes the "call ended" screen. */
    val close: () -> Unit = {},
    /** The chat with them, while the call carries on (null: no button). */
    val openChat: (() -> Unit)? = null,
)

/** Which sheet is open over the call screen. */
private enum class CallSheet { MIC, OUTPUT, SOUND }

/** What the middle of the screen shows. */
private enum class CallStage { PREVIEW, LIVE, VOICEMAIL, NONE }

private val RecordRed = Color(0xFFFF6B6B)

/**
 * The call: always dark, in the other person's own colour (the one their avatar has everywhere
 * in the app), on a slowly moving glow. Glass for everything you can change; green and red,
 * glowing, for answering and hanging up.
 */
@Composable
fun CallScreen(
    state: CallState,
    route: RouteStatus,
    preview: Pair<AudioEndpoint?, AudioEndpoint?>,
    sound: SoundParams,
    actions: CallActions,
    soundProfile: SoundProfile = SoundProfile.EVERYDAY,
    appearance: Appearance = Appearance(),
) {
    val incomingRinging = state.ringsHere
    val ended = state.phase == CallPhase.ENDED
    var sheet by rememberSaveable { mutableStateOf<CallSheet?>(null) }
    LaunchedEffect(ended, incomingRinging) {
        if (ended || incomingRinging) sheet = null
    }
    val theirs = remember(state.peerName) { avatarColor(state.peerName) }

    CallTheme(seed = theirs, appearance = appearance) {
        Page(AuroraMood.Call.copy(tint = theirs)) {
            Column(
                Modifier
                    .fillMaxSize()
                    .safeDrawingPadding(),
            ) {
                // Caller at the top, devices below; scrolls on small screens.
                BoxWithConstraints(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .heightIn(min = maxHeight)
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            CallerInfo(state, ended)
                            val autoAt = rememberLast(state.autoAnswerAt?.takeIf { incomingRinging })
                            AnimatedVisibility(
                                visible = incomingRinging && state.autoAnswerAt != null,
                                enter = fadeIn() + expandVertically(Springs.spatial()),
                                exit = fadeOut() + shrinkVertically(Springs.spatial()),
                            ) {
                                autoAt?.let { AutoAnswerChip(it, actions.cancelAutoAnswer) }
                            }
                        }
                        Spacer(Modifier.height(24.dp))
                        val stage = when {
                            incomingRinging -> CallStage.PREVIEW
                            ended && state.offerVoicemail -> CallStage.VOICEMAIL
                            !ended -> CallStage.LIVE
                            else -> CallStage.NONE
                        }
                        AnimatedContent(
                            targetState = stage,
                            transitionSpec = {
                                (fadeIn(tween(260, delayMillis = 80)) + slideInVertically(Springs.spatial()) { it / 6 })
                                    .togetherWith(fadeOut(tween(140)))
                            },
                            label = "stage",
                        ) { shown ->
                            when (shown) {
                                CallStage.PREVIEW -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text(
                                        "When you answer",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(start = 6.dp),
                                    )
                                    RouteTiles(preview.first, preview.second, null, null, onMic = null, onSound = null)
                                }
                                CallStage.VOICEMAIL -> VoicemailCard(state.peerName, actions)
                                CallStage.LIVE -> Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    RouteTiles(
                                        mic = route.input ?: preview.first,
                                        sound = route.output ?: preview.second,
                                        actualMic = route.actualInput,
                                        actualSound = route.actualOutput,
                                        onMic = { sheet = CallSheet.MIC },
                                        onSound = { sheet = CallSheet.OUTPUT },
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        RecordButton(state, actions)
                                        actions.openChat?.let { MessagesButton(it) }
                                    }
                                }
                                CallStage.NONE -> Spacer(Modifier.height(1.dp))
                            }
                        }
                    }
                }
                AnimatedVisibility(
                    visible = !(ended && state.offerVoicemail),
                    enter = fadeIn() + expandVertically(Springs.spatial()),
                    exit = fadeOut() + shrinkVertically(Springs.spatial()),
                ) {
                    CallControls(state, incomingRinging, ended, actions, onSound = { sheet = CallSheet.SOUND })
                }
            }
        }

        when (sheet) {
            CallSheet.MIC -> DeviceSheet("Mic", route.inputs, route.input, route.actualInput, actions.chooseInput) { sheet = null }
            CallSheet.OUTPUT -> DeviceSheet("Sound", route.outputs, route.output, route.actualOutput, actions.chooseOutput) { sheet = null }
            CallSheet.SOUND -> SoundSheet(sound, soundProfile, state, actions) { sheet = null }
            null -> Unit
        }

        if (state.recording == RecordState.ASKED && !ended) {
            GlassDialog(
                onDismissRequest = { actions.answerRecording(false) },
                icon = {
                    IconBubble(R.drawable.ic_record, size = 52.dp, container = RecordRed.copy(alpha = 0.22f), content = RecordRed)
                },
                title = { Text("Record this call?") },
                text = {
                    Text(
                        "${state.peerName} wants to record this call. The recording stays on their phone. " +
                            "Either of you can stop it at any time.",
                    )
                },
                confirmButton = { TextButton(onClick = { actions.answerRecording(true) }) { Text("Allow") } },
                dismissButton = { TextButton(onClick = { actions.answerRecording(false) }) { Text("Don't allow") } },
            )
        }
    }
}

/** SystemClock.elapsedRealtime(), updated twice a second while shown. */
@Composable
private fun rememberNow(): Long {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(500)
        }
    }
    return now
}

private fun clock(ms: Long): String {
    val seconds = (ms / 1000).coerceAtLeast(0)
    return String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)
}

@Composable
private fun CallerInfo(state: CallState, ended: Boolean) {
    val colors = MaterialTheme.colorScheme
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier
                .glass(CircleShape, GlassLevel.Clear, shadow = false)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(painterResource(R.drawable.ic_brand), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(16.dp))
            Text("$APP_NAME call", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        }
        val recorded = state.recording == RecordState.RECORDING || state.recording == RecordState.PEER_RECORDING
        val chips = listOf(recorded, state.peerMuted, state.peerRiding).count { it }
        CallAvatar(
            state.peerName,
            ripples = state.phase == CallPhase.RINGING || state.phase == CallPhase.CONNECTING || state.phase == CallPhase.RECONNECTING,
            // More to say below it: it makes room, so that the buttons stay on the screen.
            small = !ended && (state.notice != null || chips > 1),
        )
        Text(
            state.peerName,
            style = MaterialTheme.typography.displaySmall,
            color = colors.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        // The status line slides to its next phase ("Ringing…", "0:42", "Call ended"); the timer
        // ticks in place.
        AnimatedContent(
            targetState = state.phase to callStatusText(state),
            contentKey = { it.first },
            transitionSpec = {
                (fadeIn(tween(220, delayMillis = 60)) + slideInVertically(Springs.spatial()) { it / 2 })
                    .togetherWith(fadeOut(tween(120)) + slideOutVertically(tween(160)) { -it / 2 })
            },
            label = "status",
        ) { (phase, text) ->
            Text(
                text,
                style = MaterialTheme.typography.titleMedium.tabular(),
                color = if (phase == CallPhase.ENDED) colors.error else colors.onSurface.copy(alpha = 0.85f),
                textAlign = TextAlign.Center,
            )
        }
        if (!ended) state.quality?.let { QualityChip(it, state.lowData) }
        if (!ended) StatusChips(state)
        state.notice?.let { Notice(it) }
    }
}

/**
 * Their avatar, big, glowing in their colour. While it rings or connects, soft ripples spread
 * from it; it settles in with a little spring when the screen opens.
 */
@Composable
private fun CallAvatar(name: String, ripples: Boolean, small: Boolean) {
    val glow = remember(name) { avatarColor(name) }
    val arrival = remember { Animatable(0.82f) }
    LaunchedEffect(Unit) { arrival.animateTo(1f, Springs.bouncy()) }
    val avatar by animateDpAsState(if (small) 92.dp else 132.dp, Springs.spatial(), label = "avatar")
    Box(
        Modifier
            .padding(vertical = 8.dp)
            .size(avatar * 1.65f)
            .graphicsLayer {
                scaleX = arrival.value
                scaleY = arrival.value
            },
        contentAlignment = Alignment.Center,
    ) {
        if (ripples && LocalEffects.current.ambient) Ripples(Color.White, avatar)
        Avatar(
            name,
            size = avatar,
            modifier = Modifier
                .dropShadow(CircleShape, Shadow(radius = 46.dp, color = glow, alpha = 0.7f))
                .border(3.dp, Color.White.copy(alpha = 0.35f), CircleShape),
        )
    }
}

/** Filled rings spreading out from a circle of [from] across, one after another, fading. */
@Composable
private fun Ripples(color: Color, from: Dp, rings: Int = 3, periodMs: Int = 2700) {
    val t by rememberInfiniteTransition(label = "ripples").animateFloat(
        0f,
        1f,
        infiniteRepeatable(tween(periodMs, easing = LinearEasing), RepeatMode.Restart),
        label = "t",
    )
    Canvas(Modifier.fillMaxSize()) {
        val start = from.toPx() / 2f
        val end = size.minDimension / 2f
        repeat(rings) { i ->
            val p = (t + i / rings.toFloat()) % 1f
            val eased = FastOutSlowInEasing.transform(p)
            drawCircle(color.copy(alpha = 0.2f * (1f - p)), radius = start + (end - start) * eased)
        }
    }
}

/** Riding: "Answering by itself in 3 s", with a way to let it ring instead. */
@Composable
private fun AutoAnswerChip(at: Long, onCancel: () -> Unit) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(at) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(200)
        }
    }
    val left = ((at - now + 999) / 1000).coerceAtLeast(0)
    Row(
        Modifier
            .glass(CircleShape, GlassLevel.Card, shadow = false)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            if (left > 0) "Answering by itself in $left s" else "Answering…",
            style = MaterialTheme.typography.labelLarge.tabular(),
            color = MaterialTheme.colorScheme.onSurface,
        )
        TextButton(onClick = onCancel) { Text("Let it ring") }
    }
}

/** What the other phone told us: they muted, they're riding, someone is recording. */
@Composable
private fun StatusChips(state: CallState) {
    val first = state.peerName.substringBefore(' ')
    val recording = when (state.recording) {
        RecordState.RECORDING -> "Recording"
        RecordState.PEER_RECORDING -> "$first is recording"
        else -> null
    }
    if (recording == null && !state.peerMuted && !state.peerRiding) return
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (recording != null) {
            val since = state.recordingSince
            val now = rememberNow()
            StatusChip(R.drawable.ic_record, if (since != null) "$recording · ${clock(now - since)}" else recording, RecordRed)
        }
        if (state.peerMuted) StatusChip(R.drawable.ic_mic_off, "$first muted their mic")
        if (state.peerRiding) StatusChip(R.drawable.ic_ride, "$first is riding")
    }
}

@Composable
private fun StatusChip(@DrawableRes icon: Int, text: String, tint: Color = MaterialTheme.colorScheme.onSurface) {
    Row(
        Modifier
            .glass(CircleShape, GlassLevel.Clear, shadow = false)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
        Text(text, style = MaterialTheme.typography.labelMedium.tabular(), color = MaterialTheme.colorScheme.onSurface)
    }
}

/** "● Direct · ping 42 ms · …", with a dot that turns amber or red as the connection gets worse. */
@Composable
private fun QualityChip(q: CallQuality, lowData: Boolean) {
    val rtt = q.rttMs ?: 0
    val loss = q.lossPercent ?: 0.0
    val dot = when {
        rtt > 400 || loss > 8 -> Color(0xFFFF8A80)
        rtt > 200 || loss > 3 -> WarningAmber
        else -> InUseGreen
    }
    Row(
        Modifier
            .glass(CircleShape, GlassLevel.Clear, shadow = false)
            .padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        StatusDot(dot, size = 8.dp)
        Text(qualityText(q, lowData), style = MaterialTheme.typography.labelMedium.tabular(), color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun Notice(text: String) {
    Row(
        Modifier
            .glass(MaterialTheme.shapes.medium, GlassLevel.Clear, shadow = false, fill = WarningAmber.copy(alpha = 0.14f))
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(painterResource(R.drawable.ic_warning), contentDescription = null, tint = WarningAmber, modifier = Modifier.size(18.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

/** The call's mic and sound side by side on glass; tap one to change it. */
@Composable
private fun RouteTiles(
    mic: AudioEndpoint?,
    sound: AudioEndpoint?,
    actualMic: AudioEndpoint?,
    actualSound: AudioEndpoint?,
    onMic: (() -> Unit)?,
    onSound: (() -> Unit)?,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CallRouteTile(
            "Mic",
            mic,
            actualMic,
            onMic,
            Modifier
                .weight(1f)
                .fillMaxHeight(),
        )
        CallRouteTile(
            "Sound",
            sound,
            actualSound,
            onSound,
            Modifier
                .weight(1f)
                .fillMaxHeight(),
        )
    }
}

/** "Mic · BTSB-007NB". Warns when the phone is really using something else. */
@Composable
private fun CallRouteTile(role: String, chosen: AudioEndpoint?, actual: AudioEndpoint?, onClick: (() -> Unit)?, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val surface = Modifier.glass(MaterialTheme.shapes.large, GlassLevel.Card, shadow = false)
    Column(
        modifier
            .then(
                if (onClick != null) {
                    Modifier.springClick(pressed = 0.96f, onClickLabel = "Change ${role.lowercase()}", surface = surface, onClick = onClick)
                } else {
                    surface
                },
            )
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBubble(
                chosen?.kind?.icon ?: R.drawable.ic_smartphone,
                size = 38.dp,
                container = colors.primaryContainer,
                content = colors.onPrimaryContainer,
            )
            Spacer(Modifier.weight(1f))
            if (onClick != null) {
                Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(role, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            Text(
                chosen?.shortName ?: "Phone's choice",
                style = MaterialTheme.typography.titleSmall,
                color = colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (chosen != null && actual != null && !actual.sameDeviceAs(chosen)) {
                Text("Phone is using ${actual.shortName}", style = MaterialTheme.typography.bodySmall, color = WarningAmber, maxLines = 2)
            }
        }
    }
}

/** A glass pill with an icon: the quieter things you can do during a call. */
@Composable
private fun CallPill(@DrawableRes icon: Int, text: String, onClick: () -> Unit, iconTint: Color = MaterialTheme.colorScheme.onSurface, enabled: Boolean = true) {
    Row(
        Modifier
            .graphicsLayer { alpha = if (enabled) 1f else 0.5f }
            .springClick(
                enabled = enabled,
                pressed = 0.95f,
                surface = Modifier.glass(CircleShape, GlassLevel.Card, shadow = false),
                onClick = onClick,
            )
            .padding(start = 14.dp, end = 18.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = iconTint, modifier = Modifier.size(18.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
    }
}

/** "Record" (asks them first), "Asking…" or "Stop recording". */
@Composable
private fun RecordButton(state: CallState, actions: CallActions) {
    val context = LocalContext.current
    val live = state.phase == CallPhase.ACTIVE || state.phase == CallPhase.RECONNECTING
    if (!live && state.recording == RecordState.NONE) return
    val first = state.peerName.substringBefore(' ')
    val (icon, label) = when (state.recording) {
        RecordState.NONE, RecordState.ASKED -> R.drawable.ic_record to "Record"
        RecordState.ASKING -> R.drawable.ic_close to "Asking $first…"
        RecordState.RECORDING, RecordState.PEER_RECORDING -> R.drawable.ic_stop to "Stop recording"
    }
    CallPill(
        icon = icon,
        text = label,
        iconTint = RecordRed,
        enabled = state.recording != RecordState.ASKED,
        onClick = {
            if (state.recording == RecordState.NONE) {
                actions.requestRecording()?.let { context.toast(it) }
            } else {
                actions.stopRecording()
            }
        },
    )
}

/** "Messages": the chat with them, to send a place or a photo while you talk. */
@Composable
private fun MessagesButton(onClick: () -> Unit) {
    CallPill(R.drawable.ic_chat, "Messages", onClick)
}

/** Not answered: "Leave a voice message", which they get the next time their phone is online. */
@Composable
private fun VoicemailCard(name: String, actions: CallActions) {
    val first = name.substringBefore(' ')
    Column(
        Modifier
            .fillMaxWidth()
            .glass(MaterialTheme.shapes.extraLarge, GlassLevel.Card, shadow = false)
            .padding(horizontal = 20.dp, vertical = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        IconBubble(R.drawable.ic_voicemail, size = 52.dp)
        Text(
            "Leave $first a voice message instead? It reaches them as soon as their phone is online.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        HeroButton("Leave a voice message", onClick = actions.leaveVoiceMessage, icon = R.drawable.ic_voicemail)
        TextButton(onClick = actions.close) { Text("Close") }
    }
}

@Composable
private fun CallControls(
    state: CallState,
    incomingRinging: Boolean,
    ended: Boolean,
    actions: CallActions,
    onSound: () -> Unit,
) {
    AnimatedContent(
        targetState = incomingRinging,
        transitionSpec = {
            (fadeIn(tween(240, delayMillis = 80)) + scaleIn(Springs.spatial(), initialScale = 0.88f))
                .togetherWith(fadeOut(tween(120)))
        },
        label = "controls",
    ) { ringing ->
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 20.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.Bottom,
        ) {
            if (ringing) {
                BigCallButton(R.drawable.ic_call_end, "Decline", HangUpBrush, HangUpRed, actions.decline)
                BigCallButton(R.drawable.ic_call, "Answer", CallGreenBrush, CallGreen, actions.answer, invite = true)
            } else {
                RoundToggle(
                    icon = if (state.muted) R.drawable.ic_mic_off else R.drawable.ic_mic,
                    label = if (state.muted) "Muted" else "Mute",
                    description = "Mute",
                    checked = state.muted,
                    enabled = !ended,
                    onChange = actions.setMuted,
                )
                BigCallButton(R.drawable.ic_call_end, "Hang up", HangUpBrush, HangUpRed, actions.hangUp, enabled = !ended)
                RoundButton(R.drawable.ic_tune, "Sound", description = "Call sound", enabled = !ended, onClick = onSound)
            }
        }
    }
}

/** A round button with its name under it. The button itself carries the name for screen readers. */
@Composable
private fun Labeled(label: String, button: @Composable () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        button()
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .padding(top = 8.dp)
                .clearAndSetSemantics { },
        )
    }
}

private val RoundSize = 66.dp

/** Mute: glass when off, solid white when on, with a spring on each press. */
@Composable
private fun RoundToggle(
    @DrawableRes icon: Int,
    label: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Labeled(label) {
        GlassToggle(
            icon = icon,
            description = description,
            checked = checked,
            onChange = onChange,
            size = RoundSize,
            enabled = enabled,
            checkedFill = Color.White,
            checkedTint = MaterialTheme.colorScheme.surfaceContainerLowest,
        )
    }
}

/** A round glass button with its name under it. */
@Composable
private fun RoundButton(@DrawableRes icon: Int, label: String, description: String, enabled: Boolean, onClick: () -> Unit) {
    Labeled(label) {
        Box(
            Modifier
                .size(RoundSize)
                .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
                .springClick(
                    enabled = enabled,
                    pressed = 0.9f,
                    onClickLabel = description,
                    surface = Modifier
                        .clip(CircleShape)
                        .background(glassFill(GlassLevel.Card))
                        .border(1.dp, glassEdge(), CircleShape),
                    onClick = onClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(icon), contentDescription = description, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(28.dp))
        }
    }
}

/**
 * Answer, decline, hang up: big, in green or red, glowing. [invite] (answer) breathes and sends
 * out rings so it's the first thing the eye finds.
 */
@Composable
private fun BigCallButton(
    @DrawableRes icon: Int,
    label: String,
    brush: Brush,
    glow: Color,
    onClick: () -> Unit,
    enabled: Boolean = true,
    invite: Boolean = false,
) {
    val breathing = invite && enabled && LocalEffects.current.ambient
    val breath = if (breathing) {
        rememberInfiniteTransition(label = "breath").animateFloat(
            initialValue = 1f,
            targetValue = 1.07f,
            animationSpec = infiniteRepeatable(tween(700, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "scale",
        ).value
    } else {
        1f
    }
    Labeled(label) {
        PulseRings(glow, Modifier.size(112.dp), active = breathing, rings = 2, periodMs = 1900, reach = 0.3f) {
            Box(
                Modifier
                    .size(78.dp)
                    .graphicsLayer {
                        scaleX = breath
                        scaleY = breath
                        alpha = if (enabled) 1f else 0.45f
                    }
                    .springClick(
                        enabled = enabled,
                        pressed = 0.88f,
                        haptic = true,
                        onClickLabel = label,
                        surface = Modifier
                            .dropShadow(CircleShape, Shadow(radius = 22.dp, color = glow, offset = DpOffset(0.dp, 8.dp), alpha = if (enabled) 0.5f else 0f))
                            .clip(CircleShape)
                            .background(brush)
                            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.45f), Color.Transparent)), CircleShape),
                        onClick = onClick,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(icon), contentDescription = label, tint = Color.White, modifier = Modifier.size(34.dp))
            }
        }
    }
}

/** A bottom sheet on dark glass, the call blurred behind it where the phone allows. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GlassSheet(onDismiss: () -> Unit, sheetState: SheetState, content: @Composable () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = dialogColor(),
        contentColor = MaterialTheme.colorScheme.onSurface,
        scrimColor = Color.Black.copy(alpha = 0.45f),
        dragHandle = { BottomSheetDefaults.DragHandle(color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)) },
    ) {
        BlurBehindWindow()
        content()
    }
}

/** Pick the call's mic or output, with "In use" on the one the phone is really using. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DeviceSheet(
    title: String,
    devices: List<AudioEndpoint>,
    chosen: AudioEndpoint?,
    actual: AudioEndpoint?,
    onChoose: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    GlassSheet(onDismiss, sheetState) {
        Column(
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp))
            if (devices.isEmpty()) {
                Text(
                    "Devices show up here once the call's sound has started.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(8.dp),
                )
            }
            devices.forEach { device ->
                val selected = device.key == chosen?.key
                val inUse = actual != null && actual.sameDeviceAs(device)
                DeviceOption(device, selected, inUse, phoneUsing = actual?.takeIf { selected && !inUse }) {
                    onChoose(device.key)
                    scope.launch { sheetState.hide() }.invokeOnCompletion {
                        if (!sheetState.isVisible) onDismiss()
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceOption(
    device: AudioEndpoint,
    selected: Boolean,
    inUse: Boolean,
    phoneUsing: AudioEndpoint?,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val fill by animateColorAsState(if (selected) colors.primary.copy(alpha = 0.16f) else Color.Transparent, Springs.effect(), label = "option")
    Row(
        Modifier
            .fillMaxWidth()
            .pressScale(interaction, 0.98f)
            .clip(MaterialTheme.shapes.medium)
            .background(fill)
            .selectable(selected = selected, interactionSource = interaction, indication = ripple(), role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        IconBubble(
            device.kind.icon,
            container = if (selected) colors.primaryContainer else colors.surfaceContainerHighest,
            content = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
        )
        Column(Modifier.weight(1f)) {
            Text(device.shortName, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val detail = when {
                inUse -> "In use"
                phoneUsing != null -> "Phone is using ${phoneUsing.shortName}"
                device.label != device.shortName -> device.label.substringBefore(" · ")
                else -> null
            }
            if (detail != null) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        inUse -> InUseGreen
                        phoneUsing != null -> WarningAmber
                        else -> colors.onSurfaceVariant
                    },
                )
            }
        }
        RadioButton(selected = selected, onClick = null)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SoundSheet(sound: SoundParams, profile: SoundProfile, state: CallState, actions: CallActions, onDismiss: () -> Unit) {
    GlassSheet(onDismiss, rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
        ) {
            val riding = profile == SoundProfile.RIDING
            Text(if (riding) "Riding sound" else "Call sound", style = MaterialTheme.typography.headlineSmall)
            Text(
                if (riding) {
                    "You're riding, so the call uses your riding sound. Changes apply right away and are kept for your next rides."
                } else {
                    "Changes apply right away and are kept for your next calls."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp, bottom = 12.dp),
            )
            SoundControls(
                sound,
                onChange = actions.changeSound,
                onReset = actions.resetSound,
                noiseExtra = { NoiseLearnRow(state, actions) },
            )
        }
    }
}

/** Noise reduction: learn the noise around you now (3 s of you not talking), or forget it. */
@Composable
private fun NoiseLearnRow(state: CallState, actions: CallActions) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                when {
                    state.noiseLearning -> "Listening… don't talk"
                    state.noiseLearned -> "Learned for this mic"
                    else -> "Not learned for this mic yet"
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                if (state.noiseLearning) {
                    "3 seconds of the noise around you"
                } else {
                    "It follows the noise by itself. Learning it once works better from the start."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.noiseLearning) {
            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        } else {
            if (state.noiseLearned) TextButton(onClick = actions.forgetNoise) { Text("Forget") }
            GlassButton(if (state.noiseLearned) "Again" else "Learn", onClick = actions.learnNoise)
        }
    }
}

private fun qualityText(q: CallQuality, lowData: Boolean): String = buildList {
    add(if (q.relayed) "Via relay" else "Direct")
    if (lowData) add("data saver")
    q.rttMs?.let { add("ping $it ms") }
    q.lossPercent?.let { add(String.format(Locale.US, "loss %.1f%%", it)) }
    q.jitterBufferMs?.let { add("buffer $it ms") }
}.joinToString(" · ")
