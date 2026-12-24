package com.audiorouter.world

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.ln

/** How a name on the map looks. */
internal enum class SignStyle { CITY, TOWN, VILLAGE, SUBURB, ROAD, WATER, PEAK, FUEL, HOSPITAL, FOOD, SIGHT, STATION, OTHER, RIDER }

/** A painted text: red, green, blue and alpha of every pixel, colours already multiplied by alpha. */
internal class SignPicture(val width: Int, val height: Int, val pixels: ByteBuffer)

/** Paints texts. On the phone with Android's own fonts. */
internal fun interface SignPainter {
    /** [color] is the rider's, for [SignStyle.RIDER]. */
    fun paint(text: String, style: SignStyle, color: Int): SignPicture
}

/**
 * Names in the picture: places, roads, petrol stations, other riders. Picks those that matter
 * most and don't cover each other, and fades them in and out. Painted texts are kept in one
 * big picture on the graphics chip.
 */
internal class SignBatch(private val painter: SignPainter) {
    private class Place(val x: Int, val y: Int, val w: Int, val h: Int)

    private class Shown(val label: MapLabel) {
        var alpha = 0f
        var wanted = false
    }

    private var atlas: Texture? = null
    private var buffer: GpuBuffer? = null
    private var array = IntArray(1)
    private val places = HashMap<String, Place>()
    private var shelfX = 0
    private var shelfY = 0
    private var shelfH = 0
    private val shown = LinkedHashMap<MapLabel, Shown>()
    private var out = FloatList(1024)
    private val taken = ArrayList<FloatArray>()
    private var since = 1f
    private var labels: List<MapLabel> = emptyList()

    /** A rider's name tag above the bike. */
    class Tag(val text: String, val color: Int, val at: V)

    /** Something names shouldn't cover: a bike, this many metres to each side. */
    class Keep(val at: V, val halfM: Float)

    /**
     * Lays out the names for this picture. [candidates] are all that are known around here;
     * [top], [bottom]: the parts of the picture's height that are covered; [buttons]: what else
     * lies on it (left, top, right, bottom, as parts of the picture).
     */
    fun layout(c: Camera, candidates: List<MapLabel>, tags: List<Tag>, dt: Float, top: Float, bottom: Float, left: Float = 0f, keep: List<Keep> = emptyList(), buttons: FloatArray? = null) {
        since += dt
        out = FloatList(1024)
        taken.clear()
        if (left > 0) taken += floatArrayOf(0f, 0f, left * c.width, c.height.toFloat())
        if (buttons != null) taken += floatArrayOf(buttons[0] * c.width, (1 - buttons[3]) * c.height, buttons[2] * c.width, (1 - buttons[1]) * c.height)
        for (k in keep) {
            val p = Mat4.project(c.view, k.at) ?: continue
            val half = k.halfM / (c.pixel * Mat4.length(k.at.x - c.eye.x, k.at.y - c.eye.y, k.at.z - c.eye.z))
            val x = (p.x + 1) / 2 * c.width
            val y = (p.y + 1) / 2 * c.height
            taken += floatArrayOf(x - half, y - half * 0.3f, x + half, y + half * 1.2f)
        }
        for (tag in tags) put(c, tag.text, SignStyle.RIDER, tag.color, tag.at, 1f, lift = 6f)

        if (since > 0.25f || candidates !== labels) {
            since = 0f
            labels = candidates
            choose(c, candidates, top, bottom)
        }
        val gone = ArrayList<MapLabel>()
        for ((label, s) in shown) {
            s.alpha = (s.alpha + (if (s.wanted) dt else -dt) * 4).coerceIn(0f, 1f)
            if (s.alpha <= 0f && !s.wanted) {
                gone += label
                continue
            }
            put(c, label.text, style(label.kind), 0, spot(c, label), s.alpha, lift = 0f)
        }
        gone.forEach(shown::remove)
    }

    private fun spot(c: Camera, l: MapLabel) = V(c.east(l.x), c.north(l.y), if (c.pitch > 70) 0f else height(l.kind, c))

    /** Names float above what they name when it's seen from the side. */
    private fun height(kind: MapLabel.Kind, c: Camera): Float = when (kind) {
        MapLabel.Kind.ROAD, MapLabel.Kind.WATER -> 1.5f
        MapLabel.Kind.FUEL, MapLabel.Kind.HOSPITAL, MapLabel.Kind.FOOD, MapLabel.Kind.SIGHT, MapLabel.Kind.STATION, MapLabel.Kind.OTHER -> 11f
        else -> 45f + c.eye.z * 0.05f
    }

