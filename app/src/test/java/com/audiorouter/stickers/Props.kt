package com.audiorouter.stickers

import android.graphics.Color
import android.graphics.Path
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** 0 → 1 → 0 → -1 → 0 as [t] goes from 0 to 1. */
internal fun wave(t: Float): Float = sin(t * 2 * PI).toFloat()

/** A cute motorcycle from its right side, riding to the right, its wheels on y = 124. [t]: where the wheels are in a turn. */
internal fun Pen.bike(t: Float) {
    fun wheel(x: Float) {
        oval(Ink.LINE, x, 70f, 54f)
        oval(0xFF4A5388.toInt(), x, 70f, 47f)
        oval(Ink.LINE, x, 70f, 37f)
        oval(0xFFC9D1F2.toInt(), x, 70f, 31f)
        at(x, 70f, turn = t * 120f) {
            for (i in 0 until 3) at(0f, 0f, turn = i * 120f) { box(Ink.LINE, -5f, -33f, 5f, 0f, 3f) }
        }
        oval(Ink.LINE, x, 70f, 10f)
        oval(0xFFFFD9A8.toInt(), x, 70f, 5f)
    }
    // Exhaust, swing arm, fork.
    line(Ink.LINE, 26f) { moveTo(-10f, 56f); lineTo(-128f, 48f) }
    line(0xFFB8C0E0.toInt(), 17f) { moveTo(-10f, 56f); lineTo(-128f, 48f) }
    wheel(-118f)
    wheel(124f)
    line(Ink.LINE, 19f) { moveTo(124f, 70f); lineTo(84f, -46f) }
    line(0xFFB8C0E0.toInt(), 10f) { moveTo(124f, 70f); lineTo(84f, -46f) }
    line(Ink.LINE, 18f) { moveTo(-118f, 70f); lineTo(-20f, 44f) }
    // The engine.
    box(Ink.LINE, -44f, 0f, 58f, 80f, 20f)
    box(0xFF8D96C4.toInt(), -38f, 6f, 52f, 74f, 15f)
    for (i in 0..2) line(Ink.LINE, 5f) { moveTo(-24f, 22f + i * 14f); lineTo(36f, 22f + i * 14f) }
    // Mudguards.
    line(Ink.LINE, 24f) { addArc(-118f - 62f, 8f, -118f + 62f, 132f, 215f, 88f) }
    line(Ink.SHELL_DARK, 14f) { addArc(-118f - 62f, 8f, -118f + 62f, 132f, 215f, 88f) }
    line(Ink.LINE, 22f) { addArc(124f - 61f, 9f, 124f + 61f, 131f, 236f, 74f) }
    line(Ink.SHELL_DARK, 12f) { addArc(124f - 61f, 9f, 124f + 61f, 131f, 236f, 74f) }
    // The seat with its tail, and the tank.
    val seat = Path().apply { moveTo(-158f, -34f); cubicTo(-120f, -14f, -90f, -12f, -14f, -14f); lineTo(-10f, 14f); lineTo(-96f, 14f); cubicTo(-130f, 8f, -152f, -8f, -158f, -34f); close() }
    line(Ink.LINE, 12f, seat)
    shape(Ink.JACKET_DARK, seat)
    val tank = Path().apply { moveTo(-20f, 16f); cubicTo(-30f, -30f, 2f, -46f, 44f, -42f); cubicTo(74f, -38f, 88f, -20f, 84f, -2f); cubicTo(70f, 14f, 30f, 20f, -20f, 16f); close() }
    line(Ink.LINE, 12f, tank)
    shape(down(-46f, 18f, Ink.SHELL_LIGHT, Ink.SHELL, Ink.SHELL_DARK), tank)
    inside(tank) {
        shape(Ink.CREAM) { moveTo(-40f, 4f); cubicTo(0f, -10f, 50f, -14f, 100f, -10f); lineTo(100f, 2f); cubicTo(50f, -2f, 0f, 2f, -40f, 16f); close() }
    }
    // The headlight and the handlebar.
    oval(Ink.LINE, 104f, -40f, 25f, 25f)
    oval(Ink.YELLOW, 107f, -40f, 17f, 18f)
    oval(Color.WHITE.faint(0.8f), 111f, -46f, 6f, 6f)
    line(Ink.LINE, 13f) { moveTo(84f, -46f); lineTo(62f, -74f) }
}

