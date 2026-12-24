package com.audiorouter.world

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/** The light of a moment: sun, sky and haze. Colours are linear (not yet made for the screen). */
class Light(
    /** Towards the sun, or the moon at night. */
    val toSun: FloatArray,
    val sun: FloatArray,
    val skyUp: FloatArray,
    val skyDown: FloatArray,
    val zenith: FloatArray,
    val horizon: FloatArray,
    val glow: FloatArray,
    /** 0 by day, 1 at night: street lamps, windows, headlights. */
    val night: Float,
    /** How dark shadows are: 0 with the sun below the horizon. */
    val shadow: Float,
    /** How far the camera opens: little at noon, much at night. */
    val exposure: Float,
) {
    companion object {
        private class Mood(
            val elevation: Double, val exposure: Double, val sun: FloatArray, val up: FloatArray, val zenith: FloatArray, val horizon: FloatArray,
            val glow: FloatArray,
        )

        private fun c(r: Double, g: Double, b: Double) = floatArrayOf(r.toFloat(), g.toFloat(), b.toFloat())

        /** From deep night to noon. Sky colours are as the eye sees them next to the land, so brighter than the light they give. */
        private val MOODS = listOf(
            Mood(-90.0, 1.40, c(.055, .080, .145), c(.040, .056, .100), c(.004, .008, .022), c(.018, .026, .052), c(.010, .014, .024)),
            Mood(-14.0, 1.40, c(.055, .080, .145), c(.044, .060, .105), c(.006, .011, .030), c(.030, .036, .066), c(.020, .020, .030)),
            Mood(-6.0, 1.25, c(.10, .11, .17), c(.110, .135, .220), c(.030, .060, .160), c(.260, .190, .220), c(.45, .20, .10)),
            Mood(-1.0, 0.95, c(.60, .26, .12), c(.230, .240, .320), c(.080, .140, .320), c(.700, .380, .240), c(1.2, .50, .18)),
            Mood(5.0, 0.62, c(2.4, 1.25, .54), c(.330, .380, .510), c(.150, .290, .640), c(.980, .720, .510), c(1.3, .72, .30)),
            Mood(14.0, 0.50, c(3.2, 2.32, 1.50), c(.420, .530, .740), c(.190, .440, 1.00), c(1.080, 1.080, 1.080), c(1.0, .75, .45)),
            Mood(35.0, 0.43, c(3.6, 3.13, 2.52), c(.480, .640, .900), c(.190, .500, 1.28), c(1.080, 1.330, 1.580), c(.75, .68, .54)),
            Mood(90.0, 0.41, c(3.7, 3.40, 2.93), c(.500, .680, .960), c(.170, .490, 1.32), c(1.050, 1.350, 1.680), c(.62, .58, .53)),
        )

        /** The light at [t] (ms since 1970) over a place. */
        fun at(t: Long, lat: Double, lng: Double): Light = of(Sun.at(t, lat, lng))

        fun of(position: Sun.Position): Light {
            val e = position.elevation
            val k = MOODS.indexOfLast { it.elevation <= e }.coerceIn(0, MOODS.size - 2)
            val a = MOODS[k]
            val b = MOODS[k + 1]
            val f = ((e - a.elevation) / (b.elevation - a.elevation)).toFloat().coerceIn(0f, 1f)
            fun mix(get: (Mood) -> FloatArray) = FloatArray(3) { get(a)[it] + (get(b)[it] - get(a)[it]) * f }
            val moon = e < -4
            // The moon stands wherever it makes a nice picture. The sun doesn't sink below a few
            // degrees for the shadows, which would get endless.
            val azimuth = Math.toRadians(if (moon) position.azimuth + 140 else position.azimuth)
            val height = Math.toRadians(if (moon) 42.0 else e.coerceAtLeast(6.0))
            val up = mix { it.up }
            return Light(
                toSun = c(sin(azimuth) * cos(height), cos(azimuth) * cos(height), sin(height)),
                sun = mix { it.sun },
                skyUp = up,
                skyDown = floatArrayOf(up[0] * .52f, up[1] * .46f, up[2] * .38f),
                zenith = mix { it.zenith },
                horizon = mix { it.horizon },
                glow = mix { it.glow },
                night = ((2.0 - e) / 8.0).coerceIn(0.0, 1.0).toFloat(),
                shadow = if (moon) 0.5f else ((e + 1.5) / 5.0).coerceIn(0.0, 1.0).toFloat(),
                exposure = (a.exposure + (b.exposure - a.exposure) * f).toFloat(),
            )
        }
    }
}

