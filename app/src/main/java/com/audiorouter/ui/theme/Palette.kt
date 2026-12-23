package com.audiorouter.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

/**
 * Whole colour schemes grown from one seed colour, the way Material You does it from a wallpaper:
 * a few tonal palettes (one hue, every lightness), then each role of the scheme takes a tone.
 *
 * Tones are CIE L* (0 black … 100 white), so two roles 40+ tones apart always read against each
 * other. Hue and colourfulness come from OKLCH, which keeps a hue looking like itself (a blue stays
 * blue, not purple) as it gets lighter or darker.
 */
object Palette {
    /** A light and a dark scheme from [seed]. */
    fun schemes(seed: Color): Pair<ColorScheme, ColorScheme> {
        val p = Tones.of(seed)
        return light(p) to dark(p)
    }

    fun light(seed: Color): ColorScheme = light(Tones.of(seed))

    fun dark(seed: Color): ColorScheme = dark(Tones.of(seed))

    private fun light(p: Tones): ColorScheme = lightColorScheme(
        primary = p.primary(40),
        onPrimary = p.primary(100),
        primaryContainer = p.primary(90),
        onPrimaryContainer = p.primary(10),
        inversePrimary = p.primary(80),
        secondary = p.secondary(40),
        onSecondary = p.secondary(100),
        secondaryContainer = p.secondary(90),
        onSecondaryContainer = p.secondary(10),
        tertiary = p.tertiary(40),
        onTertiary = p.tertiary(100),
        tertiaryContainer = p.tertiary(90),
        onTertiaryContainer = p.tertiary(10),
        background = p.neutral(98),
        onBackground = p.neutral(10),
        surface = p.neutral(98),
        onSurface = p.neutral(10),
        surfaceVariant = p.neutralVariant(90),
        onSurfaceVariant = p.neutralVariant(30),
        surfaceTint = p.primary(40),
        inverseSurface = p.neutral(20),
        inverseOnSurface = p.neutral(95),
        error = ErrorTones(40),
        onError = ErrorTones(100),
        errorContainer = ErrorTones(90),
        onErrorContainer = ErrorTones(10),
        outline = p.neutralVariant(50),
        outlineVariant = p.neutralVariant(80),
        scrim = Color.Black,
        surfaceBright = p.neutral(98),
        surfaceDim = p.neutral(87),
        surfaceContainerLowest = p.neutral(100),
        surfaceContainerLow = p.neutral(96),
        surfaceContainer = p.neutral(94),
        surfaceContainerHigh = p.neutral(92),
        surfaceContainerHighest = p.neutral(90),
    )

    private fun dark(p: Tones): ColorScheme = darkColorScheme(
        primary = p.primary(80),
        onPrimary = p.primary(20),
        primaryContainer = p.primary(30),
        onPrimaryContainer = p.primary(90),
        inversePrimary = p.primary(40),
        secondary = p.secondary(80),
        onSecondary = p.secondary(20),
        secondaryContainer = p.secondary(30),
        onSecondaryContainer = p.secondary(90),
        tertiary = p.tertiary(80),
        onTertiary = p.tertiary(20),
        tertiaryContainer = p.tertiary(30),
        onTertiaryContainer = p.tertiary(90),
        background = p.neutral(6),
        onBackground = p.neutral(90),
        surface = p.neutral(6),
        onSurface = p.neutral(90),
        surfaceVariant = p.neutralVariant(30),
        onSurfaceVariant = p.neutralVariant(80),
        surfaceTint = p.primary(80),
        inverseSurface = p.neutral(90),
        inverseOnSurface = p.neutral(20),
        error = ErrorTones(80),
        onError = ErrorTones(20),
        errorContainer = ErrorTones(30),
        onErrorContainer = ErrorTones(90),
        outline = p.neutralVariant(60),
        outlineVariant = p.neutralVariant(30),
        scrim = Color.Black,
        surfaceBright = p.neutral(24),
        surfaceDim = p.neutral(6),
        surfaceContainerLowest = p.neutral(4),
        surfaceContainerLow = p.neutral(10),
        surfaceContainer = p.neutral(12),
        surfaceContainerHigh = p.neutral(17),
        surfaceContainerHighest = p.neutral(22),
    )

    /** [seed] at CIE L* [tone], as colourful as it can be there. */
    fun tone(seed: Color, tone: Int): Color {
        val (_, c, h) = Oklch.of(seed)
        return Oklch.atTone(tone.toDouble(), c, h)
    }

    /** The tonal palettes of one scheme: what each role picks its tone from. */
    private class Tones(hue: Double, chroma: Double) {
        private val primaryC = chroma.coerceAtLeast(0.1)
        private val primaryH = hue
        private val tertiaryH = hue + 60.0