/** The rider on the [bike]: the body from the side, the big head facing you. */
internal fun Pen.ridingIt(t: Float, eyes: Eyes = Eyes.HAPPY, mouth: Mouth = Mouth.OPEN) {
    bike(t)
    // The leg.
    line(Ink.LINE, 52f) { moveTo(-62f, -28f); lineTo(6f, 10f); lineTo(-8f, 62f) }
    line(Ink.JACKET_DARK, 42f) { moveTo(-62f, -28f); lineTo(6f, 10f); lineTo(-8f, 62f) }
    box(Ink.LINE, -34f, 56f, 34f, 92f, 14f)
    box(Ink.GLOVE_LIGHT, -28f, 62f, 28f, 80f, 8f)
    // The body leans a little into the wind.
    val body = Path().apply { moveTo(-96f, -16f); cubicTo(-106f, -76f, -84f, -120f, -40f, -132f); cubicTo(2f, -138f, 20f, -112f, 8f, -74f); cubicTo(2f, -48f, -8f, -30f, -16f, -14f); close() }
    line(Ink.LINE, 14f, body)
    shape(down(-134f, -14f, Ink.JACKET, Ink.JACKET_DARK), body)
    inside(body) { box(Ink.CREAM, -120f, -56f, 40f, -44f, 0f) }
    line(Ink.LINE, 45f) { moveTo(-24f, -100f); quadTo(2f, -44f, 56f, -70f) }
    line(Ink.JACKET, 35f) { moveTo(-24f, -100f); quadTo(2f, -44f, 56f, -70f) }
    line(Ink.SHELL, 35f) { moveTo(-24f, -100f); quadTo(-20f, -92f, -16f, -86f) }
    oval(Ink.LINE, 64f, -74f, 24f, 22f)
    oval(Ink.GLOVE, 64f, -74f, 19f, 17f)
    at(-14f, -206f + 2.5f * wave(t), 1f, 7f + 1.5f * wave(t + 0.25f)) { helmet(eyes, mouth) }
}

/** Lines of wind, passing to the left. */
internal fun Pen.wind(t: Float, x: Float, y: Float, length: Float, color: Int = Ink.BLUE) {
    val at = x - (t * 60f)
    line(color.faint(0.9f), 11f) { moveTo(at, y); lineTo(at - length, y) }
}

internal fun Pen.pin(x: Float, y: Float, s: Float, color: Int = Ink.RED, inner: Pen.() -> Unit = { oval(Color.WHITE, 0f, -78f, 24f) }) = at(x, y, s) {
    val p = Path().apply { moveTo(0f, 0f); cubicTo(-16f, -30f, -60f, -50f, -60f, -86f); cubicTo(-60f, -122f, -32f, -146f, 0f, -146f); cubicTo(32f, -146f, 60f, -122f, 60f, -86f); cubicTo(60f, -50f, 16f, -30f, 0f, 0f); close() }
    line(Ink.LINE, 14f, p)
    shape(glow(-20f, -112f, 120f, mix(color, Color.WHITE, 0.35f), color, mix(color, Color.BLACK, 0.2f)), p)
    inner()
}

/** A glass of tea, steaming. */
internal fun Pen.tea(t: Float) {
    val glass = Path().apply { moveTo(-44f, -50f); lineTo(44f, -50f); lineTo(32f, 58f); quadTo(30f, 66f, 22f, 66f); lineTo(-22f, 66f); quadTo(-30f, 66f, -32f, 58f); close() }
    line(Ink.LINE, 13f, glass)
    shape(0xFFE8F1FF.toInt(), glass)
    inside(glass) {
        shape(down(-30f, 66f, 0xFFD9924E.toInt(), 0xFFA85C24.toInt()), Path().apply { addRect(-60f, -30f, 60f, 70f, Path.Direction.CW) })
        oval(0xFFEDB57A.toInt(), 0f, -30f, 44f, 8f)
        for (i in -1..1) line(Color.WHITE.faint(0.35f), 7f) { moveTo(i * 20f, -14f); lineTo(i * 16f, 60f) }
    }
    for (i in -1..1) {
        val sway = 7f * sin((t + i * 0.3f) * 2 * PI).toFloat()
        line(0xFF9FB0DA.toInt(), 9f) { moveTo(i * 22f, -72f); cubicTo(i * 22f + 12f + sway, -88f, i * 22f - 12f + sway, -100f, i * 22f + sway, -118f + 8f * abs(i)) }
    }
}

