package com.audiorouter.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.audiorouter.R
import com.audiorouter.audio.AudioEndpoint
import com.audiorouter.audio.DeviceKind
import com.audiorouter.audio.kind
import com.audiorouter.call.CallDirection
import com.audiorouter.call.CallPhase
import com.audiorouter.call.CallState
import com.audiorouter.ui.design.GlassLevel
import com.audiorouter.ui.design.GlassTopBar
import com.audiorouter.ui.design.StatusDot
import com.audiorouter.ui.design.glass
import com.audiorouter.ui.design.glassFill
import com.audiorouter.ui.design.springClick
import com.audiorouter.ui.theme.LiveCallBrush
import com.audiorouter.ui.theme.LocalDarkTheme
import com.audiorouter.ui.theme.WarningAmber
import com.audiorouter.ui.theme.avatarBrush
import com.audiorouter.ui.theme.heroBrush
import com.audiorouter.ui.theme.heroColors
import com.audiorouter.ui.theme.raised
import com.audiorouter.ui.theme.tabular
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** The bar at the top of screens over the tabs: a glass back button and the title. */
@Composable
fun BackTopBar(title: String, onBack: () -> Unit, subtitle: String? = null, actions: @Composable RowScope.() -> Unit = {}) {
    GlassTopBar(title = title, onBack = onBack, subtitle = subtitle, actions = actions)
}

/**
 * For a text field with its buttons: while the keyboard is up for it, keeps the whole group in
 * view, not only the line being typed. Goes on the group, inside a list that ends at the keyboard.
 */
@Composable
fun Modifier.aboveKeyboard(): Modifier {
    val requester = remember { BringIntoViewRequester() }
    var typing by remember { mutableStateOf(false) }
    val keyboard = WindowInsets.ime
    val density = LocalDensity.current
    LaunchedEffect(typing) {
        if (!typing) return@LaunchedEffect
        snapshotFlow { keyboard.getBottom(density) }.collectLatest { height ->
            if (height == 0) return@collectLatest
            delay(80) // it's still sliding in: wait until it stands
            requester.bringIntoView()
        }
    }
    return this
        .bringIntoViewRequester(requester)
        .onFocusChanged { typing = it.hasFocus }
}

/** A round badge with the first letter of a name, in that person's own two-tone colour. */
@Composable
fun Avatar(name: String, modifier: Modifier = Modifier, size: Dp = 40.dp, color: Color? = null) {
    val trimmed = name.trim()
    val letter = if (trimmed.isEmpty()) "?" else trimmed.substring(0, trimmed.offsetByCodePoints(0, 1)).uppercase()
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(color?.let { Brush.linearGradient(listOf(lerp(it, Color.White, 0.14f), lerp(it, Color.Black, 0.10f))) } ?: avatarBrush(name))
            // A soft light from the top-left: reads as a lit sphere rather than a flat disc.
            .background(Brush.linearGradient(listOf(Color.White.copy(alpha = 0.28f), Color.Transparent, Color.Black.copy(alpha = 0.08f)))),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = letter,
            color = Color.White,
            style = when {
                size >= 96.dp -> MaterialTheme.typography.displaySmall
                size >= 56.dp -> MaterialTheme.typography.headlineSmall
                size >= 36.dp -> MaterialTheme.typography.titleMedium
                else -> MaterialTheme.typography.labelLarge
            }.copy(fontWeight = FontWeight.Bold),
        )
    }
}

/** An icon on a soft rounded tile, tinted with the palette. */
@Composable
fun IconBubble(
    @DrawableRes icon: Int,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    container: Color = MaterialTheme.colorScheme.primaryContainer,
    content: Color = MaterialTheme.colorScheme.onPrimaryContainer,
) {
    val shape = RoundedCornerShape(size * 0.34f)
    Box(
        modifier
            .size(size)
            .clip(shape)
            .background(Brush.linearGradient(listOf(lerp(container, Color.White, 0.12f), container)))
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.35f), Color.Transparent)), shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = content, modifier = Modifier.size(size * 0.5f))
    }
}

