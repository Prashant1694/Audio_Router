package com.audiorouter.stickers

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Draws the app's own stickers. With -Pscreenshots=true it writes them to build/outputs/stickers;
 * from there they're copied to src/main/assets/stickers (and [OwnStickers.VERSION] is raised).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class OwnStickerArt {
    /** [frames]: how many pictures a moving one has; [draw] gets where in the round it is, from 0 to 1. */
    private class Drawn(val name: String, val frames: Int, val frameMs: Int, val draw: Pen.(Float) -> Unit)

    private fun still(name: String, draw: Pen.(Float) -> Unit) = Drawn(name, 1, 0, draw)

    private fun moving(name: String, frames: Int, frameMs: Int, draw: Pen.(Float) -> Unit) = Drawn(name, frames, frameMs, draw)

    private val all: List<Drawn> = listOf(
        moving("hello", 8, 80) { t ->
            at(272f, 372f) { jacket(118f) }
            arm(172f, 424f, 110f, 420f, 96f, 320f)
            at(94f, 262f) { at(0f, 50f, 1.24f, -10f + 15f * wave(t)) { at(0f, -40f) { hand(Hand.WAVE) } } }
            at(296f, 208f, 1.28f, 5f) { helmet(Eyes.HAPPY, Mouth.OPEN) }
            words("Hello!", 318f, 480f, 92f, Ink.VIOLET)
        },
        moving("way", 4, 80) { t ->
            wind(t, 118f, 200f, 44f)
            wind((t + 0.5f) % 1f, 104f, 262f, 32f)
            at(276f, 312f + 2f * wave(t), 0.88f) { ridingIt(t) }
            words("On my way", 262f, 484f, 80f, Ink.BLUE)
        },
        moving("reached", 8, 90) { t ->
            confetti(0f, 11, 20f, 20f, 330f, 330f, 13)
            at(220f, 372f) { jacket(118f) }
            arm(312f, 424f, 362f, 420f, 360f, 366f)
            at(358f, 316f, 1f, 5f) { flag(t) }
            at(360f, 332f, 1.12f, 4f) { hand(Hand.FIST) }
            at(190f, 222f, 1.24f, -5f) { helmet(Eyes.STARS, Mouth.OPEN) }
            words("Reached!", 236f, 482f, 86f, Ink.SHELL)
        },
        still("ok") {
            at(250f, 372f) { jacket(118f) }
            at(250f, 214f, 1.32f, -5f) { helmet(Eyes.WINK, Mouth.SMILE) }
            at(414f, 330f, 1.55f, 6f) { hand(Hand.THUMB) }
            words("OK!", 170f, 478f, 104f, Ink.GREEN)
        },
        moving("lol", 4, 90) { t ->
            for (s in listOf(-1f, 1f)) for (i in 0..1) {
                val p = (t + i * 0.5f) % 1f
                drop(256f + s * along(p, 176f, 226f), along(p, 236f, 330f) - 80f * p * (1 - p), 0.9f + 0.4f * p)
            }
            at(256f, 226f + 5f * wave(t), 1.5f, 4f * wave(t + 0.25f)) { helmet(Eyes.LAUGH, Mouth.OPEN) }
            words("Hahaha!", 262f, 480f, 92f, Ink.BLUE)
        },
        moving("love", 8, 90) { t ->
            val beat = 1f + 0.1f * wave(t)
            loveHeart(74f, 110f, 1f, -18f)
            loveHeart(436f, 84f + 5f * wave(t), 1.08f * beat, 16f)
            loveHeart(462f, 300f - 6f * wave(t + 0.2f), 0.72f * (2f - beat), 10f)
            at(238f, 236f, 1.4f, -4f) { helmet(Eyes.HEARTS, Mouth.OPEN) }
            words("Love it!", 256f, 478f, 92f, Ink.RED)
        },
        still("thanks") {
            at(256f, 346f, 1.08f) { jacket(134f) }
            at(256f, 180f, 1.2f) { helmet(Eyes.ASLEEP, Mouth.SMILE) }
            at(256f, 366f, 1.32f) { hand(Hand.PRAY) }
            words("Thank you", 256f, 492f, 72f, Ink.VIOLET)
        },
        still("sorry") {
            at(256f, 352f, 1.05f) { jacket(134f) }
            at(256f, 190f, 1.24f, 7f) { helmet(Eyes.SAD, Mouth.SAD, blush = false) }
            drop(200f, 240f, 1.25f)
            // Two fingers that don't know where to look.
            at(196f, 376f, 0.95f, 84f) { hand(Hand.POINT) }
            at(316f, 376f, 0.95f, -84f, mirrored = true) { hand(Hand.POINT) }
            words("Sorry!", 256f, 488f, 84f, Ink.BLUE)
        },
        moving("traffic", 2, 450) { t ->
            at(400f, 190f, 1.15f, 5f) { trafficLight(0) }
            at(206f, 238f, 1.36f, -4f) { helmet(Eyes.ANGRY, Mouth.SAD, blush = false) }
            for (i in 0..2) at(76f + i * 34f - 6f * t, 96f - i * 22f - 8f * t, turn = -42f + i * 22f) { box(Ink.LINE, -9f, -30f, 9f, 6f, 8f); box(Ink.RED, -4f, -25f, 4f, 1f, 4f) }
            words("Traffic!", 240f, 478f, 92f, Ink.RED)
        },
        moving("chai", 8, 100) { t ->
            at(236f, 372f) { jacket(118f) }
            at(226f, 210f, 1.28f, -6f) { helmet(Eyes.HAPPY, Mouth.SMILE) }
            at(408f, 316f, 1.3f, 5f) { tea(t) }
            at(408f, 366f, 1.15f) { hand(Hand.FIST) }
            words("Chai?", 180f, 482f, 100f, 0xFFC26A24.toInt())
        },
        still("fuel") {
            at(216f, 372f) { jacket(118f) }
            at(200f, 214f, 1.26f, -5f) { helmet(Eyes.ASIDE, Mouth.O) }
            at(372f, 272f, 1.24f, 3f) { fuelPump() }
            words("Fuel stop", 238f, 486f, 80f, Ink.GREEN)
        },
        moving("flat", 8, 80) { t ->
            at(180f, 200f, 1.3f, -7f) { helmet(Eyes.WIDE, Mouth.O, blush = false) }
            at(322f, 326f, 1.08f) { flatTyre(t) }
            words("Flat tyre!", 244f, 486f, 82f, Ink.SHELL)
        },
        moving("rain", 4, 110) { t ->
            for (i in 0 until 7) {
                val p = (t + i * 0.37f) % 1f
                drop(66f + i * 63f, along(p, 130f, 380f), 0.95f)
            }
            at(256f, 296f, 1.24f) { helmet(Eyes.SAD, Mouth.FLAT, blush = false) }
            at(262f, 110f, 1.36f) { cloud() }
            words("It's raining", 256f, 486f, 78f, Ink.BLUE)
        },
        moving("where", 6, 110) { t ->
            at(216f, 238f, 1.36f, -6f) { helmet(Eyes.ASIDE, Mouth.O) }
            pin(414f, 262f - 16f * kotlin.math.abs(wave(t / 2)), 1.25f) {
                line(Color.WHITE, 15f) { moveTo(-20f, -98f); cubicTo(-18f, -124f, 22f, -124f, 20f, -96f); cubicTo(18f, -82f, 0f, -80f, 0f, -64f) }
                oval(Color.WHITE, 0f, -42f, 8.5f)
            }
            words("Where are you?", 256f, 478f, 68f, Ink.RED)
        },
        moving("call", 4, 90) { t ->
            at(226f, 372f) { jacket(118f) }
            at(206f, 214f, 1.28f, -5f) { helmet(Eyes.WINK, Mouth.OPEN) }
            for (i in 0..1) at(400f, 258f) {
                line(Ink.GREEN, 11f) { addArc(-122f - i * 24f, -122f - i * 24f, 122f + i * 24f, 122f + i * 24f, 254f, 52f) }
            }
            at(400f, 278f, 1.12f, 10f + 7f * wave(t)) { phone() }
            at(404f, 372f, 1.1f, 8f) { hand(Hand.FIST) }
            words("Call me", 212f, 482f, 92f, Ink.GREEN)
        },
        moving("minutes", 8, 100) { t ->
            at(236f, 372f) { jacket(118f) }
            at(216f, 212f, 1.3f, -5f) { helmet(Eyes.HAPPY, Mouth.SMILE) }
            at(392f, 300f, 1.2f, 8f) { stopwatch(t) }
            words("5 minutes!", 252f, 484f, 78f, Ink.SHELL)
        },
        moving("night", 8, 130) { t ->
            at(420f, 128f, 1.2f, -8f) { moon() }
            for (i in 0 until 3) {
                val p = (t + i / 3f) % 1f
                zed(along(p, 300f, 330f), along(p, 118f, 34f), 0.45f + 0.5f * p, Ink.VIOLET, 1f)
            }
            at(210f, 268f, 1.32f, -9f) { helmet(Eyes.ASLEEP, Mouth.O) }
            words("Good night", 256f, 484f, 78f, Ink.VIOLET)
        },
        still("morning") {
            at(256f, 240f, 1.05f) { sun(0.5f) }
            at(256f, 264f, 1.22f) { helmet(Eyes.HAPPY, Mouth.SMILE) }
            words("Good morning", 256f, 484f, 70f, 0xFFF08A00.toInt())
        },
        still("safe") {
            at(250f, 372f) { jacket(118f) }
            at(222f, 212f, 1.3f, -4f) { helmet(Eyes.OPEN, Mouth.SMILE) }
            at(396f, 314f, 1.32f, 6f) { shield() }
            words("Ride safe", 226f, 486f, 82f, Ink.GREEN)
        },
        moving("ride", 4, 110) { t ->
            at(256f, 384f) { jacket(106f) }
            for (s in listOf(-1f, 1f)) {
                arm(256f + s * 104f, 436f, 256f + s * 176f, 420f, 256f + s * 186f, 286f + 14f * wave(t))
                at(256f + s * 188f, 236f + 14f * wave(t), 1.2f, s * 8f) { hand(Hand.FIST) }
            }
            at(256f, 206f - 5f * wave(t), 1.3f) { helmet(Eyes.STARS, Mouth.OPEN) }
            words("Let's ride!", 256f, 482f, 84f, Ink.SHELL)
        },
    )

    /** [one], moved inwards and a little smaller if need be: no edge is cut off in any of its pictures. */
    private fun fitting(one: Drawn): Pen.(Float) -> Unit {
        val spare = 128
        val side = 512 + 2 * spare
        val around = Rect()
        for (f in 0 until one.frames) {
            val sheet = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            Canvas(sheet).apply { translate(spare.toFloat(), spare.toFloat()) }.let { one.draw(Pen(it), f / one.frames.toFloat()) }
            val pixels = IntArray(side * side).also { sheet.getPixels(it, 0, side, 0, 0, side, side) }
            for (y in 0 until side) for (x in 0 until side) if (pixels[y * side + x] ushr 24 > 8) around.union(x - spare, y - spare, x + 1 - spare, y + 1 - spare)
        }
        val from = EDGE + 5f // (the white paper around it, and most of the shadow)
        val to = 512f - from
        val scale = minOf(1f, (to - from) / around.width(), (to - from) / around.height())
        fun shift(a: Int, b: Int): Float {
            val middle = 256f * (1 - scale)
            return middle + (from - (a * scale + middle)).coerceAtLeast(0f) - (b * scale + middle - to).coerceAtLeast(0f)
        }
        val dx = shift(around.left, around.right)
        val dy = shift(around.top, around.bottom)
        if (scale < 1f || dx != 0f || dy != 0f) println("${one.name} $around: x %.2f, moved %.0f %.0f".format(scale, dx, dy))
        return { t -> at(dx, dy, scale) { one.draw(this, t) } }
    }

    @Test
    fun draw() {
        if (System.getProperty("screenshots") != "true") return
        val out = File("build/outputs/stickers").apply { deleteRecursively(); mkdirs() }
        val tile = 300
        val columns = 5
        val rows = (all.size + columns - 1) / columns
        val sheet = Bitmap.createBitmap(tile * columns, tile * rows * 1, Bitmap.Config.ARGB_8888)
        val c = Canvas(sheet)
        c.drawColor(Color.rgb(0xDD, 0xE3, 0xF3))
        var bytes = 0L
        all.forEachIndexed { i, one ->
            val name = one.name
            val fitting = fitting(one)
            val frames = (0 until one.frames).map { f -> cutOut(SIDE, EDGE) { fitting(f / one.frames.toFloat()) } }
            val picture = frames[0]
            val file = File(out, "$name.webp")
            if (frames.size == 1) {
                file.outputStream().use { picture.compress(Bitmap.CompressFormat.WEBP_LOSSY, 74, it) }
            } else {
                file.writeBytes(MovingWebP.write(frames, one.frameMs, 62))
            }
            bytes += file.length()
            val x = (i % columns) * tile
            val y = (i / columns) * tile
            if ((i / columns + i % columns) % 2 == 1) c.drawRect(x.toFloat(), y.toFloat(), (x + tile).toFloat(), (y + tile).toFloat(), Paint().apply { color = Color.rgb(0x1A, 0x1D, 0x30) })
            c.drawBitmap(Bitmap.createScaledBitmap(picture, tile - 16, tile - 16, true), x + 8f, y + 8f, Paint(Paint.FILTER_BITMAP_FLAG))
            println("$name ${file.length()}")
        }
        println("all $bytes")
        File(out, "sheet.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        const val SIDE = 400
        /** The white around it, of 512. */
        const val EDGE = 11f
    }
}