internal fun Pen.fuelPump() {
    box(Ink.LINE, -66f, 86f, 66f, 112f, 10f)
    box(0xFF8D96C4.toInt(), -59f, 92f, 59f, 105f, 5f)
    line(Ink.LINE, 17f) { moveTo(50f, 40f); cubicTo(104f, 40f, 66f, -60f, 92f, -60f); }
    line(0xFF55619F.toInt(), 8f) { moveTo(50f, 40f); cubicTo(104f, 40f, 66f, -60f, 92f, -60f); }
    box(Ink.LINE, 76f, -92f, 106f, -44f, 9f)
    box(Ink.SHELL, 82f, -86f, 100f, -50f, 5f)
    box(Ink.LINE, -56f, -104f, 56f, 94f, 20f)
    box(down(-98f, 88f, 0xFF45D493.toInt(), Ink.GREEN, 0xFF129A5C.toInt()), -49f, -97f, 49f, 87f, 14f)
    box(Ink.LINE, -38f, -82f, 38f, -26f, 9f)
    box(0xFFDDF3FF.toInt(), -31f, -75f, 31f, -33f, 5f)
    // A drop on the front.
    shape(Color.WHITE) { moveTo(0f, -8f); cubicTo(16f, 16f, 25f, 26f, 25f, 40f); cubicTo(25f, 56f, 13f, 66f, 0f, 66f); cubicTo(-13f, 66f, -25f, 56f, -25f, 40f); cubicTo(-25f, 26f, -16f, 16f, 0f, -8f); close() }
    line(Ink.LINE, 6f) { moveTo(-20f, -54f); lineTo(20f, -54f) }
}

/** A tyre that has met a nail. */
internal fun Pen.flatTyre(t: Float) {
    val tyre = Path().apply { moveTo(-88f, 0f); cubicTo(-88f, -50f, -50f, -88f, 0f, -88f); cubicTo(50f, -88f, 88f, -50f, 88f, 0f); cubicTo(92f, 40f, 108f, 74f, 66f, 78f); lineTo(-66f, 78f); cubicTo(-108f, 74f, -92f, 40f, -88f, 0f); close() }
    shape(Ink.LINE, tyre)
    line(0xFF4A5388.toInt(), 9f) { addArc(-70f, -70f, 70f, 70f, 160f, 220f) }
    oval(0xFF4A5388.toInt(), 0f, 2f, 52f)
    oval(0xFFC9D1F2.toInt(), 0f, 2f, 43f)
    for (i in 0 until 5) at(0f, 2f, turn = i * 72f) { box(Ink.LINE, -5f, -44f, 5f, 0f, 3f) }
    oval(Ink.LINE, 0f, 2f, 14f)
    oval(0xFFFFD9A8.toInt(), 0f, 2f, 7f)
    // Pfff.
    for (i in 0 until 3) {
        val p = (t + i / 3f) % 1f
        oval(0xFFB9C4E8.toInt().faint(1f - p * 0.55f), 98f + p * 56f, 52f - p * 26f, 9f + 11f * p)
    }
    at(82f, 62f, turn = -52f) {
        box(Ink.LINE, -6f, -46f, 6f, 6f, 3f)
        box(Ink.LINE, -17f, -56f, 17f, -42f, 5f)
        box(0xFFDDE3F6.toInt(), -12f, -52f, 12f, -46f, 2f)
        box(0xFFDDE3F6.toInt(), -2f, -42f, 2f, 0f, 1f)
    }
}

internal fun Pen.cloud(color: Int = 0xFFB9C7EE.toInt(), light: Int = 0xFFE9EFFF.toInt()) {
    val p = Path().apply {
        moveTo(-84f, 34f)
        cubicTo(-122f, 32f, -122f, -22f, -84f, -20f)
        cubicTo(-80f, -62f, -28f, -76f, -6f, -44f)
        cubicTo(16f, -76f, 72f, -60f, 72f, -18f)
        cubicTo(112f, -20f, 116f, 32f, 76f, 34f)
        close()
    }
    line(Ink.LINE, 14f, p)
    shape(down(-66f, 36f, light, color), p)
}

internal fun Pen.drop(x: Float, y: Float, s: Float, color: Int = Ink.BLUE) = at(x, y, s) {
    val p = Path().apply { moveTo(0f, -20f); cubicTo(7f, -8f, 12f, -2f, 12f, 6f); cubicTo(12f, 14f, 6f, 18f, 0f, 18f); cubicTo(-6f, 18f, -12f, 14f, -12f, 6f); cubicTo(-12f, -2f, -7f, -8f, 0f, -20f); close() }
    line(Ink.LINE, 8f, p)
    shape(color, p)
    oval(Color.WHITE.faint(0.8f), -4f, 5f, 3f, 5f)
}

