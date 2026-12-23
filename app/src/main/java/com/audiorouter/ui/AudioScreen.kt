package com.audiorouter.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.audiorouter.R
import com.audiorouter.audio.AudioEndpoint
import com.audiorouter.audio.DeviceKind
import com.audiorouter.audio.callOutputs
import com.audiorouter.audio.fx.SoundProfile
import com.audiorouter.audio.kind
import com.audiorouter.call.CallPhase
import com.audiorouter.ui.design.ChoiceMark
import com.audiorouter.ui.design.GlassSegmented
import com.audiorouter.ui.design.LocalBottomBarSpace
import com.audiorouter.ui.design.Springs
import com.audiorouter.ui.design.StatusDot
import com.audiorouter.ui.design.pressScale
import com.audiorouter.ui.theme.CallGreen

private val MIC_KINDS = listOf(DeviceKind.BLUETOOTH, DeviceKind.PHONE, DeviceKind.WIRED)
private val SOUND_KINDS = listOf(DeviceKind.WIRED, DeviceKind.BLUETOOTH, DeviceKind.PHONE, DeviceKind.SPEAKER)

/** Which devices calls use, and how they sound. */
@Composable
fun AudioScreen(vm: AppViewModel, onOpenLab: () -> Unit) {
    val preview by vm.preview.collectAsStateWithLifecycle()
    val micKind by vm.micKind.collectAsStateWithLifecycle()
    val soundKind by vm.soundKind.collectAsStateWithLifecycle()
    val inputs by vm.inputs.collectAsStateWithLifecycle()
    val outputs by vm.outputs.collectAsStateWithLifecycle()
    val activeProfile by vm.soundProfile.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf(activeProfile) }
    val editingSound by remember(editing) { vm.soundOf(editing) }.collectAsStateWithLifecycle()
    val call by vm.call.collectAsStateWithLifecycle()
    val inCall = call?.let { it.phase != CallPhase.ENDED } == true
    val callOutputs = remember(outputs) { outputs.callOutputs() }

    LifecycleResumeEffect(Unit) {
        vm.refreshDevices()
        onPauseOrDispose { }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = LocalBottomBarSpace.current + 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { ScreenHeader("Audio", "Pick what calls use, and how they sound.") }
        if (inCall) {
            item {
                InfoBanner(
                    title = "You're on a call",
                    text = "Changes here apply to your next call. To switch devices now, use the call screen.",
                    tone = Tone.INFO,
                )
            }
        }
        item {
            val (mic, out) = preview
            RouteHero(mic, out, routeWarning(mic, micKind, out, soundKind), title = "Calls will use")
        }

        item { SectionHeader("Mic") }
        item {
            CardColumn {
                MIC_KINDS.forEach { kind ->
                    val device = inputs.firstOrNull { it.kind == kind }
                    OptionRow(
                        icon = kind.icon,
                        title = kind.micLabel,
                        status = statusOf(kind, device),
                        available = device != null,
                        selected = micKind == kind,
                        note = if (kind == DeviceKind.WIRED) "Only works if your earphones have a mic" else null,
                        onClick = { vm.setMicKind(kind) },
                    )
                }
            }
        }

        item { SectionHeader("Sound") }
        item {
            CardColumn {
                SOUND_KINDS.forEach { kind ->
                    val device = callOutputs.firstOrNull { it.kind == kind }
                    OptionRow(
                        icon = kind.icon,
                        title = kind.soundLabel,
                        status = statusOf(kind, device),
                        available = device != null,
                        selected = soundKind == kind,
                        onClick = { vm.setSoundKind(kind) },
                    )
                }
            }
        }
        item { Footnote("If a device isn't connected, calls use the next best one. You can also switch during a call.") }

        item { SectionHeader("Call sound") }
        item {
            CardColumn {
                GlassSegmented(
                    options = SoundProfile.entries.map { if (it == SoundProfile.EVERYDAY) "Everyday" else "Riding" },
                    selected = SoundProfile.entries.indexOf(editing),
                    onSelect = { editing = SoundProfile.entries[it] },
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp),
                )
                SoundControls(
                    editingSound,
                    onChange = { vm.changeSound(editing, it) },
                    onReset = { vm.resetSound(editing) },
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        item {
            val now = if (editing == activeProfile) " In use now." else ""
            Footnote(
                when (editing) {
                    SoundProfile.EVERYDAY -> "Calls use this when you're not riding.$now"
                    SoundProfile.RIDING -> "Calls and group rides use this while ride mode or a group ride is on.$now"
                },
            )
        }

        item { SectionHeader("Test") }
        item {
            CardColumn {
                ActionRow(
                    icon = R.drawable.ic_stat_route,
                    title = "Routing Lab",
                    subtitle = if (inCall) "Not available during a call" else "Hear a mic through an output before you call",
                    onClick = onOpenLab,
                    enabled = !inCall,
                    chevron = true,
                )
            }
        }
    }
}

/** The connected device's name, "Not connected", or "Built into your phone". */
private fun statusOf(kind: DeviceKind, device: AudioEndpoint?): String = when {
    device == null -> "Not connected"
    kind == DeviceKind.PHONE || kind == DeviceKind.SPEAKER -> "Built into your phone"
    else -> device.shortName
}

/** One device kind to choose: its icon lights up and the mark fills when it's the one. */
@Composable
internal fun OptionRow(
    @DrawableRes icon: Int,
    title: String,
    status: String,
    available: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    note: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    val tint by animateColorAsState(if (selected) colors.primary.copy(alpha = 0.07f) else Color.Transparent, Springs.effect(), label = "optionTint")
    val bubble by animateColorAsState(if (selected) colors.primaryContainer else colors.surfaceContainerHigh, Springs.effect(), label = "optionBubble")
    val bubbleInk by animateColorAsState(if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant, Springs.effect(), label = "optionInk")
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .background(tint)
            .selectable(selected = selected, interactionSource = interaction, indication = ripple(), role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        IconBubble(icon, Modifier.pressScale(interaction, 0.9f), container = bubble, content = bubbleInk)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(if (available) CallGreen else colors.outlineVariant, size = 6.dp)
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (note != null) {
                Text(note, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
        ChoiceMark(selected)
    }
}
