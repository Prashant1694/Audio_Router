package com.audiorouter.ui

import android.os.Build
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.audiorouter.APP_NAME
import com.audiorouter.BuildConfig
import com.audiorouter.Graph
import com.audiorouter.R
import com.audiorouter.call.CallPhase
import com.audiorouter.data.Account
import com.audiorouter.ui.design.GlassIconButton
import com.audiorouter.ui.design.GlassLevel
import com.audiorouter.ui.design.GlassSegmented
import com.audiorouter.ui.design.HeroButton
import com.audiorouter.ui.design.LocalBottomBarSpace
import com.audiorouter.ui.design.Springs
import com.audiorouter.ui.design.springClick
import com.audiorouter.ui.theme.Appearance
import com.audiorouter.ui.theme.ColorChoice
import com.audiorouter.ui.theme.DarkMode
import com.audiorouter.ui.theme.LocalDarkTheme
import com.audiorouter.ui.theme.colorSchemeFor
import com.audiorouter.ui.theme.heroColors

/** Your name, tools for testing and troubleshooting, and the app version. Devices and sound are on the Audio tab. */
@Composable
fun SettingsScreen(vm: AppViewModel, onOpenLab: () -> Unit, onOpenTransfer: () -> Unit, onOpenRecordings: () -> Unit) {
    val context = LocalContext.current
    val signedIn by vm.signedIn.collectAsStateWithLifecycle()
    val name by vm.name.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val call by vm.call.collectAsStateWithLifecycle()
    val callLog by vm.callLog.collectAsStateWithLifecycle()
    val readReceipts by vm.readReceipts.collectAsStateWithLifecycle()
    val sound by vm.sound.collectAsStateWithLifecycle()
    val inCall = call?.let { it.phase != CallPhase.ENDED } == true
    val appearance by Graph.appearance.state.collectAsStateWithLifecycle()

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = LocalBottomBarSpace.current + 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { ScreenHeader("Settings") }
        if (signedIn) {
            item {
                ProfileCard(
                    name = name.orEmpty(),
                    busy = busy,
                    error = error,
                    onRename = vm::rename,
                    onStartEditing = vm::clearError,
                )
            }
        }
        item { SectionHeader("Appearance") }
        item { AppearanceCard(appearance, onChange = Graph.appearance::update) }
        if (signedIn) {
            item { SectionHeader("Messages") }
            item {
                CardColumn {
                    ToggleRow(
                        icon = R.drawable.ic_done_all,
                        title = "Read receipts",
                        subtitle = "Show people when you've read their messages or played their voice notes. " +
                            "Off: they only see that a message arrived.",
                        checked = readReceipts,
                        onChange = vm::setReadReceipts,
                    )
                }
            }
            item { SectionHeader("Calls") }
            item {
                CardColumn {
                    ToggleRow(
                        icon = R.drawable.ic_graphic_eq,
                        title = "Use less data",
                        subtitle = "Calls use a third of the mobile data or less, for voice that is a little less full and " +
                            "slightly more delay (from your next call). Videos go smaller, and wait for Wi-Fi or your tap.",
                        checked = sound.lowData,
                        onChange = vm::setLowData,
                    )
                    ActionRow(
                        icon = R.drawable.ic_folder_audio,
                        title = "Recordings",
                        subtitle = "Calls you recorded, always with the other person's OK",
                        onClick = onOpenRecordings,
                        chevron = true,
                    )
                }
            }
            item { SectionHeader("Your account") }
            item {
                CardColumn {
                    ActionRow(
                        icon = R.drawable.ic_smartphone,
                        title = "Move to a new phone",
                        subtitle = "Take your account, contacts and friend code along",
                        onClick = onOpenTransfer,
                        chevron = true,
                    )
                }
            }
        }

        item { SectionHeader("Tools") }
        item {
            CardColumn {
                ActionRow(
                    icon = R.drawable.ic_stat_route,
                    title = "Routing Lab",
                    subtitle = if (inCall) "Not available during a call" else "Test your mic and sound devices",
                    onClick = onOpenLab,
                    enabled = !inCall,
                    chevron = true,
                )
                ActionRow(
                    icon = R.drawable.ic_content_copy,
                    title = "Copy call log",
                    subtitle = "If a call misbehaves, share the log so the problem can be found",
                    onClick = { context.copyText("$APP_NAME call log", buildCallReport(callLog)) },
                )
                ActionRow(
                    icon = R.drawable.ic_delete,
                    title = "Clear call log",
                    subtitle = if (callLog.isEmpty()) "The log is empty" else "${callLog.size} lines",
                    onClick = vm::clearCallLog,
                    enabled = callLog.isNotEmpty(),
                )
            }
        }

        item { SectionHeader("About") }
        item { AboutCard() }
    }
}

