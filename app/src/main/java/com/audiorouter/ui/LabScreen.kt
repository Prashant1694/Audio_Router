package com.audiorouter.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.audiorouter.audio.AudioEndpoint
import com.audiorouter.audio.RouteMethod
import com.audiorouter.lab.LabPhase
import com.audiorouter.lab.LabStatus
import com.audiorouter.lab.LinkState

@Composable
fun LabScreen(onBack: () -> Unit, vm: LabViewModel = viewModel()) {
    val context = LocalContext.current
    val inputs by vm.inputs.collectAsStateWithLifecycle()
    val outputs by vm.outputs.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val logLines by vm.logLines.collectAsStateWithLifecycle()

    val permissions = remember { requiredPermissions() }
    var startWhenGranted by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        vm.refreshDevices() // Bluetooth names appear once "Nearby devices" is allowed.
        if (startWhenGranted && context.hasPermission(Manifest.permission.RECORD_AUDIO)) vm.startTest()
        startWhenGranted = false
    }
    LaunchedEffect(Unit) {
        if (permissions.any { !context.hasPermission(it) }) permissionLauncher.launch(permissions.toTypedArray())
    }

    val idle = status.phase == LabPhase.IDLE

    Scaffold(topBar = { BackTopBar("Routing Lab", onBack) }) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item { Intro() }

            item { SectionTitle("1. Microphone", action = "Refresh") { vm.refreshDevices() } }
            if (inputs.isEmpty()) item { Hint("No microphones found.") }
            items(inputs, key = { it.key }) { endpoint ->
                ChoiceRow(endpoint.label, null, endpoint.key == selection.inputKey, idle) {
                    vm.selectInput(endpoint.key)
                }
            }

            item { SectionTitle("2. Listen through") }
            if (outputs.isEmpty()) item { Hint("No outputs found.") }
            items(outputs, key = { it.key }) { endpoint ->
                ChoiceRow(endpoint.label, null, endpoint.key == selection.outputKey, idle) {
                    vm.selectOutput(endpoint.key)
                }
            }

            item { SectionTitle("3. Method") }
            items(RouteMethod.entries, key = { it.name }) { method ->
                ChoiceRow(method.title, method.summary, method == selection.method, idle) {
                    vm.selectMethod(method)
                }
            }

            item {
                Button(
                    onClick = {
                        when {
                            !idle -> vm.stopTest()
                            !context.hasPermission(Manifest.permission.RECORD_AUDIO) -> {
                                startWhenGranted = true
                                permissionLauncher.launch(permissions.toTypedArray())
                            }
                            else -> vm.startTest()
                        }
                    },
                    enabled = status.phase != LabPhase.STOPPING &&
                        (!idle || (selection.inputKey != null && selection.outputKey != null)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                ) {
                    Text(
                        when (status.phase) {
                            LabPhase.IDLE -> "Start test"
                            LabPhase.STARTING -> "Starting… tap to cancel"
                            LabPhase.RUNNING -> "Stop test"
                            LabPhase.STOPPING -> "Stopping…"
                        },
                    )
                }
            }

            item { StatusCard(status) }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { context.copyToClipboard(vm.buildReport()) }) { Text("Copy report") }
                    TextButton(onClick = { vm.clearLog() }) { Text("Clear log") }
                }
            }

            item { LogCard(logLines) }
        }
    }
}

@Composable
private fun Intro() {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            "Checks whether this phone can take the mic from one device and play the sound on another.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("1. Connect the helmet and plug in the wired earphones.")
                Text("2. Pick the helmet's Bluetooth mic and the wired earphones below.")
                Text("3. Start and talk. You should hear yourself in the earphones. Tap the helmet mic: the thump should be loud.")
                Text(
                    "Don't test the phone mic with the loudspeaker. It will howl.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        if (action != null) TextButton(onClick = onAction) { Text(action) }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ChoiceRow(title: String, subtitle: String?, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Spacer(Modifier.width(8.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun StatusCard(status: LabStatus) {
    Card(
        Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Status: ${phaseText(status.phase)}", style = MaterialTheme.typography.titleMedium)
            if (status.linkState != LinkState.NOT_NEEDED) {
                val device = if (status.linkDevice.isNotEmpty()) " (${status.linkDevice})" else ""
                Text("Bluetooth call link: ${linkText(status.linkState)}$device")
            }
            RouteLine("Mic", status.requestedInput, status.actualInput)
            RouteLine("Sound", status.requestedOutput, status.actualOutput)
            Text("Mic level", style = MaterialTheme.typography.labelMedium)
            LinearProgressIndicator(progress = { status.level }, modifier = Modifier.fillMaxWidth())
            status.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

/** "Asked for X, phone used Y": the phone's own report of where a stream really went. */
@Composable
private fun RouteLine(name: String, requested: AudioEndpoint?, actual: AudioEndpoint?) {
    if (requested == null) return
    val matches = actual != null && actual.sameDeviceAs(requested)
    val text = when {
        actual == null -> "$name: waiting… (asked for ${requested.label})"
        matches -> "$name: ✓ ${actual.label}"
        else -> "$name: ✗ phone used ${actual.label} (asked for ${requested.label})"
    }
    Text(text, color = if (actual != null && !matches) MaterialTheme.colorScheme.error else LocalContentColor.current)
}

@Composable
private fun LogCard(lines: List<String>) {
    Card(
        Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text("Log", style = MaterialTheme.typography.titleSmall)
            if (lines.isEmpty()) Text("Nothing yet.", style = MaterialTheme.typography.bodySmall)
            lines.takeLast(80).forEach { line ->
                Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp)
            }
        }
    }
}

private fun phaseText(phase: LabPhase): String = when (phase) {
    LabPhase.IDLE -> "idle"
    LabPhase.STARTING -> "starting…"
    LabPhase.RUNNING -> "running"
    LabPhase.STOPPING -> "stopping…"
}

private fun linkText(state: LinkState): String = when (state) {
    LinkState.NOT_NEEDED -> "not needed"
    LinkState.CONNECTING -> "connecting…"
    LinkState.ACTIVE -> "on"
    LinkState.NOT_CONNECTED -> "didn't connect"
}

private fun requiredPermissions(): List<String> = buildList {
    add(Manifest.permission.RECORD_AUDIO)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(Manifest.permission.BLUETOOTH_CONNECT)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
}

private fun Context.hasPermission(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

private fun Context.copyToClipboard(text: String) {
    getSystemService(ClipboardManager::class.java)
        .setPrimaryClip(ClipData.newPlainText("Audio Router report", text))
    // Android 13+ shows its own "copied" confirmation.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(this, "Report copied", Toast.LENGTH_SHORT).show()
    }
}