/** The app's icon as on the home screen, glowing. */
@Composable
fun BrandMark(modifier: Modifier = Modifier, size: Dp = 56.dp) {
    val shape = RoundedCornerShape(size * 0.32f)
    Box(
        modifier
            .size(size)
            .dropShadow(shape, Shadow(radius = size * 0.35f, color = BrandGlow, offset = DpOffset(0.dp, size * 0.1f), alpha = 0.4f))
            .clip(shape)
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.45f), Color.Transparent)), shape),
        contentAlignment = Alignment.Center,
    ) {
        // Launchers show the middle 72 of an icon's 108 units.
        for (layer in intArrayOf(R.drawable.ic_launcher_background, R.drawable.ic_launcher_foreground)) {
            Image(painterResource(layer), contentDescription = null, modifier = Modifier.requiredSize(size * 1.5f))
        }
    }
}

private val BrandGlow = Color(0xFF6A2F8F)

/** The big title at the top of a tab. */
@Composable
fun ScreenHeader(title: String, subtitle: String? = null, action: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 16.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.headlineLarge)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        action()
    }
}

/** A quiet heading above a group of cards, with an optional action on the right. */
@Composable
fun SectionHeader(title: String, action: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 14.dp)
            .heightIn(min = 36.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title.uppercase(LocalLocale.current.platformLocale),
            style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.1.em),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .weight(1f)
                .padding(start = 6.dp),
        )
        action()
    }
}

/** A frosted glass card holding a column of rows. */
@Composable
fun CardColumn(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .glass(MaterialTheme.shapes.large),
        content = content,
    )
}

/** A hairline between rows of a [CardColumn], starting after the icons. */
@Composable
fun RowDivider(inset: Dp = 72.dp, end: Dp = 0.dp) {
    HorizontalDivider(
        Modifier.padding(start = inset, end = end),
        thickness = 1.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (LocalDarkTheme.current) 0.35f else 0.5f),
    )
}

/** A numbered step of instructions: the number on a small gradient disc. */
@Composable
fun Step(n: Int, text: String, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
        Box(
            Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(heroBrush()),
            contentAlignment = Alignment.Center,
        ) {
            Text("$n", style = MaterialTheme.typography.labelLarge, color = Color.White)
        }
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 2.dp))
    }
}

/** A tappable row: icon, title, and an optional line under it. */
@Composable
fun ActionRow(
    @DrawableRes icon: Int,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    enabled: Boolean = true,
    chevron: Boolean = false,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .springClick(enabled = enabled, pressed = 0.98f, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        IconBubble(icon)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (chevron) {
            Icon(
                painterResource(R.drawable.ic_chevron_right),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** A row with an icon, a title, an explanation and a switch. */
@Composable
fun ToggleRow(
    @DrawableRes icon: Int,
    title: String,
    subtitle: String?,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .springClick(enabled = enabled, pressed = 0.98f, role = Role.Switch) { onChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.5f },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        IconBubble(icon)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled, colors = appSwitchColors())
    }
}

/** Text fields on glass: a slightly more solid fill, a soft outline that turns to the palette's colour on focus. */
@Composable
fun glassFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = MaterialTheme.colorScheme.raised,
    unfocusedContainerColor = MaterialTheme.colorScheme.raised,
    disabledContainerColor = MaterialTheme.colorScheme.raised.copy(alpha = 0.5f),
    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
)

/** Switches with a glassy track when off. */
@Composable
fun appSwitchColors() = SwitchDefaults.colors(
    uncheckedTrackColor = glassFill(GlassLevel.Solid).copy(alpha = 0.6f),
    uncheckedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
)

/** A small grey note with an info icon. */
@Composable
fun Footnote(text: String, modifier: Modifier = Modifier) {
    Row(modifier.padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(
            painterResource(R.drawable.ic_info),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
            modifier = Modifier
                .padding(top = 1.dp)
                .size(16.dp),
        )
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

enum class Tone { INFO, ATTENTION, PROBLEM }

/** The accent colour of a [Tone]. */
@Composable
@ReadOnlyComposable
fun Tone.color(): Color = when (this) {
    Tone.INFO -> MaterialTheme.colorScheme.primary
    Tone.ATTENTION -> MaterialTheme.colorScheme.tertiary
    Tone.PROBLEM -> MaterialTheme.colorScheme.error
}

/** A note on glass with a coloured accent: [Tone.ATTENTION] for "please allow…", [Tone.PROBLEM] for real trouble. */
@Composable
fun InfoBanner(
    title: String,
    text: String,
    tone: Tone = Tone.ATTENTION,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val accent = tone.color()
    val (container, onContainer) = when (tone) {
        Tone.INFO -> colors.primaryContainer to colors.onPrimaryContainer
        Tone.ATTENTION -> colors.tertiaryContainer to colors.onTertiaryContainer
        Tone.PROBLEM -> colors.errorContainer to colors.onErrorContainer
    }
    val fill = lerp(glassFill(GlassLevel.Card), container.copy(alpha = 0.85f), 0.45f)
    Row(
        Modifier
            .fillMaxWidth()
            .glass(MaterialTheme.shapes.large, fill = fill)
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        IconBubble(
            if (tone == Tone.INFO) R.drawable.ic_info else R.drawable.ic_warning,
            size = 36.dp,
            container = accent,
            content = if (tone == Tone.PROBLEM) colors.onError else if (tone == Tone.INFO) colors.onPrimary else colors.onTertiary,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = onContainer)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = lerp(onContainer, colors.onSurface, 0.3f))
            if (actions != null) {
                androidx.compose.runtime.CompositionLocalProvider(LocalContentColor provides onContainer) {
                    Row(
                        Modifier.padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        content = actions,
                    )
                }
            }
        }
    }
}

/** A second, quieter action in an [InfoBanner], in the banner's text colour. */
@Composable
fun BannerTextButton(text: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, colors = ButtonDefaults.textButtonColors(contentColor = LocalContentColor.current)) {
        Text(text)
    }
}

