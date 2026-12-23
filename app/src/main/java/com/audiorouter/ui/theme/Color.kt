package com.audiorouter.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

/** Green for "answer" and "call": the colour people expect for it. */
val CallGreen = Color(0xFF22A45D)

/** Red for "hang up" and "decline". Fixed, so it reads the same on light and dark screens. */
val HangUpRed = Color(0xFFE5484D)

/** Warnings on dark or coloured backgrounds ("phone is using…"). */
val WarningAmber = Color(0xFFFFD48A)

/** "In use" on the always-dark call screen. */
val InUseGreen = Color(0xFF7EE2A8)

/** Behind the "on a call" bar and card: a living green. */
val LiveCallBrush = Brush.linearGradient(listOf(Color(0xFF2FBF71), Color(0xFF14946B)))

/** Answer / call buttons. */
val CallGreenBrush = Brush.linearGradient(listOf(Color(0xFF3CCB7F), Color(0xFF1C9A57)))

/** Hang-up / decline buttons. */
val HangUpBrush = Brush.linearGradient(listOf(Color(0xFFFF6B6B), Color(0xFFD9363E)))

val ColorScheme.isLight: Boolean
    get() = background.luminance() > 0.5f

/**
 * The app's signature gradient, from this palette's main colour into its accent: behind hero
 * cards, the main buttons and the app's mark. White text reads on it in light and dark.
 */
@Composable
@ReadOnlyComposable
fun heroBrush(): Brush = MaterialTheme.colorScheme.heroBrush()

fun ColorScheme.heroBrush(): Brush = Brush.linearGradient(heroColors())

fun ColorScheme.heroColors(): List<Color> =
    if (isLight) {
        listOf(primary, lerp(primary, tertiary, 0.55f))
    } else {
        // The dark scheme's primary is a pastel: use the deeper container tones under white text.
        listOf(lerp(primaryContainer, primary, 0.25f), lerp(primaryContainer, tertiaryContainer, 0.7f))
    }

/** Glass cards and grouped rows: frosted white on light, smoked glass on dark. */
val ColorScheme.card: Color
    get() = if (isLight) surfaceContainerLowest.copy(alpha = 0.72f) else surfaceContainerHigh.copy(alpha = 0.58f)

/** Something laid on a glass card (a field, a chip): a little more solid than the card. */
val ColorScheme.raised: Color
    get() = if (isLight) surfaceContainerLowest.copy(alpha = 0.9f) else surfaceContainerHighest.copy(alpha = 0.7f)

private val AvatarGradients = listOf(
    Color(0xFF5B86FF) to Color(0xFF3A50D9),
    Color(0xFFA27BFF) to Color(0xFF6D42E3),
    Color(0xFFFF77AB) to Color(0xFFD63D80),
    Color(0xFFFF905F) to Color(0xFFE0522C),
    Color(0xFFF7AE3B) to Color(0xFFC97400),
    Color(0xFF41CF8F) to Color(0xFF189A62),
    Color(0xFF34C8D6) to Color(0xFF0A8EA3),
    Color(0xFF7D87FF) to Color(0xFF4A52CC),
)

private fun avatarIndex(name: String) = Math.floorMod(name.trim().lowercase().hashCode(), AvatarGradients.size)

/** A colour per name that stays the same, so each person keeps theirs. White text reads on all of them. */
fun avatarColor(name: String): Color = AvatarGradients[avatarIndex(name)].let { (a, b) -> lerp(a, b, 0.5f) }

/** The same person's colour as a soft two-tone gradient (avatars, their chat, their call). */
fun avatarBrush(name: String): Brush = AvatarGradients[avatarIndex(name)].let { (a, b) -> Brush.linearGradient(listOf(a, b)) }
