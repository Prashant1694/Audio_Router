package com.audiorouter.ui.design

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.audiorouter.ui.theme.LocalEffects
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The app's motion: physical springs for movement, quick settles for colour and fades. */
object Springs {
    /** Things moving into place: lively but calm. */
    fun <T> spatial(): SpringSpec<T> = spring(dampingRatio = 0.82f, stiffness = 420f)

    /** A playful overshoot: presses, toggles, badges. */
    fun <T> bouncy(): SpringSpec<T> = spring(dampingRatio = 0.55f, stiffness = 520f)

    /** Quick and precise: indicators, small hops. */
    fun <T> snappy(): SpringSpec<T> = spring(dampingRatio = 0.86f, stiffness = 900f)

    /** Slow drifts and big surfaces. */
    fun <T> gentle(): SpringSpec<T> = spring(dampingRatio = 0.95f, stiffness = 160f)

    /** Colour and opacity: no bounce. */
    fun <T> effect(): SpringSpec<T> = spring(dampingRatio = 1f, stiffness = 1400f)
}

/** Material's emphasized curve: fast start, long soft landing (screen changes). */
val Emphasized: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
val EmphasizedDecelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
val EmphasizedAccelerate: Easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

/** Shrinks a little while pressed and springs back: makes glass feel touchable. */
@Composable
fun Modifier.pressScale(interaction: MutableInteractionSource, pressed: Float = 0.96f): Modifier {
    val isPressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (isPressed) pressed else 1f, Springs.bouncy(), label = "press")
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * [clickable] with the press spring, a ripple and (optionally) a light tick of haptics.
 *
 * [surface] is what the press squeezes along with the content: the thing's shadow, shape, fill
 * and edge. Put that decoration here rather than before this modifier, or only the content would
 * move while the button stayed still. Its clip also bounds the ripple.
 *
 * Something clickable takes long presses too: inside a thing with a long press of its own (a
 * picture in a message), pass that on as [onLongClick].
 */
@Composable
fun Modifier.springClick(
    enabled: Boolean = true,
    pressed: Float = 0.96f,
    haptic: Boolean = false,
    role: Role? = Role.Button,
    onClickLabel: String? = null,
    onLongClickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    surface: Modifier = Modifier,
    onClick: () -> Unit,
): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current
    val click = {
        if (haptic) haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
        onClick()
    }
    return this
        .pressScale(interaction, pressed)
        .then(surface)
        .then(
            if (onLongClick == null) {
                Modifier.clickable(
                    interactionSource = interaction,
                    indication = ripple(),
                    enabled = enabled,
                    role = role,
                    onClickLabel = onClickLabel,
                    onClick = click,
                )
            } else {
                Modifier.combinedClickable(
                    interactionSource = interaction,
                    indication = ripple(),
                    enabled = enabled,
                    role = role,
                    onClickLabel = onClickLabel,
                    onLongClickLabel = onLongClickLabel,
                    onLongClick = onLongClick,
                    onClick = click,
                )
            },
        )
}

/**
 * [value], or while it's null the last value it had. Lets something animate away after the
 * thing it showed is gone (a bar for a call that just ended).
 */
@Composable
fun <T : Any> rememberLast(value: T?): T? {
    val last = remember { arrayOfNulls<Any>(1) }
    if (value != null) last[0] = value
    @Suppress("UNCHECKED_CAST")
    return value ?: last[0] as T?
}

/** When the current screen appeared: list items that show up right then glide in, later ones don't. */
val LocalScreenShownAt = staticCompositionLocalOf { 0L }

/**
 * Rises and fades in on arrival, one after another by [index]. Only for items that are there
 * when the screen opens, so scrolling never replays it. With animations off it shows at once.
 */
@Composable
fun Modifier.appear(index: Int = 0): Modifier {
    val shownAt = LocalScreenShownAt.current
    val motion = LocalEffects.current.motion
    val fresh = remember { motion && SystemClock.elapsedRealtime() - shownAt < 500L }
    if (!fresh) return this
    val progress = remember { Animatable(0f) }
    val rise = with(LocalDensity.current) { 18.dp.toPx() }
    LaunchedEffect(Unit) {
        delay((index.coerceAtMost(10) * 38L))
        launch { progress.animateTo(1f, tween(durationMillis = 520, easing = EmphasizedDecelerate)) }
    }
    return this.graphicsLayer {
        val p = progress.value
        alpha = p
        translationY = (1f - p) * rise
    }
}