/** Your avatar and name, with an inline editor. */
@Composable
internal fun ProfileCard(
    name: String,
    busy: Boolean,
    error: String?,
    onRename: (String) -> Unit,
    onStartEditing: () -> Unit,
) {
    // The name being changed while the editor is open. Once the new name is saved, it no longer
    // matches, which closes the editor.
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var draft by rememberSaveable { mutableStateOf("") }
    val open = editing == name
    val canSave = !busy && draft.isNotBlank() && draft.trim() != name
    val save = { if (canSave) onRename(draft) }

    CardColumn {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(name, size = 56.dp)
                Column(
                    Modifier
                        .weight(1f)
                        .padding(horizontal = 16.dp),
                ) {
                    Text(name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "Your contacts see this name",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!open) {
                    GlassIconButton(R.drawable.ic_edit, "Change your name", level = GlassLevel.Card) {
                        draft = name
                        editing = name
                        onStartEditing()
                    }
                }
            }
            AnimatedVisibility(
                visible = open,
                enter = fadeIn() + expandVertically(Springs.spatial()),
                exit = fadeOut() + shrinkVertically(Springs.spatial()),
            ) {
              Column(Modifier.aboveKeyboard(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it.take(Account.MAX_NAME) },
                    label = { Text("Your name") },
                    singleLine = true,
                    enabled = !busy,
                    shape = MaterialTheme.shapes.medium,
                    colors = glassFieldColors(),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { save() }),
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = { editing = null }, enabled = !busy) { Text("Cancel") }
                    HeroButton(
                        if (busy) "Saving…" else "Save",
                        onClick = save,
                        enabled = canSave,
                        loading = busy,
                        contentPadding = PaddingValues(horizontal = 22.dp, vertical = 10.dp),
                    )
                }
              }
            }
        }
    }
}

/** Colours (the wallpaper's or a palette), light or dark, and lighter effects. Changes glide in at once. */
@Composable
internal fun AppearanceCard(appearance: Appearance, onChange: ((Appearance) -> Appearance) -> Unit) {
    CardColumn {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Colours", style = MaterialTheme.typography.titleSmall)
                Text(
                    if (ColorChoice.wallpaperAvailable) "Your wallpaper's colours, or a palette of your own" else "Pick the palette the app uses",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ColorSwatches(appearance.colors) { choice -> onChange { it.copy(colors = choice) } }
        }
        RowDivider(inset = 16.dp)
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Light or dark", style = MaterialTheme.typography.titleSmall)
            GlassSegmented(
                options = DarkMode.entries.map { it.label },
                selected = appearance.dark.ordinal,
                onSelect = { i -> onChange { it.copy(dark = DarkMode.entries[i]) } },
            )
        }
        RowDivider(inset = 16.dp)
        ToggleRow(
            icon = R.drawable.ic_auto_awesome,
            title = "Lighter effects",
            subtitle = "No blur or moving background: easier on older phones and the battery",
            checked = appearance.lighterEffects,
            onChange = { on -> onChange { it.copy(lighterEffects = on) } },
        )
    }
}

/** One round swatch per palette, showing its gradient; the chosen one is ringed and ticked. */
@Composable
private fun ColorSwatches(selected: ColorChoice, onSelect: (ColorChoice) -> Unit) {
    val context = LocalContext.current
    val dark = LocalDarkTheme.current
    val choices = ColorChoice.choices
    // Two even rows (4 + 3 with the wallpaper, 3 + 3 without), so every palette is in view.
    val perRow = if (choices.size <= 4) choices.size else (choices.size + 1) / 2
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        choices.chunked(perRow).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                row.forEach { choice ->
                    val gradient = remember(choice, dark, context) { colorSchemeFor(context, choice, dark).heroColors() }
                    Swatch(
                        colors = gradient,
                        label = choice.label,
                        selected = choice == selected,
                        icon = if (choice == ColorChoice.WALLPAPER) R.drawable.ic_photo else null,
                        modifier = Modifier.weight(1f),
                    ) { onSelect(choice) }
                }
                repeat(perRow - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun Swatch(
    colors: List<Color>,
    label: String,
    selected: Boolean,
    @DrawableRes icon: Int?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val ring by animateFloatAsState(if (selected) 1f else 0f, Springs.bouncy(), label = "swatch")
    Column(
        modifier
            .springClick(
                pressed = 0.9f,
                role = Role.RadioButton,
                onClickLabel = label,
                surface = Modifier.clip(RoundedCornerShape(18.dp)),
                onClick = onClick,
            )
            .semantics(mergeDescendants = true) { this.selected = selected }
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(54.dp), contentAlignment = Alignment.Center) {
            // The ring grows out from the swatch when it's chosen.
            Box(
                Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        alpha = ring.coerceIn(0f, 1f)
                        scaleX = 0.8f + 0.2f * ring
                        scaleY = 0.8f + 0.2f * ring
                    }
                    .border(2.5.dp, colors.first(), CircleShape),
            )
            Box(
                Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(Brush.linearGradient(colors))
                    .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.45f), Color.Transparent)), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = selected,
                    transitionSpec = {
                        (scaleIn(Springs.bouncy(), initialScale = 0.4f) + fadeIn()).togetherWith(scaleOut(targetScale = 0.4f) + fadeOut())
                    },
                    label = "tick",
                ) { chosen ->
                    when {
                        chosen -> Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                        icon != null -> Icon(painterResource(icon), contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        else -> Spacer(Modifier.size(1.dp))
                    }
                }
            }
        }
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
internal fun AboutCard() {
    CardColumn {
        Row(
            Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            BrandMark(size = 48.dp)
            Column {
                Text(APP_NAME, style = MaterialTheme.typography.titleMedium)
                Text(
                    "Version ${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "Free calls, messages and live rides, with your helmet mic and earphones working together.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun buildCallReport(lines: List<String>): String = buildString {
    appendLine("$APP_NAME ${BuildConfig.VERSION_NAME} – call log")
    appendLine("Phone: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
    appendLine()
    if (lines.isEmpty()) appendLine("(empty)")
    lines.forEach { appendLine(it) }
}
