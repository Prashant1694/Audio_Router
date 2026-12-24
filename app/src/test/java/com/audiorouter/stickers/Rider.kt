package com.audiorouter.stickers

import android.graphics.Color
import android.graphics.Path

internal enum class Eyes { OPEN, HAPPY, LAUGH, ASLEEP, HEARTS, SAD, ANGRY, WINK, STARS, ASIDE, WIDE }

internal enum class Mouth { SMILE, OPEN, SAD, FLAT, O, NONE }

/** The rider's head from the front: a round helmet, the feelings behind its visor. About 240 wide, 236 high, around 0, 0. */
internal fun Pen.helmet(eyes: Eyes, mouth: Mouth = Mouth.SMILE, blush: Boolean = true) {
    val shell = Path().apply {
        moveTo(0f, -120f)
        cubicTo(66f, -120f, 116f, -76f, 118f, -8f)
        cubicTo(119f, 32f, 110f, 64f, 92f, 86f)
        cubicTo(74f, 106f, 46f, 114f, 0f, 114f)
        cubicTo(-46f, 114f, -74f, 106f, -92f, 86f)
        cubicTo(-110f, 64f, -119f, 32f, -118f, -8f)
        cubicTo(-116f, -76f, -66f, -120f, 0f, -120f)
        close()
    }
    shape(glow(-42f, -78f, 230f, Ink.SHELL_LIGHT, Ink.SHELL, Ink.SHELL_DARK), shell)
    inside(shell) {
        // The stripe over the top, and the shade along the bottom.
        shape(Ink.LINE) {
            moveTo(-25f, -130f); lineTo(25f, -130f); cubicTo(28f, -96f, 32f, -70f, 34f, -36f); lineTo(-34f, -36f); cubicTo(-32f, -70f, -28f, -96f, -25f, -130f); close()
        }
        shape(Ink.CREAM) {
            moveTo(-18f, -130f); lineTo(18f, -130f); cubicTo(21f, -96f, 25f, -70f, 27f, -36f); lineTo(-27f, -36f); cubicTo(-25f, -70f, -21f, -96f, -18f, -130f); close()
        }
        shape(down(70f, 118f, Ink.SHELL_DARK.faint(0f), 0x66A01E1E), Path().apply { addRect(-130f, 60f, 130f, 120f, Path.Direction.CW) })
        shape(Color.WHITE.faint(0.42f)) {
            moveTo(-86f, -62f); cubicTo(-74f, -88f, -56f, -102f, -38f, -108f); cubicTo(-34f, -102f, -34f, -98f, -38f, -94f); cubicTo(-54f, -86f, -66f, -74f, -76f, -56f); cubicTo(-80f, -52f, -88f, -56f, -86f, -62f); close()
        }
    }
    line(Ink.LINE, 7f, shell)
    // Where the visor turns.
    for (side in listOf(-1f, 1f)) {
        oval(Ink.LINE, side * 113f, 2f, 16f)
        oval(0xFF8D96C4.toInt(), side * 113f, 2f, 9f)
    }
    val visor = Path().apply {
        moveTo(0f, -48f)
        cubicTo(52f, -48f, 92f, -40f, 100f, -22f)
        cubicTo(108f, 4f, 102f, 34f, 84f, 46f)
        cubicTo(62f, 58f, 30f, 60f, 0f, 60f)
        cubicTo(-30f, 60f, -62f, 58f, -84f, 46f)
        cubicTo(-102f, 34f, -108f, 4f, -100f, -22f)
        cubicTo(-92f, -40f, -52f, -48f, 0f, -48f)
        close()
    }
    line(Ink.LINE, 15f, visor)
    shape(down(-48f, 60f, Ink.VISOR, Ink.VISOR, Ink.VISOR_LIGHT), visor)
    inside(visor) {
        if (blush) {
            oval(Ink.PINK.faint(0.6f), -70f, 34f, 17f, 10f)
            oval(Ink.PINK.faint(0.6f), 70f, 34f, 17f, 10f)
        }
        eyes(eyes)
        // Light on the glass.
        shape(Color.WHITE.faint(0.13f)) { moveTo(-96f, -60f); lineTo(-44f, -60f); lineTo(-82f, 70f); lineTo(-134f, 70f); close() }
        shape(Color.WHITE.faint(0.1f)) { moveTo(-32f, -60f); lineTo(-18f, -60f); lineTo(-56f, 70f); lineTo(-70f, 70f); close() }
    }
    mouth(mouth)
}

