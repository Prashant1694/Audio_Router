package com.audiorouter.ui

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.audiorouter.BuildConfig
import com.audiorouter.audio.DeviceKind
import com.audiorouter.call.CallPhase
import com.audiorouter.data.Account

@Composable
fun SettingsScreen(vm: AppViewModel, onBack: () -> Unit, onOpenLab: () -> Unit) {
    val context = LocalContext.current
    val signedIn by vm.signedIn.collectAsStateWithLifecycle()
    val name by vm.name.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val micKind by vm.micKind.collectAsStateWithLifecycle()
    val soundKind by vm.soundKind.collectAsStateWithLifecycle()
    val sound by vm.sound.collectAsStateWithLifecycle()
    val call by vm.call.collectAsStateWithLifecycle()
    val callLog by vm.callLog.collectAsStateWithLifecycle()
    val inCall = call?.let { it.phase != CallPhase.ENDED } == true

    Scaffold(topBar = { BackTopBar("Settings", onBack) }) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (signedIn) {
                item {
                    var draft by rememberSaveable(name) { mutableStateOf(name.orEmpty()) }
                    SettingsCard("Your name") {
                        OutlinedTextField(
                            value = draft,
                            onValueChange = { draft = it.take(Account.MAX_NAME) },
                            singleLine = true,
                            enabled = !busy,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = { vm.rename(draft) },
                            enabled = !busy && draft.isNotBlank() && draft.trim() != name,
                        ) { Text("Save name") }
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                }
            }

            item {
                SettingsCard("Mic for calls") {
                    listOf(DeviceKind.BLUETOOTH, DeviceKind.WIRED, DeviceKind.PHONE).forEach { kind ->
                        RadioRow(kind.micLabel, selected = micKind == kind, onClick = { vm.setMicKind(kind) })
                    }
                }
            }
            item {
                SettingsCard("Sound for calls") {
                    listOf(DeviceKind.WIRED, DeviceKind.BLUETOOTH, DeviceKind.PHONE, DeviceKind.SPEAKER).forEach { kind ->
                        RadioRow(kind.soundLabel, selected = soundKind == kind, onClick = { vm.setSoundKind(kind) })
                    }
                    Text(
                        "If it isn't connected, a call uses the next best device. You can also switch during a call.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item {
                SettingsCard("Call sound") {
                    SoundControls(sound, onChange = vm::changeSound, onReset = vm::resetSound)
                }
            }

            item {
                SettingsCard("Tools") {
                    OutlinedButton(onClick = onOpenLab, enabled = !inCall, modifier = Modifier.fillMaxWidth()) {
                        Text("Routing Lab (test mic and sound devices)")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { context.copyText("Audio Router call log", buildCallReport(callLog)) }) {
                            Text("Copy call log")
                        }
                        TextButton(onClick = vm::clearCallLog) { Text("Clear") }
                    }
                    Text(
                        "If a call misbehaves, copy the log and share it so the problem can be found.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item {
                Text(
                    "Audio Router ${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 16.dp),
                )
            }
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

private fun buildCallReport(lines: List<String>): String = buildString {
    appendLine("Audio Router ${BuildConfig.VERSION_NAME} – call log")
    appendLine("Phone: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
    appendLine()
    if (lines.isEmpty()) appendLine("(empty)")
    lines.forEach { appendLine(it) }
}