internal fun Pen.moon() {
    val p = Path().apply { moveTo(14f, -62f); cubicTo(-34f, -52f, -62f, -8f, -44f, 34f); cubicTo(-28f, 70f, 22f, 78f, 52f, 46f); cubicTo(8f, 50f, -24f, -8f, 14f, -62f); close() }
    line(Ink.LINE, 13f, p)
    shape(down(-62f, 70f, 0xFFFFE79A.toInt(), Ink.YELLOW), p)
}

internal fun Pen.sun(t: Float) {
    at(0f, 0f, turn = t * 30f) {
        for (i in 0 until 12) at(0f, 0f, turn = i * 30f) {
            shape(Ink.LINE) { moveTo(-26f, -146f); lineTo(0f, -206f); lineTo(26f, -146f); close() }
            shape(Ink.YELLOW) { moveTo(-16f, -150f); lineTo(0f, -188f); lineTo(16f, -150f); close() }
        }
    }
    oval(Ink.LINE, 0f, 0f, 160f)
    oval(0xFFFFB42E.toInt(), 0f, 0f, 153f)
    oval(Ink.YELLOW, 0f, 0f, 136f)
}

internal fun Pen.shield() {
    val p = Path().apply { moveTo(0f, -76f); cubicTo(26f, -58f, 48f, -52f, 68f, -52f); cubicTo(70f, 8f, 50f, 54f, 0f, 80f); cubicTo(-50f, 54f, -70f, 8f, -68f, -52f); cubicTo(-48f, -52f, -26f, -58f, 0f, -76f); close() }
    line(Ink.LINE, 14f, p)
    shape(down(-76f, 80f, 0xFF4BE0A0.toInt(), Ink.GREEN, 0xFF14905A.toInt()), p)
    line(Color.WHITE, 17f) { moveTo(-28f, 2f); lineTo(-7f, 24f); lineTo(32f, -22f) }
}

/** [lit]: 0 red, 1 yellow, 2 green. */
internal fun Pen.trafficLight(lit: Int) {
    box(Ink.LINE, -10f, 90f, 10f, 190f, 3f)
    box(Ink.LINE, -46f, -100f, 46f, 104f, 24f)
    box(0xFF4A5388.toInt(), -39f, -93f, 39f, 97f, 18f)
    val colors = listOf(Ink.RED, Ink.YELLOW, Ink.GREEN)
    colors.forEachIndexed { i, color ->
        val y = -58f + i * 60f
        if (i == lit) oval(color.faint(0.4f), 0f, y, 36f)
        oval(Ink.LINE, 0f, y, 27f)
        oval(if (i == lit) color else mix(color, Ink.LINE, 0.72f), 0f, y, 22f)
        if (i == lit) oval(Color.WHITE.faint(0.7f), -7f, y - 8f, 6f, 5f)
    }
}

/** A phone that rings. */
internal fun Pen.phone() {
    box(Ink.LINE, -52f, -92f, 52f, 92f, 22f)
    box(down(-84f, 84f, 0xFF4BE0A0.toInt(), Ink.GREEN, 0xFF14905A.toInt()), -43f, -83f, 43f, 83f, 14f)
    box(Ink.LINE, -14f, -77f, 14f, -69f, 4f)
    at(-34f, -40f, 2.85f) {
        // The receiver, as on every phone's call button (24 units wide).
        shape(Color.WHITE) {
            moveTo(6.62f, 10.79f); rCubicTo(1.44f, 2.83f, 3.76f, 5.14f, 6.59f, 6.59f); rLineTo(2.2f, -2.2f); rCubicTo(0.27f, -0.27f, 0.67f, -0.36f, 1.02f, -0.24f)
            rCubicTo(1.12f, 0.37f, 2.33f, 0.57f, 3.57f, 0.57f); rCubicTo(0.55f, 0f, 1f, 0.45f, 1f, 1f); lineTo(21f, 20f); rCubicTo(0f, 0.55f, -0.45f, 1f, -1f, 1f)
            rCubicTo(-9.39f, 0f, -17f, -7.61f, -17f, -17f); rCubicTo(0f, -0.55f, 0.45f, -1f, 1f, -1f); rLineTo(3.5f, 0f); rCubicTo(0.55f, 0f, 1f, 0.45f, 1f, 1f)
            rCubicTo(0f, 1.25f, 0.2f, 2.45f, 0.57f, 3.57f); rCubicTo(0.11f, 0.35f, 0.03f, 0.74f, -0.25f, 1.02f); close()
        }
    }
}

