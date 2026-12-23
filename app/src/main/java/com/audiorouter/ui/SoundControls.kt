package com.audiorouter.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.audiorouter.R
import com.audiorouter.audio.fx.SoundParams
import com.audiorouter.ui.design.GlassButton
import com.audiorouter.ui.design.GlassLevel
import com.audiorouter.ui.design.GlassSlider
import com.audiorouter.ui.design.Springs
import com.audiorouter.ui.design.glassFill
import com.audiorouter.ui.theme.tabular
import java.util.Locale

/** Call sound tweaks. They apply live, mid-call, and are saved for the next call. */
@Composable
fun SoundControls(
    params: SoundParams,
    onChange: ((SoundParams) -> SoundParams) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
    /** Shown under noise reduction while it's on (the call screen's "learn the noise"). */
    noiseExtra: (@Composable () -> Unit)? = null,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        GroupTitle(R.drawable.ic_volume_up, "Their voice")
        DbSlider("Volume boost", params.boostDb, 0f, SoundParams.MAX_BOOST_DB, zeroText = "Off") { v ->
            onChange { it.copy(boostDb = v) }
        }
        DbSlider("Bass", params.bassDb, -SoundParams.MAX_EQ_DB, SoundParams.MAX_EQ_DB) { v ->
            onChange { it.copy(bassDb = v) }
        }
        DbSlider("Clarity", params.clarityDb, -SoundParams.MAX_EQ_DB, SoundParams.MAX_EQ_DB) { v ->
            onChange { it.copy(clarityDb = v) }
        }
        DbSlider("Treble", params.trebleDb, -SoundParams.MAX_EQ_DB, SoundParams.MAX_EQ_DB) { v ->
            onChange { it.copy(trebleDb = v) }
        }
        SwitchRow(
            title = "Even out loud and quiet",
            subtitle = "Lifts a soft voice and tames a loud one",
            checked = params.evenOut,
        ) { checked -> onChange { it.copy(evenOut = checked) } }

        GroupTitle(R.drawable.ic_mic, "Your voice", Modifier.padding(top = 16.dp))
        SwitchRow(
            title = "Wind filter",
            subtitle = "Cuts wind and engine rumble from your mic",
            checked = params.windFilter,
        ) { checked -> onChange { it.copy(windFilter = checked) } }
        SwitchRow(
            title = "Noise reduction",
            subtitle = "Takes steady noise (engine, road, fan) out of your mic. Not used on the loudspeaker.",
            checked = params.noiseReduction,
        ) { checked -> onChange { it.copy(noiseReduction = checked) } }
        if (params.noiseReduction) noiseExtra?.invoke()
        DbSlider("Mic boost", params.micBoostDb, 0f, SoundParams.MAX_BOOST_DB, zeroText = "Off") { v ->
            onChange { it.copy(micBoostDb = v) }
        }
        GlassButton(
            "Reset to default",
            onClick = onReset,
            icon = R.drawable.ic_refresh,
            modifier = Modifier
                .align(Alignment.End)
                .padding(top = 8.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun GroupTitle(@DrawableRes icon: Int, text: String, modifier: Modifier = Modifier) {
    Row(
        modifier.padding(bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun DbSlider(
    title: String,
    value: Float,
    min: Float,
    max: Float,
    zeroText: String = "0 dB",
    onValue: (Float) -> Unit,
) {
    val text = if (value == 0f) zeroText else String.format(Locale.US, "%+.1f dB", value)
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            ValuePill(text, active = value != 0f)
        }
        GlassSlider(
            value = value,
            onValueChange = onValue,
            range = min..max,
            description = title,
            origin = if (min < 0f) 0f else min,
            step = 0.5f, // half-dB steps
            valueText = text,
        )
    }
}

/** The value of a slider, tinted while it's not the default. */
@Composable
private fun ValuePill(text: String, active: Boolean) {
    val colors = MaterialTheme.colorScheme
    val fill by animateColorAsState(if (active) colors.primary.copy(alpha = 0.14f) else glassFill(GlassLevel.Clear), Springs.effect(), label = "pill")
    val ink by animateColorAsState(if (active) colors.primary else colors.onSurfaceVariant, Springs.effect(), label = "pillText")
    Text(
        text,
        style = MaterialTheme.typography.labelMedium.tabular(),
        color = ink,
        modifier = Modifier
            .clip(CircleShape)
            .background(fill)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    // The whole row toggles, not just the switch.
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChecked)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            Modifier
                .weight(1f)
                .padding(end = 12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null, colors = appSwitchColors())
    }
}