/**
 * The colours of speed on a ridden line, from slow to fast. Each is lighter than the one before,
 * so the order can be seen without telling colours apart.
 */
object SpeedRamp {
    val COLORS = intArrayOf(0x4B39E0, 0xA231C6, 0xE64A7C, 0xFA9440, 0xFFE04D)

    internal val GLSL: String = buildString {
        val last = COLORS.size - 1
        append("vec3 speedColor(float s) {\n  float k = s * $last.0;\n")
        val stops = COLORS.map { rgb -> Palette.linear(rgb).joinToString(prefix = "vec3(", postfix = ")") { "%.4f".format(java.util.Locale.ROOT, it) } }
        append("  vec3 c = ${stops[0]};\n")
        for (i in 1..last) append("  c = mix(c, ${stops[i]}, clamp(k - ${i - 1}.0, 0.0, 1.0));\n")
        append("  return c;\n}")
    }
}

/** Colours of the land. */
object Palette {
    /** For each kind of [Cover]: red, green, blue (linear) and how rough its pattern is. */
    val covers: FloatArray = listOf(
        0x747A50 to 0.55f, // land
        0x5F7440 to 0.40f, // grass
        0x41542C to 0.90f, // wood
        0x828248 to 0.50f, // farmland
        0xC9B68C to 0.25f, // sand
        0x868077 to 0.60f, // rock
        0xE8EEF3 to 0.10f, // ice
        0x606E48 to 0.70f, // wetland
        0x8A847B to 0.30f, // built-up
        0x1D4152 to 0.00f, // water
        0x52843A to 0.15f, // pitch
        0x9C958B to 0.20f, // plaza
        0x7E8082 to 0.20f, // apron
        0x6F7446 to 0.75f, // scrub
        0x9C6246 to 0.15f, // court
        0x807A71 to 0.35f, // yard
    ).flatMap { (rgb, rough) -> linear(rgb).toList() + rough }.toFloatArray()

    /** Bare land where little rain falls. */
    val dryLand: FloatArray = linear(0xB0976B)

    fun linear(rgb: Int): FloatArray = FloatArray(3) { ((rgb shr (16 - 8 * it) and 0xFF) / 255f).toDouble().pow(2.2).toFloat() }

    /** The big dry regions of the earth: middle, reach in degrees, how dry. */
    private val DRY = listOf(
        doubleArrayOf(23.0, 5.0, 9.0, 26.0, 1.0), doubleArrayOf(24.0, 45.0, 9.0, 13.0, 1.0), doubleArrayOf(26.8, 71.0, 4.5, 5.0, .85),
        doubleArrayOf(31.0, 62.0, 6.0, 9.0, .8), doubleArrayOf(41.0, 95.0, 6.0, 16.0, .85), doubleArrayOf(42.0, 62.0, 6.0, 9.0, .7),
        doubleArrayOf(-25.0, 131.0, 7.0, 13.0, .9), doubleArrayOf(34.0, -112.0, 6.0, 8.0, .75), doubleArrayOf(-23.0, 17.0, 7.0, 5.0, .8),
        doubleArrayOf(-24.0, -69.0, 8.0, 3.0, .9), doubleArrayOf(18.0, 76.0, 6.0, 4.5, .38), doubleArrayOf(39.0, -3.0, 3.0, 4.0, .4),
    )

    /** 0: green land, 1: desert. */
    fun dryness(lat: Double, lng: Double): Float = DRY.maxOf { (la, ln, ra, rn, dry) ->
        val a = abs(lat - la) / ra
        val b = abs(lng - ln) / rn
        dry * exp(-(a * a + b * b).pow(1.4) * 0.9)
    }.toFloat()
}