private fun Pen.eyes(kind: Eyes) {
    val x = 40f
    when (kind) {
        Eyes.OPEN, Eyes.WIDE, Eyes.ASIDE -> for (s in listOf(-1f, 1f)) {
            val big = if (kind == Eyes.WIDE) 1.18f else 1f
            val look = if (kind == Eyes.ASIDE) 7f else 0f
            oval(Ink.EYE, s * x, 4f, 20f * big, 26f * big)
            oval(Ink.LINE, s * x + look, 7f, 11f, 15f)
            oval(Color.WHITE, s * x + look + 4f, 0f, 5f, 6f)
        }
        Eyes.HAPPY -> for (s in listOf(-1f, 1f)) arch(s * x, 12f, 20f, 24f)
        Eyes.ASLEEP -> for (s in listOf(-1f, 1f)) line(Ink.EYE, 9f) { moveTo(s * x - 20f, 6f); quadTo(s * x, 24f, s * x + 20f, 6f) }
        Eyes.LAUGH -> for (s in listOf(-1f, 1f)) line(Ink.EYE, 10f) { moveTo(s * (x + 17f), -12f); lineTo(s * (x - 15f), 5f); lineTo(s * (x + 17f), 20f) }
        Eyes.HEARTS -> for (s in listOf(-1f, 1f)) {
            shape(Ink.RED, heart(s * x, 7f, 25f))
            oval(Color.WHITE.faint(0.75f), s * x - 11f, -4f, 6f, 5f)
        }
        Eyes.STARS -> for (s in listOf(-1f, 1f)) {
            val star = star(s * x, 6f, 29f, 0.52f)
            shape(Ink.YELLOW, star)
            line(Ink.YELLOW, 5f, star)
        }
        Eyes.WINK -> {
            oval(Ink.EYE, -x, 4f, 20f, 26f)
            oval(Ink.LINE, -x, 7f, 11f, 15f)
            oval(Color.WHITE, -x + 4f, 0f, 5f, 6f)
            arch(x, 12f, 20f, 22f)
        }
        Eyes.SAD, Eyes.ANGRY -> for (s in listOf(-1f, 1f)) {
            oval(Ink.EYE, s * x, 6f, 20f, 25f)
            oval(Ink.LINE, s * x, 11f, 11f, 14f)
            oval(Color.WHITE, s * x + 4f, 5f, 5f, 5f)
            // The lid slants outwards when sad, inwards when cross.
            val outer = if (kind == Eyes.SAD) 2f else -26f
            val inner = if (kind == Eyes.SAD) -26f else 0f
            shape(Ink.VISOR) { moveTo(s * (x - 27f), -44f); lineTo(s * (x + 27f), -44f); lineTo(s * (x + 27f), outer); lineTo(s * (x - 27f), inner); close() }
            line(if (kind == Eyes.SAD) Ink.EYE else 0xFFFF6B5E.toInt(), 6f) { moveTo(s * (x - 22f), inner + 1f); lineTo(s * (x + 22f), outer - 1f) }
        }
    }
}

private fun Pen.arch(x: Float, y: Float, w: Float, h: Float) = line(Ink.EYE, 10f) { moveTo(x - w, y); cubicTo(x - w * 0.8f, y - h * 1.3f, x + w * 0.8f, y - h * 1.3f, x + w, y) }

/** Painted on the chin of the helmet. */
private fun Pen.mouth(kind: Mouth) {
    when (kind) {
        Mouth.SMILE -> line(Ink.LINE, 7f) { moveTo(-20f, 80f); quadTo(0f, 98f, 20f, 80f) }
        Mouth.SAD -> line(Ink.LINE, 7f) { moveTo(-18f, 94f); quadTo(0f, 76f, 18f, 94f) }
        Mouth.FLAT -> line(Ink.LINE, 7f) { moveTo(-16f, 88f); lineTo(16f, 88f) }
        Mouth.O -> { oval(Ink.LINE, 0f, 88f, 11f, 13f); oval(0xFF8E1F2E.toInt(), 0f, 91f, 6f, 7f) }
        Mouth.OPEN -> {
            val open = Path().apply { moveTo(-27f, 76f); quadTo(0f, 80f, 27f, 76f); cubicTo(26f, 108f, -26f, 108f, -27f, 76f); close() }
            shape(0xFF5B1226.toInt(), open)
            inside(open) { oval(0xFFFF6F7D.toInt(), 0f, 106f, 17f, 11f) }
            line(Ink.LINE, 6f, open)
        }
        Mouth.NONE -> Unit
    }
}

internal enum class Hand { WAVE, THUMB, FIST, POINT, PRAY }

