package com.audiorouter.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.audiorouter.R
import com.audiorouter.audio.AudioEndpoint
import com.audiorouter.audio.fx.SoundParams
import com.audiorouter.call.CallDirection
import com.audiorouter.call.CallPhase
import com.audiorouter.call.CallQuality
import com.audiorouter.call.CallState
import com.audiorouter.call.RouteStatus
import kotlinx.coroutines.delay
import java.util.Locale

class CallActions(
    val answer: () -> Unit,
    val decline: () -> Unit,
    val hangUp: () -> Unit,
    val setMuted: (Boolean) -> Unit,
    val chooseInput: (String) -> Unit,
    val chooseOutput: (String) -> Unit,
    val changeSound: ((SoundParams) -> SoundParams) -> Unit,
    val resetSound: () -> Unit,
)

@Composable
fun CallScreen(
    state: CallState,
    route: RouteStatus,
    preview: Pair<AudioEndpoint?, AudioEndpoint?>,
    sound: SoundParams,
    actions: CallActions,
) {
    val incomingRinging = state.direction == CallDirection.INCOMING && state.phase == CallPhase.RINGING
    val ended = state.phase == CallPhase.ENDED
    var showSound by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        bottomBar = {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 32.dp, vertical = 24.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (incomingRinging) {
                    RoundButton(R.drawable.ic_call_end, "Decline", MaterialTheme.colorScheme.error, actions.decline)
                    RoundButton(R.drawable.ic_call, "Answer", CallGreen, actions.answer)
                } else {
                    FilledTonalIconToggleButton(
                        checked = state.muted,
                        onCheckedChange = actions.setMuted,
                        enabled = !ended,
                        modifier = Modifier.size(64.dp),
                    ) {
                        Icon(
                            painterResource(if (state.muted) R.drawable.ic_mic_off else R.drawable.ic_mic),
                            contentDescription = if (state.muted) "Unmute" else "Mute",
                        )
                    }
                    RoundButton(R.drawable.ic_call_end, "Hang up", MaterialTheme.colorScheme.error, actions.hangUp, enabled = !ended)
                }
            }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Spacer(Modifier.height(32.dp))
            Avatar(state.peerName, size = 96.dp)
            Text(state.peerName, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            Text(
                statusText(state),
                style = MaterialTheme.typography.titleMedium,
                color = if (ended) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            state.quality?.let {
                Text(
                    qualityText(it),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            state.notice?.let {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Text(it, modifier = Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
            Spacer(Modifier.height(8.dp))

            if (incomingRinging) {
                val (mic, out) = preview
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("When you answer", style = MaterialTheme.typography.labelLarge)
                        Text("Mic: ${mic?.label ?: "the phone's choice"}")
                        Text("Sound: ${out?.label ?: "the phone's choice"}")
                    }
                }
            } else if (!ended) {
                DevicePicker("Mic", route.inputs, route.input, route.actualInput, actions.chooseInput)
                DevicePicker("Sound", route.outputs, route.output, route.actualOutput, actions.chooseOutput)
            }

            if (!ended) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Sound", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            TextButton(onClick = { showSound = !showSound }) { Text(if (showSound) "Hide" else "Adjust") }
                        }
                        if (showSound) SoundControls(sound, onChange = actions.changeSound, onReset = actions.resetSound)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** Device choices, with ✓ on the one the phone is really using. */
@Composable
private fun DevicePicker(
    title: String,
    devices: List<AudioEndpoint>,
    chosen: AudioEndpoint?,
    actual: AudioEndpoint?,
    onChoose: (String) -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
            if (devices.isEmpty()) Text("None found", modifier = Modifier.padding(4.dp))
            devices.forEach { device ->
                val inUse = actual != null && actual.sameDeviceAs(device)
                RadioRow(
                    title = device.label,
                    subtitle = when {
                        inUse -> "✓ in use"
                        device.key == chosen?.key && actual != null -> "Phone is using: ${actual.label}"
                        else -> null
                    },
                    selected = device.key == chosen?.key,
                    onClick = { onChoose(device.key) },
                )
            }
        }
    }
}

@Composable
private fun RoundButton(icon: Int, label: String, color: Color, onClick: () -> Unit, enabled: Boolean = true) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilledIconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.size(72.dp),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = color, contentColor = Color.White),
        ) {
            Icon(painterResource(icon), contentDescription = label, modifier = Modifier.size(32.dp))
        }
        Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun statusText(state: CallState): String {
    val elapsed = elapsed(state.connectedAt.takeIf { state.phase == CallPhase.ACTIVE || state.phase == CallPhase.RECONNECTING })
    return when (state.phase) {
        CallPhase.RINGING -> when {
            state.direction == CallDirection.INCOMING -> "Incoming call"
            state.peerRinging -> "Ringing…"
            else -> "Calling…"
        }
        CallPhase.CONNECTING -> "Connecting…"
        CallPhase.ACTIVE -> elapsed ?: "Connected"
        CallPhase.RECONNECTING -> "Reconnecting…" + (elapsed?.let { "  $it" } ?: "")
        CallPhase.ENDED -> state.endReason ?: "Call ended"
    }
}

/** "1:23", ticking. */
@Composable
private fun elapsed(since: Long?): String? {
    if (since == null) return null
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(since) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(500)
        }
    }
    val seconds = ((now - since) / 1000).coerceAtLeast(0)
    return if (seconds >= 3600) {
        String.format(Locale.US, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    } else {
        String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)
    }
}

private fun qualityText(q: CallQuality): String = buildList {
    add(if (q.relayed) "Via relay" else "Direct")
    q.rttMs?.let { add("ping $it ms") }
    q.lossPercent?.let { add(String.format(Locale.US, "loss %.1f%%", it)) }
    q.jitterBufferMs?.let { add("buffer $it ms") }
}.joinToString(" · ")
