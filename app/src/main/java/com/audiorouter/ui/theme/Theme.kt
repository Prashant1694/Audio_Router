package com.audiorouter.ui.theme

import android.content.Context
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** True while the theme is dark: glass, glows and shadows differ between the two. */
val LocalDarkTheme = staticCompositionLocalOf { false }

/**
 * The app's look: colours from the wallpaper or a chosen palette (changing smoothly when you pick
 * another), Plus Jakarta Sans and generous rounded shapes. Motion is in design/Motion.kt.
 */
@Composable
fun AudioRouterTheme(appearance: Appearance = Appearance(), content: @Composable () -> Unit) {
    val dark = when (appearance.dark) {
        DarkMode.SYSTEM -> isSystemInDarkTheme()
        DarkMode.LIGHT -> false
        DarkMode.DARK -> true
    }
    val context = LocalContext.current
    val target = remember(appearance.colors, dark, context) { colorSchemeFor(context, appearance.colors, dark) }
    AppTheme(animated(target), dark, rememberEffects(appearance), content)
}

/**
 * Always dark, for the call and alert screens. With [seed] (the other person's colour) the
 * whole screen takes on their colour.
 */
@Composable
fun CallTheme(seed: Color? = null, appearance: Appearance = Appearance(), content: @Composable () -> Unit) {
    val context = LocalContext.current
    val target = remember(seed, appearance.colors, context) {
        if (seed != null) Palette.dark(seed) else colorSchemeFor(context, appearance.colors, dark = true)
    }
    AppTheme(animated(target), dark = true, rememberEffects(appearance), content)
}

@Composable
private fun AppTheme(colors: ColorScheme, dark: Boolean, effects: Effects, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalDarkTheme provides dark, LocalEffects provides effects) {
        MaterialTheme(colorScheme = colors, shapes = AppShapes, typography = AppTypography) {
            // Text and icons nobody gave a colour. Material's own default is black, also on dark sheets.
            CompositionLocalProvider(LocalContentColor provides colors.onSurface, content = content)
        }
    }
}

fun colorSchemeFor(context: Context, choice: ColorChoice, dark: Boolean): ColorScheme {
    if (choice == ColorChoice.WALLPAPER && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        return if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    }
    val seed = choice.seed ?: ColorChoice.OCEAN.seed!!
    return if (dark) Palette.dark(seed) else Palette.light(seed)
}

/** The scheme, gliding to new colours over half a second when it changes. */
@Composable
private fun animated(target: ColorScheme): ColorScheme {
    val spec: AnimationSpec<Color> = tween(durationMillis = 550)
    @Composable
    fun Color.animate(): Color = animateColorAsState(this, spec, label = "scheme").value
    return target.copy(
        primary = target.primary.animate(),
        onPrimary = target.onPrimary.animate(),
        primaryContainer = target.primaryContainer.animate(),
        onPrimaryContainer = target.onPrimaryContainer.animate(),
        inversePrimary = target.inversePrimary.animate(),
        secondary = target.secondary.animate(),
        onSecondary = target.onSecondary.animate(),
        secondaryContainer = target.secondaryContainer.animate(),
        onSecondaryContainer = target.onSecondaryContainer.animate(),
        tertiary = target.tertiary.animate(),
        onTertiary = target.onTertiary.animate(),
        tertiaryContainer = target.tertiaryContainer.animate(),
        onTertiaryContainer = target.onTertiaryContainer.animate(),
        background = target.background.animate(),
        onBackground = target.onBackground.animate(),
        surface = target.surface.animate(),
        onSurface = target.onSurface.animate(),
        surfaceVariant = target.surfaceVariant.animate(),
        onSurfaceVariant = target.onSurfaceVariant.animate(),
        surfaceTint = target.surfaceTint.animate(),
        inverseSurface = target.inverseSurface.animate(),
        inverseOnSurface = target.inverseOnSurface.animate(),
        outline = target.outline.animate(),
        outlineVariant = target.outlineVariant.animate(),
        surfaceBright = target.surfaceBright.animate(),
        surfaceDim = target.surfaceDim.animate(),
        surfaceContainerLowest = target.surfaceContainerLowest.animate(),
        surfaceContainerLow = target.surfaceContainerLow.animate(),
        surfaceContainer = target.surfaceContainer.animate(),
        surfaceContainerHigh = target.surfaceContainerHigh.animate(),
        surfaceContainerHighest = target.surfaceContainerHighest.animate(),
    )
}

internal val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(36.dp),
)
