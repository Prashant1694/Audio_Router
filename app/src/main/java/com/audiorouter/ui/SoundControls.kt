package com.audiorouter.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.audiorouter.audio.fx.SoundParams
import java.util.Locale
import kotlin.math.roundToInt

/** Call sound tweaks. They apply live, mid-call, and are saved for the next call. */
@Composable
fun SoundControls(
    params: SoundParams,
    onChange: ((SoundParams) -> SoundParams) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("Their voice", style = MaterialTheme.typography.titleSmall)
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

        Text("Your voice", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
        SwitchRow(
            title = "Wind filter",
            subtitle = "Cuts wind and engine rumble from your mic",
            checked = params.windFilter,
        ) { checked -> onChange { it.copy(windFilter = checked) } }
        DbSlider("Mic boost", params.micBoostDb, 0f, SoundParams.MAX_BOOST_DB, zeroText = "Off") { v ->
            onChange { it.copy(micBoostDb = v) }
        }
        TextButton(onClick = onReset) { Text("Reset sound") }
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
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(
                if (value == 0f) zeroText else String.format(Locale.US, "%+.1f dB", value),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = value,
            onValueChange = { onValue((it * 2).roundToInt() / 2f) }, // half-dB steps
            valueRange = min..max,
            steps = ((max - min) * 2).roundToInt() - 1,
        )
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChecked)
    }
}