/** The mic and the output calls will use, side by side on the palette's glowing gradient. */
@Composable
fun RouteHero(
    mic: AudioEndpoint?,
    sound: AudioEndpoint?,
    warning: String?,
    title: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val shape = MaterialTheme.shapes.large
    val glow = MaterialTheme.colorScheme.heroColors().first()
    val surface = Modifier
        .dropShadow(shape, Shadow(radius = 26.dp, color = glow, offset = DpOffset(0.dp, 10.dp), alpha = if (LocalDarkTheme.current) 0.3f else 0.34f))
        .clip(shape)
        .background(heroBrush())
        // A sheen across the top: the card catches the light like glass.
        .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.16f), Color.Transparent), endY = 260f))
        .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.4f), Color.White.copy(alpha = 0.06f))), shape)
    Column(
        modifier
            .fillMaxWidth()
            .then(
                if (onClick != null) {
                    Modifier.springClick(pressed = 0.98f, onClickLabel = "Change devices", surface = surface, onClick = onClick)
                } else {
                    surface
                },
            )
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White, modifier = Modifier.weight(1f))
            if (onClick != null) {
                Row(
                    Modifier
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.18f))
                        .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Change", style = MaterialTheme.typography.labelMedium, color = Color.White)
                    Icon(
                        painterResource(R.drawable.ic_chevron_right),
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RouteTile(
                "Mic",
                mic,
                Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
            RouteTile(
                "Sound",
                sound,
                Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
        }
        if (warning != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    painterResource(R.drawable.ic_warning),
                    contentDescription = null,
                    tint = WarningAmber,
                    modifier = Modifier.size(18.dp),
                )
                Text(warning, style = MaterialTheme.typography.bodySmall, color = Color.White)
            }
        }
    }
}