internal fun Pen.stopwatch(t: Float) {
    box(Ink.LINE, -14f, -104f, 14f, -72f, 6f)
    box(0xFF8D96C4.toInt(), -8f, -98f, 8f, -78f, 3f)
    at(0f, 0f, turn = 42f) { box(Ink.LINE, -9f, -92f, 9f, -70f, 5f) }
    oval(Ink.LINE, 0f, 0f, 78f)
    oval(Ink.SHELL, 0f, 0f, 71f)
    oval(Ink.LINE, 0f, 0f, 59f)
    oval(Color.WHITE, 0f, 0f, 54f)
    for (i in 0 until 12) at(0f, 0f, turn = i * 30f) { box(0xFF8D96C4.toInt(), -2.5f, -49f, 2.5f, if (i % 3 == 0) -37f else -43f, 2f) }
    at(0f, 0f, turn = t * 360f) { box(Ink.LINE, -4f, -40f, 4f, 6f, 4f) }
    at(0f, 0f, turn = 60f) { box(Ink.SHELL_DARK, -4f, -28f, 4f, 4f, 4f) }
    oval(Ink.LINE, 0f, 0f, 8f)
}

/** A chequered flag on a stick held at 0, 0. */
internal fun Pen.flag(t: Float) {
    box(Ink.LINE, -8f, -210f, 8f, 26f, 6f)
    box(0xFFC9D1F2.toInt(), -3f, -205f, 3f, 20f, 3f)
    val w = 118f
    val h = 88f
    fun y(x: Float) = 9f * sin((x / w * 1.1f - t) * 2 * PI).toFloat() * (x / w)
    val edge = Path().apply {
        moveTo(6f, -202f)
        for (i in 1..12) { val x = w * i / 12; lineTo(6f + x, -202f + y(x)) }
        for (i in 12 downTo 0) { val x = w * i / 12; lineTo(6f + x, -202f + h + y(x)) }
        close()
    }
    line(Ink.LINE, 13f, edge)
    shape(Color.WHITE, edge)
    inside(edge) {
        for (row in 0 until 4) for (column in 0 until 6) if ((row + column) % 2 == 0) {
            val a = w * column / 6
            val b = w * (column + 1) / 6
            shape(Ink.LINE) {
                moveTo(6f + a, -202f + h * row / 4 + y(a)); lineTo(6f + b, -202f + h * row / 4 + y(b))
                lineTo(6f + b, -202f + h * (row + 1) / 4 + y(b)); lineTo(6f + a, -202f + h * (row + 1) / 4 + y(a)); close()
            }
        }
    }
}

internal fun Pen.confetti(t: Float, seed: Int, x0: Float, y0: Float, x1: Float, y1: Float, count: Int) {
    val random = java.util.Random(seed.toLong())
    val colors = listOf(Ink.YELLOW, Ink.BLUE, Ink.PINK, Ink.GREEN, Ink.VIOLET, Ink.SHELL)
    for (i in 0 until count) {
        val x = x0 + random.nextFloat() * (x1 - x0)
        val y = y0 + ((random.nextFloat() + t) % 1f) * (y1 - y0)
        val turn = random.nextFloat() * 360f + 360f * t * (if (i % 2 == 0) 1 else -1)
        at(x, y, turn = turn) { box(colors[i % colors.size], -8f, -5f, 8f, 5f, 3f) }
    }
}

/** A floating "z", heart or note. */
internal fun Pen.zed(x: Float, y: Float, s: Float, color: Int, alpha: Float) = at(x, y, s, -8f) {
    line(Ink.LINE.faint(alpha), 23f) { moveTo(-16f, -18f); lineTo(16f, -18f); lineTo(-16f, 18f); lineTo(16f, 18f) }
    line(color.faint(alpha), 11f) { moveTo(-16f, -18f); lineTo(16f, -18f); lineTo(-16f, 18f); lineTo(16f, 18f) }
}

internal fun Pen.loveHeart(x: Float, y: Float, s: Float, turn: Float = 0f) = at(x, y, s, turn) {
    val p = heart(0f, 0f, 40f)
    line(Ink.LINE, 12f, p)
    shape(glow(-16f, -18f, 80f, 0xFFFF8CA4.toInt(), Ink.RED, 0xFFD4173B.toInt()), p)
    oval(Color.WHITE.faint(0.75f), -17f, -14f, 8f, 6f)
}

internal fun along(t: Float, a: Float, b: Float) = a + (b - a) * t

internal fun ring(t: Float, r: Float, from: Float = 0f): Pair<Float, Float> = (cos((t + from) * 2 * PI) * r).toFloat() to (sin((t + from) * 2 * PI) * r).toFloat()
