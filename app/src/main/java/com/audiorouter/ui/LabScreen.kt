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
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.audiorouter.APP_NAME
import com.audiorouter.R
import com.audiorouter.audio.AudioEndpoint
import com.audiorouter.audio.RouteMethod
import com.audiorouter.lab.LabPhase
import com.audiorouter.lab.LabStatus
import com.audiorouter.lab.LinkState
import com.audiorouter.ui.design.ChoiceMark
import com.audiorouter.ui.design.GlassButton
import com.audiorouter.ui.design.GlassTopBar
import com.audiorouter.ui.design.HeroButton
import com.audiorouter.ui.design.ScreenScaffold
import com.audiorouter.ui.design.Springs
import com.audiorouter.ui.design.StatusPill
import com.audiorouter.ui.theme.CallGreen
import com.audiorouter.ui.theme.HangUpBrush
import com.audiorouter.ui.theme.HangUpRed
import com.audiorouter.ui.theme.LocalDarkTheme
import com.audiorouter.ui.theme.heroColors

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

    val list = rememberLazyListState()
    val scrolled by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 0 } }
    ScreenScaffold(topBar = { GlassTopBar("Routing Lab", onBack = onBack, solid = scrolled) }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = list,
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding() + 4.dp,
                bottom = 24.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Intro() }

            item {
                SectionHeader("1 · Microphone") {
                    TextButton(onClick = { vm.refreshDevices() }) { Text("Refresh") }
                }
            }
            item {
                CardColumn {
                    if (inputs.isEmpty()) Hint("No microphones found.")
                    inputs.forEachIndexed { i, endpoint ->
                        if (i > 0) RowDivider(inset = 56.dp)
                        LabChoice(endpoint.label, null, endpoint.key == selection.inputKey, idle) { vm.selectInput(endpoint.key) }
                    }
                }
            }

            item { SectionHeader("2 · Listen through") }
            item {
                CardColumn {
                    if (outputs.isEmpty()) Hint("No outputs found.")
                    outputs.forEachIndexed { i, endpoint ->
                        if (i > 0) RowDivider(inset = 56.dp)
                        LabChoice(endpoint.label, null, endpoint.key == selection.outputKey, idle) { vm.selectOutput(endpoint.key) }
                    }
                }
            }

            item { SectionHeader("3 · Method") }
            item {
                CardColumn {
                    RouteMethod.entries.forEachIndexed { i, method ->
                        if (i > 0) RowDivider(inset = 56.dp)
                        LabChoice(method.title, method.summary, method == selection.method, idle) { vm.selectMethod(method) }
                    }
                }
            }

            item {
                val running = status.phase == LabPhase.RUNNING || status.phase == LabPhase.STARTING
                HeroButton(
                    when (status.phase) {
                        LabPhase.IDLE -> "Start test"
                        LabPhase.STARTING -> "Starting… tap to cancel"
                        LabPhase.RUNNING -> "Stop test"
                        LabPhase.STOPPING -> "Stopping…"
                    },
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
                        .padding(top = 4.dp),
                    icon = if (running) R.drawable.ic_stop else R.drawable.ic_play,
                    brush = if (running) HangUpBrush else null,
                    glow = if (running) HangUpRed else null,
                )
            }

            item { StatusCard(status) }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    GlassButton("Copy report", onClick = { context.copyToClipboard(vm.buildReport()) }, icon = R.drawable.ic_content_copy)
                    TextButton(onClick = { vm.clearLog() }) { Text("Clear log") }
                }
            }

            item { LogCard(logLines) }
        }
    }
}

@Composable
private fun Intro() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Checks whether this phone can take the mic from one device and play the sound on another.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        CardColumn {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Step(1, "Connect the helmet and plug in the wired earphones.")
                Step(2, "Pick the helmet's Bluetooth mic and the wired earphones below.")
                Step(3, "Start and talk. You should hear yourself in the earphones. Tap the helmet mic: the thump should be loud.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_warning), contentDescription = null, tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(18.dp))
                    Text(
                        "Don't test the phone mic with the loudspeaker. It will howl.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(16.dp),
    )
}

@Composable
private fun LabChoice(title: String, subtitle: String?, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .graphicsLayer { alpha = if (enabled || selected) 1f else 0.55f }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ChoiceMark(selected, size = 24.dp)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun StatusCard(status: LabStatus) {
    val colors = MaterialTheme.colorScheme
    CardColumn {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Status", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                StatusPill(
                    phaseText(status.phase),
                    when (status.phase) {
                        LabPhase.RUNNING -> CallGreen
                        LabPhase.IDLE -> colors.outline
                        else -> colors.tertiary
                    },
                    pulse = status.phase == LabPhase.RUNNING,
                )
            }
            if (status.linkState != LinkState.NOT_NEEDED) {
                val device = if (status.linkDevice.isNotEmpty()) " (${status.linkDevice})" else ""
                Text("Bluetooth call link: ${linkText(status.linkState)}$device", style = MaterialTheme.typography.bodyMedium)
            }
            RouteLine("Mic", status.requestedInput, status.actualInput)
            RouteLine("Sound", status.requestedOutput, status.actualOutput)
            Text("Mic level", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            LevelMeter(status.level)
            status.error?.let { Text(it, color = colors.error, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

/** How loud the mic is, as a bar in the palette's gradient that follows it quickly. */
@Composable
private fun LevelMeter(level: Float) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDarkTheme.current
    val hero = remember(colors.primary, colors.tertiary, colors.primaryContainer) { colors.heroColors() }
    val shown by animateFloatAsState(level.coerceIn(0f, 1f), Springs.snappy(), label = "level")
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(10.dp)
            .semantics { contentDescription = "Mic level ${(level * 100).toInt()} percent" },
    ) {
        val r = CornerRadius(size.height / 2f)
        drawRoundRect(colors.onSurface.copy(alpha = if (dark) 0.16f else 0.09f), cornerRadius = r)
        if (shown > 0.005f) {
            drawRoundRect(
                Brush.horizontalGradient(hero, startX = 0f, endX = size.width),
                size = Size(size.width * shown, size.height),
                cornerRadius = r,
            )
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
        matches -> "$name: ${actual.label}"
        else -> "$name: phone used ${actual.label} (asked for ${requested.label})"
    }
    val wrong = actual != null && !matches
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            painterResource(
                when {
                    actual == null -> R.drawable.ic_schedule
                    matches -> R.drawable.ic_check_circle
                    else -> R.drawable.ic_error
                },
            ),
            contentDescription = null,
            tint = when {
                actual == null -> MaterialTheme.colorScheme.onSurfaceVariant
                matches -> CallGreen
                else -> MaterialTheme.colorScheme.error
            },
            modifier = Modifier.size(18.dp),
        )
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (wrong) MaterialTheme.colorScheme.error else LocalContentColor.current,
        )
    }
}

@Composable
private fun LogCard(lines: List<String>) {
    CardColumn {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Log", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(bottom = 4.dp))
            if (lines.isEmpty()) Text("Nothing yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
        .setPrimaryClip(ClipData.newPlainText("$APP_NAME report", text))
    // Android 13+ shows its own "copied" confirmation.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(this, "Report copied", Toast.LENGTH_SHORT).show()
    }
}