    private fun style(kind: MapLabel.Kind) = SignStyle.valueOf(kind.name)

    private fun choose(c: Camera, candidates: List<MapLabel>, top: Float, bottom: Float) {
        class Candidate(val label: MapLabel, val x: Float, val y: Float, val order: Float)

        val scale = c.distance
        val found = ArrayList<Candidate>()
        for (l in candidates) {
            val reach = reach(l, scale) ?: continue
            val e = c.east(l.x)
            val n = c.north(l.y)
            if (abs(e) > reach * 3 || abs(n) > reach * 3) continue
            val d = Mat4.length(e - c.eye.x, n - c.eye.y, c.eye.z)
            if (d > reach || d < 14) continue
            val p = Mat4.project(c.view, spot(c, l)) ?: continue
            val y = (1 - p.y) / 2
            if (abs(p.x) > 0.96f || y < top + 0.01f || y > 1 - bottom - 0.01f) continue
            // The important ones first; among equals the near ones; those already there stay.
            val stays = if (shown[l]?.wanted == true) 0.25f else 0f
            found += Candidate(l, p.x, p.y, importance(l) + ln(1 + d / reach * 4) * 1.4f - stays)
        }
        found.sortBy { it.order }
        shown.values.forEach { it.wanted = false }
        val texts = HashSet<String>()
        var n = 0
        val most = if (c.pitch > 70) 26 else 12
        for (f in found) {
            if (n >= most) break
            if (f.label.text in texts) continue
            val place = place(f.label.text, style(f.label.kind), 0) ?: continue
            val box = box(c, f.x, f.y, place, 0f, margin = 14f)
            // Whole names only; one that's there already may leave the picture bit by bit.
            val over = if (shown[f.label] != null) place.w * 0.3f else 0f
            if (box[0] < -over || box[2] > c.width + over) continue
            if (taken.any { it[0] < box[2] && it[2] > box[0] && it[1] < box[3] && it[3] > box[1] }) continue
            taken += box
            texts += f.label.text
            shown.getOrPut(f.label) { Shown(f.label) }.wanted = true
            n++
        }
    }

    /** From how far away a name is worth showing, when the camera is [scale] metres from its subject. */
    private fun reach(l: MapLabel, scale: Float): Float? = when (l.kind) {
        MapLabel.Kind.CITY -> 60_000f + scale * 6
        MapLabel.Kind.TOWN -> if (scale > 160_000) null else 12_000f + scale * 3
        MapLabel.Kind.VILLAGE -> if (scale > 40_000) null else 4_500f + scale * 2
        MapLabel.Kind.SUBURB -> if (scale > 16_000) null else 2_200f + scale * 2
        MapLabel.Kind.PEAK -> if (scale > 40_000) null else 9_000f + scale * 2
        MapLabel.Kind.WATER -> 3_000f + scale * 2
        MapLabel.Kind.ROAD -> if (scale > 3_000 || scale < 60) null else 260f + scale * 1.7f
        MapLabel.Kind.FUEL, MapLabel.Kind.HOSPITAL, MapLabel.Kind.STATION -> if (scale > 5_000) null else 900f + scale * 1.6f
        else -> if (scale > 1_600) null else 190f + scale * 1.4f
    }

    private fun importance(l: MapLabel): Float = when (l.kind) {
        MapLabel.Kind.CITY -> 0f
        MapLabel.Kind.TOWN -> 0.6f
        MapLabel.Kind.VILLAGE -> 1.1f
        MapLabel.Kind.PEAK -> 1.6f
        MapLabel.Kind.FUEL -> 1.2f
        MapLabel.Kind.HOSPITAL -> 1.5f
        MapLabel.Kind.STATION -> 1.7f
        MapLabel.Kind.SUBURB -> 1.8f
        MapLabel.Kind.ROAD -> 1.6f + (l.rank - 48) * 0.12f
        MapLabel.Kind.SIGHT -> 1.9f + (l.rank - 40) * 0.05f
        else -> 2.4f + (l.rank - 40) * 0.1f
    }