@Composable
private fun RouteTile(role: String, device: AudioEndpoint?, modifier: Modifier) {
    val shape = MaterialTheme.shapes.medium
    Column(
        modifier
            .clip(shape)
            .background(Color.White.copy(alpha = 0.14f))
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.32f), Color.White.copy(alpha = 0.06f))), shape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.2f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(device?.kind?.icon ?: R.drawable.ic_smartphone),
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(role, style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.85f))
        }
        Text(
            device?.shortName ?: "Phone's choice",
            style = MaterialTheme.typography.titleSmall,
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** On the other tabs during a call: who you're talking to and for how long. Tap to go back to it. */
@Composable
fun OngoingCallBar(call: CallState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    LiveBar(
        icon = R.drawable.ic_call,
        title = call.peerName,
        status = callStatusText(call),
        onClick = onClick,
        modifier = modifier,
        action = if (call.ringsHere) "Open" else "Return",
    )
}

/** A green pill for something live (a call, a group): pulsing dot, what it is, "Return". */
@Composable
fun LiveBar(
    @DrawableRes icon: Int,
    title: String,
    status: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    action: String = "Return",
) {
    val shape = CircleShape
    Row(
        modifier
            .fillMaxWidth()
            .springClick(
                pressed = 0.97f,
                onClickLabel = action,
                surface = Modifier
                    .dropShadow(shape, Shadow(radius = 16.dp, color = Color(0xFF1C9A57), offset = DpOffset(0.dp, 6.dp), alpha = 0.3f))
                    .clip(shape)
                    .background(LiveCallBrush)
                    .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.35f), Color.Transparent)), shape),
                onClick = onClick,
            )
            .padding(start = 8.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.22f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(icon), contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                status,
                style = MaterialTheme.typography.bodySmall.tabular(),
                color = Color.White.copy(alpha = 0.9f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        StatusDot(Color.White, size = 7.dp, pulse = true)
        Text(action, style = MaterialTheme.typography.labelLarge, color = Color.White)
    }
}

/** "Ringing…", "1:23" (ticking), "Reconnecting…  1:23", or why the call ended. */
@Composable
fun callStatusText(state: CallState): String {
    val elapsed = elapsedText(state.connectedAt.takeIf { state.phase == CallPhase.ACTIVE || state.phase == CallPhase.RECONNECTING })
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

/** "1:23" since [since] (SystemClock.elapsedRealtime()), ticking; null without a start time. */
@Composable
fun elapsedText(since: Long?): String? {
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

/** "Not connected: …", when a call would fall back from the kind of device you picked. */
fun routeWarning(mic: AudioEndpoint?, micKind: DeviceKind, sound: AudioEndpoint?, soundKind: DeviceKind): String? {
    val missing = buildList {
        if (mic != null && mic.kind != micKind) add(micKind.micLabel)
        if (sound != null && sound.kind != soundKind) add(soundKind.soundLabel)
    }
    return if (missing.isEmpty()) null else "Not connected: ${missing.joinToString(" and ")}. Calls use the next best device."
}

/** Icon for a kind of audio device. */
@get:DrawableRes
val DeviceKind.icon: Int
    get() = when (this) {
        DeviceKind.BLUETOOTH -> R.drawable.ic_bluetooth
        DeviceKind.WIRED -> R.drawable.ic_headset
        DeviceKind.PHONE -> R.drawable.ic_smartphone
        DeviceKind.SPEAKER -> R.drawable.ic_volume_up
    }

/** "BTSB-007NB" from "Bluetooth headset mic · BTSB-007NB"; the whole label when there's no product name. */
val AudioEndpoint.shortName: String
    get() = label.substringAfter(" · ").ifBlank { label }

/** Permissions calls need: mic, Bluetooth device access (Android 12+), notifications (Android 13+). */
fun callPermissions(): List<String> = buildList {
    add(Manifest.permission.RECORD_AUDIO)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(Manifest.permission.BLUETOOTH_CONNECT)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
}

fun permissionName(permission: String): String = when (permission) {
    Manifest.permission.RECORD_AUDIO -> "microphone"
    Manifest.permission.BLUETOOTH_CONNECT -> "nearby devices (Bluetooth)"
    Manifest.permission.POST_NOTIFICATIONS -> "notifications"
    else -> permission.substringAfterLast('.')
}

fun Context.isGranted(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

fun Context.copyText(label: String, text: String) {
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
    // Android 13+ shows its own "copied" confirmation.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
}

fun Context.toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

/** Opens a web page in the browser. */
fun Context.openWeb(url: String) {
    try {
        startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
    } catch (_: ActivityNotFoundException) {
        toast("No app here can open web pages.")
    }
}