        fun primary(t: Int) = Oklch.atTone(t.toDouble(), primaryC, primaryH)
        fun secondary(t: Int) = Oklch.atTone(t.toDouble(), 0.045, primaryH)
        fun tertiary(t: Int) = Oklch.atTone(t.toDouble(), (primaryC * 0.75).coerceIn(0.06, 0.12), tertiaryH)
        fun neutral(t: Int) = Oklch.atTone(t.toDouble(), 0.010, primaryH)
        fun neutralVariant(t: Int) = Oklch.atTone(t.toDouble(), 0.022, primaryH)

        companion object {
            fun of(seed: Color): Tones {
                val (_, c, h) = Oklch.of(seed)
                // Greys get a gentle colour of their own; bright seeds are tamed a little.
                return Tones(h, c.coerceIn(0.1, 0.16))
            }
        }
    }

    private object ErrorTones {
        operator fun invoke(t: Int): Color = Oklch.atTone(t.toDouble(), 0.19, 27.0)
    }
}

/** OKLCH (Björn Ottosson's OKLab in polar form): lightness 0..1, chroma ≈ 0..0.37, hue in degrees. */
internal object Oklch {
    data class Lch(val l: Double, val c: Double, val h: Double)

    fun of(color: Color): Lch {
        val r = linear(color.red.toDouble())
        val g = linear(color.green.toDouble())
        val b = linear(color.blue.toDouble())
        val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        val okL = 0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s
        val okA = 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s
        val okB = 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s
        val hue = Math.toDegrees(atan2(okB, okA)).let { if (it < 0) it + 360 else it }
        return Lch(okL, hypot(okA, okB), hue)
    }

    /**
     * The colour of hue [h] whose CIE L* is [tone], with chroma [c] or as much of it as sRGB can show.
     */
    fun atTone(tone: Double, c: Double, h: Double): Color {
        if (tone <= 0.0) return Color.Black
        if (tone >= 100.0) return Color.White
        val y = yFromLstar(tone)
        // Largest chroma ≤ c that fits in sRGB at this luminance.
        var lo = 0.0
        var hi = c
        var best = rgbAt(y, 0.0, h)!!
        rgbAt(y, c, h)?.let { return it.toColor() }
        repeat(14) {
            val mid = (lo + hi) / 2
            val rgb = rgbAt(y, mid, h)
            if (rgb != null) {
                lo = mid
                best = rgb
            } else {
                hi = mid
            }
        }
        return best.toColor()
    }

    /** Linear sRGB at luminance [y] for chroma [c] and hue [h], or null if it falls outside sRGB. */
    private fun rgbAt(y: Double, c: Double, h: Double): DoubleArray? {
        val a = c * cos(Math.toRadians(h))
        val b = c * sin(Math.toRadians(h))
        // Luminance grows with OKLab L at a fixed a/b: find the L that gives y.
        var lo = 0.0
        var hi = 1.0
        var rgb = DoubleArray(3)
        repeat(24) {
            val mid = (lo + hi) / 2
            rgb = toLinear(mid, a, b)
            val lum = 0.2126 * rgb[0] + 0.7152 * rgb[1] + 0.0722 * rgb[2]
            if (lum < y) lo = mid else hi = mid
        }
        val eps = 1e-4
        return if (rgb.all { it >= -eps && it <= 1 + eps }) rgb else null
    }

    private fun toLinear(okL: Double, a: Double, b: Double): DoubleArray {
        val l = (okL + 0.3963377774 * a + 0.2158037573 * b).pow(3)
        val m = (okL - 0.1055613458 * a - 0.0638541728 * b).pow(3)
        val s = (okL - 0.0894841775 * a - 1.2914855480 * b).pow(3)
        return doubleArrayOf(
            4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
            -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
            -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s,
        )
    }

    private fun DoubleArray.toColor(): Color =
        Color(
            red = gamma(this[0]).toFloat().coerceIn(0f, 1f),
            green = gamma(this[1]).toFloat().coerceIn(0f, 1f),
            blue = gamma(this[2]).toFloat().coerceIn(0f, 1f),
        )

    private fun linear(v: Double): Double = if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)

    private fun gamma(v: Double): Double {
        val x = v.coerceIn(0.0, 1.0)
        return if (x <= 0.0031308) 12.92 * x else 1.055 * x.pow(1 / 2.4) - 0.055
    }

    /** Relative luminance (0..1) of CIE L* [lstar]. */
    private fun yFromLstar(lstar: Double): Double {
        val ft = (lstar + 16) / 116
        val ft3 = ft * ft * ft
        return if (ft3 > 216.0 / 24389.0) ft3 else (116 * ft - 16) / (24389.0 / 27.0)
    }

    /** CIE L* of [color], for tests and contrast checks. */
    fun lstar(color: Color): Double {
        val y = 0.2126 * linear(color.red.toDouble()) + 0.7152 * linear(color.green.toDouble()) + 0.0722 * linear(color.blue.toDouble())
        return if (y <= 216.0 / 24389.0) y * 24389.0 / 27.0 else 116 * cbrt(y) - 16
    }
}