    /** Left, bottom, right, top on the screen in pixels. */
    private fun box(c: Camera, x: Float, y: Float, p: Place, lift: Float, margin: Float): FloatArray {
        val px = (x + 1) / 2 * c.width
        val py = (y + 1) / 2 * c.height + lift
        return floatArrayOf(px - p.w / 2f - margin, py - margin * 0.4f, px + p.w / 2f + margin, py + p.h + margin * 0.4f)
    }

    private fun put(c: Camera, text: String, style: SignStyle, color: Int, at: V, alpha: Float, lift: Float) {
        val p = place(text, style, color) ?: return
        val s = Mat4.project(c.view, at) ?: return
        if (abs(s.x) > 1.3f || abs(s.y) > 1.3f) return
        if (style == SignStyle.RIDER) taken += box(c, s.x, s.y, p, lift, 4f)
        val x0 = -p.w / 2f
        val y0 = lift
        val u0 = p.x / SIZE
        val v0 = p.y / SIZE
        val u1 = (p.x + p.w) / SIZE
        val v1 = (p.y + p.h) / SIZE
        fun corner(x: Float, y: Float, u: Float, v: Float) {
            out.add(at.x, at.y)
            out.add(at.z, x)
            out.add(y, u)
            out.add(v, alpha)
            out.add(alpha, alpha)
            out.add(alpha)
        }
        corner(x0, y0, u0, v1)
        corner(x0 + p.w, y0, u1, v1)
        corner(x0 + p.w, y0 + p.h, u1, v0)
        corner(x0, y0, u0, v1)
        corner(x0 + p.w, y0 + p.h, u1, v0)
        corner(x0, y0 + p.h, u0, v0)
    }

    /** Where [text] is in the big picture; it's painted if it isn't there yet. */
    private fun place(text: String, style: SignStyle, color: Int): Place? {
        val key = "${style.ordinal}|$color|$text"
        places[key]?.let { return it }
        val p = painter.paint(text, style, color)
        if (p.width > SIZE || p.height > SIZE) return null
        val texture = atlas ?: Texture().also {
            it.bind(Program.Slot.PICTURE)
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, SIZE.toInt(), SIZE.toInt())
            it.look(GLES30.GL_LINEAR, GLES30.GL_LINEAR, GLES30.GL_CLAMP_TO_EDGE)
            atlas = it
        }
        if (shelfX + p.width > SIZE) {
            shelfX = 0
            shelfY += shelfH + 2
            shelfH = 0
        }
        if (shelfY + p.height > SIZE) {
            // Full: begin again. What's still needed is painted again for the next picture.
            places.clear()
            out = FloatList(1024)
            shelfX = 0
            shelfY = 0
            shelfH = 0
        }
        texture.bind(Program.Slot.PICTURE)
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, shelfX, shelfY, p.width, p.height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, p.pixels)
        val place = Place(shelfX, shelfY, p.width, p.height)
        places[key] = place
        shelfX += p.width + 2
        shelfH = maxOf(shelfH, p.height)
        return place
    }

    /** Sends the names to the graphics chip; returns how many corners there are. */
    fun upload(): Int {
        if (out.size == 0) return 0
        val data = ByteBuffer.allocateDirect(out.size * 4).order(ByteOrder.nativeOrder())
        data.asFloatBuffer().put(out.toArray())
        val b = buffer ?: GpuBuffer().also {
            buffer = it
            GLES30.glGenVertexArrays(1, array, 0)
            GLES30.glBindVertexArray(array[0])
            it.bind()
            GpuMesh.read(Attribute(0, 3, GLES30.GL_FLOAT, 0), STRIDE, 0)
            GpuMesh.read(Attribute(1, 4, GLES30.GL_FLOAT, 12), STRIDE, 0)
            GpuMesh.read(Attribute(2, 4, GLES30.GL_FLOAT, 28), STRIDE, 0)
        }
        b.fill(data)
        return out.size / 11
    }

    /** Forgets all painted names. [gone]: what's on the graphics chip is lost, too. */
    fun reset(gone: Boolean = false) {
        if (gone) {
            atlas = null
            buffer = null
        }
        places.clear()
        shelfX = 0
        shelfY = 0
        shelfH = 0
    }

    fun bind() {
        atlas?.bind(Program.Slot.PICTURE)
        GLES30.glBindVertexArray(array[0])
    }

    companion object {
        private const val SIZE = 1024f
        private const val STRIDE = 44
    }
}
