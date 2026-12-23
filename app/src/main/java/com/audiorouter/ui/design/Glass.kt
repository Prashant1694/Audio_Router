package com.audiorouter.ui.design

import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.audiorouter.ui.theme.LocalDarkTheme
import com.audiorouter.ui.theme.LocalEffects
import com.audiorouter.ui.theme.card
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource

/** What frosted bars on this screen blur: the screen's background and content. */
val LocalHazeState = staticCompositionLocalOf<HazeState?> { null }

/** How much of the background shows through a piece of glass. */
enum class GlassLevel { Clear, Card, Bar, Solid }

/** The fill of glass at [level] in the current theme (before any blur). */
@Composable
@ReadOnlyComposable
fun glassFill(level: GlassLevel = GlassLevel.Card): Color {
    val c = MaterialTheme.colorScheme
    val dark = LocalDarkTheme.current
    return when (level) {
        GlassLevel.Clear -> if (dark) Color.White.copy(alpha = 0.07f) else Color.White.copy(alpha = 0.38f)
        GlassLevel.Card -> c.card
        GlassLevel.Bar -> if (dark) c.surfaceContainer.copy(alpha = 0.72f) else c.surfaceContainerLowest.copy(alpha = 0.78f)
        GlassLevel.Solid -> if (dark) c.surfaceContainerHigh.copy(alpha = 0.96f) else c.surfaceContainerLowest.copy(alpha = 0.97f)
    }
}

/** Dialogs: nearly solid glass (the window behind is blurred where the phone allows it). */
@Composable
@ReadOnlyComposable
fun dialogColor(): Color = glassFill(GlassLevel.Solid)

/** The glass edge: a fine line, brighter at the top as if lit from above. */
@Composable
@ReadOnlyComposable
fun glassEdge(): Brush {
    val dark = LocalDarkTheme.current
    return Brush.verticalGradient(
        if (dark) {
            listOf(Color.White.copy(alpha = 0.2f), Color.White.copy(alpha = 0.05f))
        } else {
            listOf(Color.White.copy(alpha = 0.95f), Color.White.copy(alpha = 0.35f))
        },
    )
}

/**
 * A frosted panel lying on the background: translucent fill, a fine lit edge and, on the light
 * theme, a soft shadow tinted with the palette (dark glass casts no visible shadow).
 */
@Composable
fun Modifier.glass(
    shape: Shape = MaterialTheme.shapes.large,
    level: GlassLevel = GlassLevel.Card,
    shadow: Boolean = true,
    fill: Color = glassFill(level),
): Modifier {
    val dark = LocalDarkTheme.current
    val shadowColor = lerp(Color(0xFF0B1030), MaterialTheme.colorScheme.primary, 0.35f)
    return this
        .then(
            if (shadow && !dark) {
                Modifier.dropShadow(shape, Shadow(radius = 22.dp, color = shadowColor, offset = DpOffset(0.dp, 8.dp), alpha = 0.11f))
            } else {
                Modifier
            },
        )
        .clip(shape)
        .background(fill)
        .border(1.dp, glassEdge(), shape)
}

/**
 * Frosted glass over moving content (bars, the message box): what's behind is really blurred on
 * Android 12+; a more solid tint stands in on older phones or with "lighter effects".
 */
@Composable
fun Modifier.frosted(
    shape: Shape,
    level: GlassLevel = GlassLevel.Bar,
    edge: Boolean = true,
    blurRadius: Dp = 26.dp,
): Modifier {
    val haze = LocalHazeState.current
    val effects = LocalEffects.current
    val dark = LocalDarkTheme.current
    val fill = glassFill(level)
    val clipped = this.clip(shape)
    val glassy = if (haze != null && effects.blur) {
        clipped.hazeBlur(
            HazeInput.Sources(haze),
            HazeBlurStyle {
                blurRadius(blurRadius)
                noiseFactor(if (dark) 0.1f else 0.08f)
                colorEffects(listOf(HazeColorEffect.tint(fill.copy(alpha = (fill.alpha * 0.82f).coerceAtMost(1f)))))
            },
        )
    } else {
        clipped.background(fill.copy(alpha = (fill.alpha + 0.16f).coerceAtMost(0.97f)))
    }
    return if (edge) glassy.border(1.dp, glassEdge(), shape) else glassy
}

/** Marks what frosted bars may blur (the background and the scrolling content). */
@Composable
fun Modifier.blurSource(zIndex: Float = 0f): Modifier {
    val haze = LocalHazeState.current ?: return this
    return this.hazeSource(haze, zIndex = zIndex)
}

/** A [Box] made of [glass]. */
@Composable
fun GlassBox(
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.large,
    level: GlassLevel = GlassLevel.Card,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier.glass(shape, level), content = content)
}

/**
 * An [AlertDialog] on nearly solid glass, the screen behind it blurred where the phone allows
 * (Android 12+ with window blur on).
 */
@Composable
fun GlassDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    properties: DialogProperties = DialogProperties(),
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            BlurBehindWindow()
            confirmButton()
        },
        modifier = modifier,
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        text = text,
        containerColor = dialogColor(),
        iconContentColor = MaterialTheme.colorScheme.primary,
        properties = properties,
    )
}

/**
 * Inside a dialog or bottom sheet: blurs the app behind its window (Android 12+, when the phone
 * allows window blur), like frosted glass laid over the screen.
 */
@Composable
fun BlurBehindWindow(radius: Dp = 28.dp) {
    val view = LocalView.current
    val effects = LocalEffects.current
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !effects.blur) return
    val px = with(androidx.compose.ui.platform.LocalDensity.current) { radius.roundToPx() }
    DisposableEffect(view, px) {
        val window = (view.parent as? DialogWindowProvider)?.window
            ?: generateSequence(view.parent) { it.parent }.filterIsInstance<DialogWindowProvider>().firstOrNull()?.window
        val wm = view.context.getSystemService(WindowManager::class.java)
        if (window != null && wm?.isCrossWindowBlurEnabled == true) {
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.attributes = window.attributes.apply { blurBehindRadius = px }
        }
        onDispose { }
    }
}