/** A gloved hand, about 90 high; the wrist is at the bottom, 0, 40. */
internal fun Pen.hand(kind: Hand) {
    fun finger(x: Float, y: Float, length: Float, width: Float, turn: Float) = at(x, y, turn = turn) {
        box(Ink.LINE, -width / 2 - 4f, -length - 4f, width / 2 + 4f, 8f, width / 2 + 4f)
        box(Ink.GLOVE, -width / 2, -length, width / 2, 8f, width / 2)
    }
    fun cuff() {
        box(Ink.LINE, -29f, 26f, 29f, 56f, 13f)
        box(Ink.SHELL, -25f, 30f, 25f, 52f, 10f)
    }
    when (kind) {
        Hand.WAVE -> {
            cuff()
            finger(-22f, 8f, 26f, 17f, -62f)
            finger(-17f, -14f, 38f, 16f, -16f)
            finger(-1f, -20f, 42f, 16f, -3f)
            finger(15f, -16f, 38f, 16f, 11f)
            finger(25f, -4f, 29f, 15f, 27f)
            oval(Ink.LINE, 2f, 8f, 34f, 34f)
            oval(Ink.GLOVE, 2f, 8f, 30f, 30f)
            // (the fingers grow out of the palm)
            box(Ink.GLOVE, -22f, -16f, 26f, 6f, 11f)
            oval(Ink.GLOVE_LIGHT, 3f, 12f, 17f, 15f)
        }
        Hand.THUMB -> {
            cuff()
            finger(-10f, -14f, 34f, 21f, -8f)
            box(Ink.LINE, -34f, -20f, 38f, 36f, 21f)
            box(Ink.GLOVE, -30f, -16f, 34f, 32f, 17f)
            for (i in 0..2) line(Ink.LINE, 4.5f) { moveTo(8f, -4f + i * 12f); lineTo(30f, -4f + i * 12f) }
            oval(Ink.GLOVE_LIGHT, -12f, 6f, 9f, 11f)
        }
        Hand.FIST -> {
            cuff()
            box(Ink.LINE, -34f, -22f, 34f, 36f, 23f)
            box(Ink.GLOVE, -30f, -18f, 30f, 32f, 19f)
            for (i in -1..1) line(Ink.LINE, 4.5f) { moveTo(i * 14f, -14f); lineTo(i * 14f, 4f) }
        }
        Hand.POINT -> {
            cuff()
            finger(-6f, -14f, 44f, 18f, -4f)
            box(Ink.LINE, -34f, -20f, 34f, 36f, 21f)
            box(Ink.GLOVE, -30f, -16f, 30f, 32f, 17f)
            for (i in 0..1) line(Ink.LINE, 4.5f) { moveTo(9f + i * 11f, -11f); lineTo(9f + i * 11f, 4f) }
        }
        Hand.PRAY -> {
            for (s in listOf(-1f, 1f)) at(0f, 0f, mirrored = s < 0) {
                shape(Ink.LINE) { moveTo(-2f, 60f); lineTo(-2f, -64f); cubicTo(12f, -66f, 18f, -52f, 20f, -30f); lineTo(34f, 30f); lineTo(40f, 58f); close() }
                shape(0xFF7F8CD0.toInt()) { moveTo(2f, 54f); lineTo(2f, -58f); cubicTo(10f, -58f, 13f, -48f, 15f, -28f); lineTo(29f, 30f); lineTo(34f, 54f); close() }
                line(Ink.GLOVE, 4f) { moveTo(12f, 26f); cubicTo(10f, 4f, 8f, -10f, 8f, -34f) }
                shape(Ink.LINE) { moveTo(0f, 44f); lineTo(38f, 40f); lineTo(46f, 74f); lineTo(0f, 80f); close() }
                shape(Ink.SHELL) { moveTo(2f, 49f); lineTo(35f, 45f); lineTo(41f, 71f); lineTo(2f, 76f); close() }
            }
        }
    }
}

/** Shoulders and chest in a riding jacket, the collar at 0, 0. */
internal fun Pen.jacket(bottom: Float = 130f) {
    val body = Path().apply {
        moveTo(-46f, -6f)
        cubicTo(-90f, 6f, -120f, 26f, -128f, 66f)
        lineTo(-134f, bottom - 18f)
        quadTo(-134f, bottom, -114f, bottom)
        lineTo(114f, bottom)
        quadTo(134f, bottom, 134f, bottom - 18f)
        lineTo(128f, 66f)
        cubicTo(120f, 26f, 90f, 6f, 46f, -6f)
        close()
    }
    shape(down(0f, bottom, Ink.JACKET, Ink.JACKET_DARK), body)
    inside(body) {
        for (s in listOf(-1f, 1f)) shape(Ink.SHELL) { moveTo(s * 140f, 10f); lineTo(s * 62f, 10f); quadTo(s * 104f, 30f, s * 108f, 74f); lineTo(s * 140f, 74f); close() }
        shape(Ink.CREAM) { addRect(-140f, 92f, 140f, 104f, Path.Direction.CW) }
        line(Ink.LINE, 5f) { moveTo(0f, 0f); lineTo(0f, bottom) }
    }
    line(Ink.LINE, 7f, body)
    shape(Ink.LINE) { moveTo(-56f, 4f); lineTo(-44f, -26f); lineTo(44f, -26f); lineTo(56f, 4f); quadTo(0f, 26f, -56f, 4f); close() }
    shape(Ink.JACKET_DARK) { moveTo(-48f, 1f); lineTo(-40f, -20f); lineTo(40f, -20f); lineTo(48f, 1f); quadTo(0f, 19f, -48f, 1f); close() }
}

/** An arm from [x0], [y0] to a hand at [x1], [y1], bending by way of [bx], [by]. */
internal fun Pen.arm(x0: Float, y0: Float, bx: Float, by: Float, x1: Float, y1: Float, width: Float = 50f) {
    val way = Path().apply { moveTo(x0, y0); quadTo(bx, by, x1, y1) }
    line(Ink.LINE, width + 8f, way)
    line(Ink.JACKET, width, way)
}
