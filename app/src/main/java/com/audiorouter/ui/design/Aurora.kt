package com.audiorouter.ui.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.audiorouter.ui.theme.LocalDarkTheme
import com.audiorouter.ui.theme.LocalEffects
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Where the background's three glows sit (fractions of the screen) and how strong they are.
 * Each tab and screen has its own; changing screens glides the glows to their new places.
 */
@Immutable
data class AuroraMood(
    val main: Offset,
    val accent: Offset,
    val soft: Offset,
    val strength: Float = 1f,
    /** Replaces the palette's main colour (a person's colour on their chat or call). */
    val tint: Color? = null,
) {
    companion object {
        val People = AuroraMood(Offset(0.0f, -0.05f), Offset(1.05f, 0.38f), Offset(0.1f, 1.0f))
        val Ride = AuroraMood(Offset(1.0f, -0.02f), Offset(-0.05f, 0.45f), Offset(0.9f, 1.02f), strength = 1.05f)
        val Audio = AuroraMood(Offset(0.5f, -0.12f), Offset(1.05f, 0.7f), Offset(-0.05f, 0.85f))
        val Settings = AuroraMood(Offset(0.95f, -0.08f), Offset(-0.1f, 0.3f), Offset(0.6f, 1.05f), strength = 0.75f)
        val Detail = AuroraMood(Offset(0.15f, -0.1f), Offset(1.05f, 0.55f), Offset(0.3f, 1.08f), strength = 0.85f)
        val Call = AuroraMood(Offset(0.5f, 0.12f), Offset(1.1f, 0.85f), Offset(-0.1f, 0.75f), strength = 1.15f)
    }
}

private val OffsetConverter = TwoWayConverter<Offset, AnimationVector2D>(
    convertToVector = { AnimationVector2D(it.x, it.y) },
    convertFromVector = { Offset(it.v1, it.v2) },
)

/**
 * The living background behind the glass: the palette's colours as three large soft glows on a
 * calm base, drifting very slowly, with a fine grain. The drift redraws about 15 times a second
 * (it moves less than a pixel per step), only while the screen is showing, and stops in battery
 * saver or with "lighter effects".
 */
@Composable
fun AuroraBackground(mood: AuroraMood, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDarkTheme.current
    val ambient = LocalEffects.current.ambient

    val main = remember { Animatable(mood.main, OffsetConverter) }
    val accent = remember { Animatable(mood.accent, OffsetConverter) }
    val soft = remember { Animatable(mood.soft, OffsetConverter) }
    val strength = remember { Animatable(mood.strength) }
    LaunchedEffect(mood) {
        val glide = spring<Offset>(dampingRatio = 1f, stiffness = 60f)
        launch { main.animateTo(mood.main, glide) }
        launch { accent.animateTo(mood.accent, glide) }
        launch { soft.animateTo(mood.soft, glide) }
        launch { strength.animateTo(mood.strength, spring(dampingRatio = 1f, stiffness = 60f)) }
    }

    val time = remember { mutableFloatStateOf(0f) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(ambient, lifecycle) {
        if (!ambient) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var start = -1L
            val offset = time.floatValue
            while (true) {
                withFrameNanos { now ->
                    if (start < 0) start = now
                    time.floatValue = offset + (now - start) / 1_000_000_000f
                }
                delay(66)
            }
        }
    }

    val tint = mood.tint
    val primary = tint?.let { lerp(colors.primary, it, 0.75f) } ?: colors.primary
    val primaryContainer = tint?.let { lerp(colors.primaryContainer, it, if (dark) 0.45f else 0.35f) } ?: colors.primaryContainer
    val base = if (dark) colors.surfaceContainerLowest else lerp(colors.surface, colors.primaryContainer, 0.12f)
    val glowMain = if (dark) lerp(primaryContainer, primary, 0.18f).copy(alpha = 0.78f) else lerp(primaryContainer, primary, 0.32f).copy(alpha = 0.82f)
    val glowAccent = if (dark) lerp(colors.tertiaryContainer, colors.tertiary, 0.1f).copy(alpha = 0.6f) else lerp(colors.tertiaryContainer, colors.tertiary, 0.22f).copy(alpha = 0.7f)
    val glowSoft = if (dark) lerp(colors.secondaryContainer, primaryContainer, 0.6f).copy(alpha = 0.55f) else lerp(colors.secondaryContainer, primaryContainer, 0.5f).copy(alpha = 0.8f)
    val grain = remember { grainBitmap() }
    val grainBrush = remember(grain) { ShaderBrush(ImageShader(grain, TileMode.Repeated, TileMode.Repeated)) }

    Canvas(modifier.fillMaxSize()) {
        drawRect(base)
        val t = time.floatValue * (2f * PI.toFloat() / 40f) // one loop every 40 s
        val k = strength.value
        val w = size.width
        val h = size.height
        val reach = maxOf(w, h)
        glow(main.value.wobble(t, 1f, 0.3f), reach * 0.78f, glowMain, k)
        glow(accent.value.wobble(t, 2f, 2.1f), reach * 0.66f, glowAccent, k)
        glow(soft.value.wobble(t, 1f, 4.2f), reach * 0.74f, glowSoft, k)
        drawRect(grainBrush, alpha = if (dark) 0.07f else 0.05f, blendMode = BlendMode.Overlay)
    }
}

/** A slow figure-of-eight around the anchor, in fractions of the screen. */
private fun Offset.wobble(t: Float, speed: Float, phase: Float): Offset =
    Offset(x + 0.07f * cos(t * speed + phase), y + 0.045f * sin(t * (speed + 1f) + phase))

private fun DrawScope.glow(anchor: Offset, radius: Float, color: Color, strength: Float) {
    val center = Offset(anchor.x * size.width, anchor.y * size.height)
    val a = (color.alpha * strength).coerceIn(0f, 1f)
    // Several stops: a soft, gaussian-like falloff instead of a spotlight edge.
    val brush = Brush.radialGradient(
        0f to color.copy(alpha = a),
        0.35f to color.copy(alpha = a * 0.72f),
        0.62f to color.copy(alpha = a * 0.3f),
        0.85f to color.copy(alpha = a * 0.08f),
        1f to color.copy(alpha = 0f),
        center = center,
        radius = radius,
    )
    drawRect(brush)
}

/** Fine monochrome noise, tiled over the screen: takes the plastic look off smooth gradients. */
private fun grainBitmap(): ImageBitmap {
    val n = 128
    val random = Random(7)
    val pixels = IntArray(n * n) {
        val v = random.nextInt(256)
        (0xFF shl 24) or (v shl 16) or (v shl 8) or v
    }
    val bitmap = android.graphics.Bitmap.createBitmap(pixels, n, n, android.graphics.Bitmap.Config.ARGB_8888)
    return bitmap.asImageBitmap()
}
