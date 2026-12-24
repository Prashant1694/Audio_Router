package com.audiorouter.world

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** How much the phone can draw. It's turned down by itself when the picture stutters. */
internal class Quality(
    /** Trees with all their leaves, at most. */
    val fullTrees: Int,
    val treeReachM: Float,
    val houseReachM: Float,
    /** Size of the shadow picture of houses and trees, 0 for none. */
    val shadowSize: Int,
    /** The most pixels along the picture's short side. */
    val shortSide: Int,
) {
    companion object {
        val STEPS = listOf(
            Quality(420, 820f, 1500f, 2048, 1080),
            Quality(220, 560f, 1100f, 2048, 900),
            Quality(90, 380f, 800f, 1024, 720),
            Quality(30, 260f, 700f, 0, 540),
        )
    }
}

/** What one picture shows. */
internal class Frame(
    val camera: Camera,
    val light: Light,
    /** Running time for wind, water and clouds. */
    val seconds: Float,
    /** 0: green land, 1: desert. */
    val dry: Float,
    val riders: List<WorldRider>,
    val focus: WorldRider?,
    val quality: Quality,
    val signs: SignBatch?,
    /** Up to this far there's a map everywhere, 0 if something is missing. */
    val coveredM: Float = 0f,
)

/** Draws the world with the phone's graphics chip. Everything here belongs to its one thread. */
internal class WorldRenderer {
    private lateinit var sky: Program
    private lateinit var land: Program
    private lateinit var road: Program
    private lateinit var house: Program
    private lateinit var houseShadow: Program
    private lateinit var edge: Program
    private lateinit var tree: Program
    private lateinit var treeShadow: Program
    private lateinit var model: Program
    private lateinit var modelShadow: Program
    private lateinit var lamp: Program
    private lateinit var lampShadow: Program
    private lateinit var trail: Program
    private lateinit var sign: Program
    private lateinit var glow: Program
    private lateinit var disc: Program

    private lateinit var noise: Texture
    private lateinit var leaves: Texture
    private lateinit var noTown: Texture
    private lateinit var bareLand: GpuMesh
    private lateinit var bike: GpuMesh
    private lateinit var startFlag: GpuMesh
    private lateinit var goalFlag: GpuMesh
    private lateinit var lampModel: GpuMesh
    private lateinit var fullTrees: List<GpuMesh>
    private lateinit var farTrees: List<GpuMesh>
    private lateinit var nearCopies: GpuBuffer
    private lateinit var glows: GpuBuffer
    private lateinit var nearShadow: ShadowMap
    private var farShadow: ShadowMap? = null
    private lateinit var trailStrip: GpuBuffer
    private val sceneBuffer = IntArray(1)
    private val glowArray = IntArray(1)
    private val nothing = IntArray(1)
    private val scene = ByteBuffer.allocateDirect(Shaders.SCENE_BYTES).order(ByteOrder.nativeOrder())
    private var smooth = false
    private var target = 0

    private val tiles = HashMap<TileId, GpuTile>()
    val tileIds: Set<TileId> get() = tiles.keys

    /** Triangles and draw calls of the last picture, for finding out what's slow. */
    var drawn = 0
        private set
    var calls = 0
        private set

    // ---------------------------------------------------------------- beginning and end

    fun start() {
        sky = Program("sky", Shaders.SKY_V, Shaders.SKY_F)
        land = Program("land", Shaders.LAND_V, Shaders.LAND_F)
        road = Program("road", Shaders.ROAD_V, Shaders.ROAD_F)
        house = Program("house", Shaders.HOUSE_V, Shaders.HOUSE_F)
        houseShadow = Program("house shadow", Shaders.HOUSE_V, Shaders.SHADOW_F)
        edge = Program("edge", Shaders.EDGE_V, Shaders.EDGE_F)
        tree = Program("tree", Shaders.TREE_V, Shaders.TREE_F)
        treeShadow = Program("tree shadow", Shaders.TREE_V, Shaders.TREE_SHADOW_F)
        model = Program("model", Shaders.MODEL_V, Shaders.MODEL_F)
        modelShadow = Program("model shadow", Shaders.MODEL_V, Shaders.SHADOW_F)
        lamp = Program("lamp", Shaders.LAMP_V, Shaders.MODEL_F)
        lampShadow = Program("lamp shadow", Shaders.LAMP_V, Shaders.SHADOW_F)
        trail = Program("trail", Shaders.TRAIL_V, Shaders.TRAIL_F)
        sign = Program("sign", Shaders.SIGN_V, Shaders.SIGN_F)
        glow = Program("glow", Shaders.GLOW_V, Shaders.GLOW_F)
        disc = Program("disc", Shaders.DISC_V, Shaders.DISC_F)

        noise = Texture.picture(Art.NOISE, listOf(Art.noise()), GLES30.GL_REPEAT)
        leaves = Texture.picture(Art.LEAVES, Art.leaves(), GLES30.GL_CLAMP_TO_EDGE)
        noTown = Texture.values(1, direct(ByteArray(4)))

        bareLand = GpuMesh.of(bareGround(), TileMesher.FLAT_STRIDE, FLAT)
        bike = gpu(BikeModel.build())
        startFlag = gpu(Props.flag(goal = false))
        goalFlag = gpu(Props.flag(goal = true))
        lampModel = gpu(Props.lamp())
        fullTrees = List(TileMesher.KINDS) { gpu(Props.tree(it, simple = false)) }
        farTrees = List(TileMesher.KINDS) { gpu(Props.tree(it, simple = true)) }
        nearCopies = GpuBuffer()
        glows = GpuBuffer()
        nearShadow = ShadowMap(1024, Program.Slot.NEAR_SHADOW)
        shadowSize(2048)
        trailStrip = GpuBuffer(TrailPieces.strip())

        GLES30.glGenBuffers(1, sceneBuffer, 0)
        GLES30.glBindBuffer(GLES30.GL_UNIFORM_BUFFER, sceneBuffer[0])
        GLES30.glBufferData(GLES30.GL_UNIFORM_BUFFER, Shaders.SCENE_BYTES, null, GLES30.GL_DYNAMIC_DRAW)
        GLES30.glBindBufferBase(GLES30.GL_UNIFORM_BUFFER, 0, sceneBuffer[0])
        GLES30.glGenVertexArrays(1, nothing, 0)
        GLES30.glGenVertexArrays(1, glowArray, 0)
        GLES30.glBindVertexArray(glowArray[0])
        glows.bind()
        GpuMesh.read(Attribute(0, 4, GLES30.GL_FLOAT, 0), 32, 0)
        GpuMesh.read(Attribute(1, 4, GLES30.GL_FLOAT, 16), 32, 0)
        GLES30.glVertexAttribDivisor(0, 1)
        GLES30.glVertexAttribDivisor(1, 1)
        GLES30.glBindVertexArray(0)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDisable(GLES30.GL_DITHER)
        val samples = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_SAMPLES, samples, 0)
        smooth = samples[0] > 1
    }

    /**
     * Land without a map, all the way to the horizon, from squares that grow with the distance:
     * on a single huge one, places close by come out metres wrong.
     */
    private fun bareGround(): Mesh {
        val lines = BARE.reversed().map { -it } + BARE
        val n = lines.size
        val corners = VertexWriter(n * n * TileMesher.FLAT_STRIDE)
        for (y in lines) for (x in lines) {
            corners.i16(x)
            corners.i16(y)
            corners.i32(Cover.LAND)
        }
        val order = IntList((n - 1) * (n - 1) * 6)
        for (j in 0 until n - 1) for (i in 0 until n - 1) {
            val k = j * n + i
            intArrayOf(k, k + 1, k + n + 1, k, k + n + 1, k + n).forEach(order::add)
        }
        return Mesh.of(corners, TileMesher.FLAT_STRIDE, order)
    }

    private fun shadowSize(size: Int) {
        if ((farShadow?.size ?: 0) == size) return
        farShadow?.delete()
        farShadow = null
        shadowAnchor = null
        // Without house shadows the shaders still need a map to look at.
        farShadow = ShadowMap(if (size == 0) 16 else size, Program.Slot.FAR_SHADOW)
    }

    private fun gpu(m: Model) = GpuMesh(m.vertices, m.indices, m.indexCount, ModelBuilder.STRIDE, MODEL)

    /** The picture is drawn here (0: the screen); [smooth]: with several samples a pixel. */
    fun drawInto(framebuffer: Int, smooth: Boolean) {
        target = framebuffer
        this.smooth = smooth
    }

    fun add(tile: TileMesh) {
        tiles.remove(tile.id)?.delete()
        tiles[tile.id] = GpuTile(tile)
        // Shadows of the new houses.
        if (tile.id.z == TileId.MAX_Z) shadowAnchor = null
    }

    fun remove(id: TileId) {
        tiles.remove(id)?.delete()
    }

    /** Frees everything of a rider's line. */
    fun forget(rider: WorldRider) {
        rider.pieces?.delete()
        rider.pieces = null
    }

    // ---------------------------------------------------------------- one picture

    fun draw(frame: Frame, visible: List<TileId>) {
        drawn = 0
        calls = 0
        val c = frame.camera
        val focus = frame.focus
        val wantShadow = frame.light.shadow > 0.02f
        val bikeScale = scaleOf(c)

        // The shadows first, each into its own picture.
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(true)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        shadowSize(frame.quality.shadowSize)
        val houseShadows = wantShadow && frame.quality.shadowSize > 0 && c.distance < SHADOWS_TO_M && aimShadow(frame)
        val bikeShadow = if (wantShadow && focus != null && c.distance < 4000) aimNear(frame, focus, bikeScale) else null
        fillScene(frame, bikeShadow, houseShadows, bikeScale)
        noise.bind(Program.Slot.NOISE)
        leaves.bind(Program.Slot.LEAVES)
        if (houseShadows && shadowStale) drawFarShadow(frame)
        if (bikeShadow != null) {
            nearShadow.begin()
            modelShadow.use()
            modelShadow.matrices("uTo", bikeShadow)
            drawBike(modelShadow, frame, focus!!, bikeScale)
        }

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target)
        GLES30.glViewport(0, 0, c.width, c.height)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        nearShadow.bind(Program.Slot.NEAR_SHADOW)
        farShadow?.bind(Program.Slot.FAR_SHADOW)

        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        drawSky(c)
        drawGround(frame, visible)
        drawEdges(frame, visible)
        drawTrails(frame, hidden = false, bikeScale)
        drawDiscs(frame, bikeScale)

        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
        drawHouses(frame, visible)
        drawTrees(frame, visible)
        drawLamps(frame, visible)
        drawTrails(frame, hidden = true, bikeScale)
        drawBikes(frame, bikeScale)
        drawFlags(frame)
        drawGlows(frame, visible, bikeScale)
        frame.signs?.let { drawSigns(it, c) }
        GLES30.glBindVertexArray(0)
    }

    /** Bikes far away are drawn bigger than they are, so they can be found. */
    fun scaleOf(c: Camera): Float = max(1f, MIN_BIKE * c.height * c.pixel * c.distance / 2.1f)

    /** 0 next to the bike, 1 with the camera high up. */
    private fun above(c: Camera): Float = ((ln(c.distance) - ln(150f)) / (ln(1600f) - ln(150f))).coerceIn(0f, 1f)

    private fun fillScene(frame: Frame, bikeShadow: FloatArray?, houseShadows: Boolean, bikeScale: Float) {
        val c = frame.camera
        val l = frame.light
        val f = scene.asFloatBuffer()
        f.put(c.view)
        f.put(if (bikeShadow != null) Mat4.mul(HALF, bikeShadow) else Mat4.identity())
        f.put(if (houseShadows) Mat4.mul(HALF, farMatrix(c)) else Mat4.identity())
        fun four(v: FloatArray, w: Float) {
            f.put(v[0])
            f.put(v[1])
            f.put(v[2])
            f.put(w)
        }
        f.put(c.eye.x).put(c.eye.y).put(c.eye.z).put(c.pixel)
        four(l.toSun, l.night)
        four(l.sun, l.shadow * if (l.night > 0.99f) 0.6f else 0.92f)
        four(l.skyUp, frame.seconds)
        four(l.skyDown, 1 / (11_000f + 5 * c.eye.z))
        four(l.zenith, if (bikeShadow != null) 1f else 0f)
        four(l.horizon, if (houseShadows) 1f else 0f)
        four(l.glow, l.exposure)
        val rider = frame.focus?.takeIf { it.motion.ready }
        if (rider != null) {
            val m = bodyMatrix(c, rider, bikeScale)
            val at = Mat4.apply(m, BikeModel.HEADLIGHT)
            val to = Mat4.apply(m, BikeModel.HEADLIGHT + V(1f, 0f, -0.075f)) - at
            val aim = to.unit()
            f.put(at.x).put(at.y).put(at.z).put(if (bikeScale > 1.6f) 0f else l.night * 0.9f)
            f.put(aim.x).put(aim.y).put(aim.z).put(0f)
        } else {
            repeat(8) { f.put(0f) }
        }
        val k = Mercator.EARTH_M / c.metres
        f.put(Math.floorMod((c.x * Mercator.EARTH_M).toLong(), 65536L).toFloat() + (c.x * Mercator.EARTH_M % 1.0).toFloat())
        f.put(Math.floorMod((-c.y * Mercator.EARTH_M).toLong(), 65536L).toFloat() + (-c.y * Mercator.EARTH_M % 1.0).toFloat())
        f.put(k.toFloat()).put(frame.dry)
        if (rider != null && c.distance < 90) {
            f.put(c.east(rider.motion.x)).put(c.north(rider.motion.y)).put(0.9f).put(2.3f * bikeScale)
        } else {
            repeat(4) { f.put(0f) }
        }
        f.put(above(c)).put(c.height.toFloat()).put(c.height.toFloat() / c.width).put(if (smooth) 1f else 0f)
        GLES30.glBindBuffer(GLES30.GL_UNIFORM_BUFFER, sceneBuffer[0])
        scene.position(0)
        GLES30.glBufferSubData(GLES30.GL_UNIFORM_BUFFER, 0, Shaders.SCENE_BYTES, scene)
        GLES30.glBindBufferBase(GLES30.GL_UNIFORM_BUFFER, 0, sceneBuffer[0])
    }

    // ---------------------------------------------------------------- shadows

    /** Where the shadow picture was made for: a place on the world map, how wide, towards which sun. */
    private var shadowAnchor: DoubleArray? = null
    private var shadowHalf = 0f
    private var shadowSun = FloatArray(3)
    private var shadowMatrix = FloatArray(16)
    private var shadowStale = false
    private var shadowGrown = 1f

    /** Decides what the shadow picture must cover; it's only drawn again when the camera has moved on. */
    private fun aimShadow(frame: Frame): Boolean {
        val c = frame.camera
        val half = (c.distance * 1.5f).coerceIn(110f, 900f)
        val ahead = half * 0.45f * (1 - c.pitch / 90f)
        val cx = c.x + RidePath.east(c.yaw) * ahead / c.metres
        val cy = c.y - RidePath.north(c.yaw) * ahead / c.metres
        val anchor = shadowAnchor
        val sun = frame.light.toSun
        val same = anchor != null && shadowHalf in half * 0.7f..half * 1.4f &&
            hypot(anchor[0] - cx, anchor[1] - cy) * c.metres < shadowHalf * 0.22 &&
            sun[0] * shadowSun[0] + sun[1] * shadowSun[1] + sun[2] * shadowSun[2] > 0.99996f &&
            shadowGrown >= 1f
        shadowStale = !same
        if (!same) {
            shadowAnchor = doubleArrayOf(cx, cy)
            shadowHalf = half
            shadowSun = sun.copyOf()
            shadowMatrix = sunMatrix(sun, V(0f, 0f, 0f), half, half * 2.2f + 260)
            shadowGrown = tiles.values.filter { it.near }.minOfOrNull { it.grown } ?: 1f
        }
        return true
    }

    private fun sunMatrix(sun: FloatArray, at: V, half: Float, depth: Float): FloatArray {
        val s = V(sun[0], sun[1], sun[2])
        return Mat4.mul(Mat4.ortho(half, depth), Mat4.look(at + s, at, if (abs(s.z) > 0.98f) V(0f, 1f, 0f) else V(0f, 0f, 1f)))
    }

    /** The far shadow picture's view, for places measured from the camera's point. */
    private fun farMatrix(c: Camera): FloatArray {
        val a = shadowAnchor ?: return Mat4.identity()
        val k = (Mercator.metres(a[1]) / c.metres).toFloat()
        return Mat4.mul(shadowMatrix, Mat4.mul(Mat4.scale(k), Mat4.move(-c.east(a[0]), -c.north(a[1]), 0f)))
    }

    private fun drawFarShadow(frame: Frame) {
        val c = frame.camera
        val map = farShadow ?: return
        val to = farMatrix(c)
        val a = shadowAnchor ?: return
        val ex = c.east(a[0])
        val ey = c.north(a[1])
        val reach = shadowHalf + 130
        fun inside(x0: Float, y0: Float, x1: Float, y1: Float) = x1 > ex - reach && x0 < ex + reach && y1 > ey - reach && y0 < ey + reach
        map.begin()
        GLES30.glEnable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glPolygonOffset(1.5f, 3f)
        houseShadow.use()
        houseShadow.matrices("uTo", to)
        val near = tiles.values.filter { it.near && it.onto(c).let { r -> inside(r[0], r[1], r[2], r[3]) } }
        for (t in near) {
            val mesh = t.houses() ?: continue
            t.place(houseShadow, c, TileMesher.FINE)
            houseShadow.set("uGrow", t.grown)
            mesh.bind()
            houseCells(t, c, ::inside) { from, to2 -> count(from, to2) { mesh.draw(from, to2) } }
        }
        if (shadowHalf < 420) {
            treeShadow.use()
            treeShadow.matrices("uTo", to)
            treeShadow.set("uReach", -2f, -1f, 1e6f, 0f)
            for (t in near) {
                t.place(treeShadow, c, TileMesher.FINE)
                val copies = t.trees() ?: continue
                for (kind in 0 until TileMesher.KINDS) {
                    treeShadow.set("uSize", TREE_M[kind] * t.grown)
                    copyCells(t, c, t.treeSpots, kind, ::inside) { from, n -> copies(farTrees[kind], copies, from, n) }
                }
            }
            if (shadowHalf < 260) {
                lampShadow.use()
                lampShadow.matrices("uTo", to)
                for (t in near) {
                    t.place(lampShadow, c, TileMesher.FINE)
                    val copies = t.lamps() ?: continue
                    copyCells(t, c, t.lampSpots, 0, ::inside) { from, n -> copies(lampModel, copies, from, n) }
                }
            }
        }
        GLES30.glDisable(GLES30.GL_POLYGON_OFFSET_FILL)
    }

    private fun aimNear(frame: Frame, focus: WorldRider, scale: Float): FloatArray {
        val c = frame.camera
        val at = V(c.east(focus.motion.x), c.north(focus.motion.y), 0.6f * scale)
        return sunMatrix(frame.light.toSun, at, 2.6f * scale, 8f * scale)
    }

    // ---------------------------------------------------------------- sky and ground

    private fun drawSky(c: Camera) {
        if (c.horizon > 1f) return
        val from = ((c.horizon - 0.02f + 1) / 2 * c.height).toInt().coerceIn(0, c.height)
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        GLES30.glScissor(0, from, c.width, c.height - from)
        sky.use()
        sky.matrices("uBack", c.back)
        GLES30.glBindVertexArray(nothing[0])
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
    }

    private fun drawGround(frame: Frame, visible: List<TileId>) {
        val c = frame.camera
        land.use()
        land.vectors("uCovers", Palette.covers)
        land.set("uDry", Palette.dryLand[0], Palette.dryLand[1], Palette.dryLand[2])
        GLES30.glDisable(GLES30.GL_BLEND)
        // Plain land where there's no map: everywhere, or only far away.
        val from = if (frame.coveredM > 0) c.heightOf(frame.coveredM * 0.6f) else -1f
        if (from < 1) {
            if (from > -1) {
                GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
                val y = ((from + 1) / 2 * c.height).toInt()
                GLES30.glScissor(0, y, c.width, c.height - y)
            }
            noTown.bind(Program.Slot.URBAN)
            land.set("uTile", 0f, 0f, max(12f, c.far * 1.05f / BARE.last()), 0f)
            bareLand.bind()
            count(0, bareLand.count) { bareLand.draw() }
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        }
        // Coarse tiles first: finer ones cover them.
        for ((_, level) in visible.mapNotNull { tiles[it] }.groupBy { it.id.z }.toSortedMap()) {
            GLES30.glDisable(GLES30.GL_BLEND)
            land.use()
            for (t in level) {
                t.urban.bind(Program.Slot.URBAN)
                t.place(land, c, 1f)
                t.flat.bind()
                count(0, t.flat.count) { t.flat.draw() }
            }
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFuncSeparate(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA, GLES30.GL_ONE, GLES30.GL_ONE)
            road.use()
            for (part in 0 until 3) for (casing in listOf(true, false)) {
                if (casing && part == 0) continue
                road.set("uCasing", if (casing) 1f else 0f)
                for (t in level) {
                    val from = t.roadParts[part]
                    val to = t.roadParts[part + 1]
                    if (from == to) continue
                    t.urban.bind(Program.Slot.URBAN)
                    t.place(road, c, TileMesher.FINE)
                    t.roads.bind()
                    count(from, to) { t.roads.draw(from, to) }
                }
            }
        }
    }

    /** The dark edges around houses close by. */
    private fun drawEdges(frame: Frame, visible: List<TileId>) {
        val c = frame.camera
        val reach = min(frame.quality.houseReachM, 700f + c.eye.z)
        edge.use()
        for (id in visible) {
            val t = tiles[id]?.takeIf { id.z == TileId.MAX_Z } ?: continue
            val r = t.onto(c)
            if (c.distanceTo(r[0], r[1], r[2], r[3]) > reach) continue
            val mesh = t.houses() ?: continue
            t.place(edge, c, TileMesher.FINE)
            edge.set("uGrow", t.grow(frame.seconds))
            mesh.bind()
            houseCells(t, c, { x0, y0, x1, y1 -> c.distanceTo(x0, y0, x1, y1) < reach && c.sees(x0, y0, x1, y1, 1f) }) { from, to ->
                count(from, to) { mesh.draw(from, to) }
            }
        }
    }

    private inline fun count(from: Int, to: Int, draw: () -> Unit) {
        if (to <= from) return
        drawn += (to - from) / 3
        calls++
        draw()
    }

    // ---------------------------------------------------------------- what stands on the ground

    private fun drawHouses(frame: Frame, visible: List<TileId>) {
        val c = frame.camera
        house.use()
        house.matrices("uTo", c.view)
        val reach = max(frame.quality.houseReachM, min(c.eye.z * 2.2f, 5200f))
        for (id in visible) {
            val t = tiles[id] ?: continue
            if (id.z < TileId.MAX_Z) continue
            val r = t.onto(c)
            t.near = c.distanceTo(r[0], r[1], r[2], r[3]) < reach
            if (!t.near) continue
            val mesh = t.houses() ?: continue
            t.place(house, c, TileMesher.FINE)
            house.set("uGrow", t.grow(frame.seconds))
            mesh.bind()
            houseCells(t, c, { x0, y0, x1, y1 -> c.distanceTo(x0, y0, x1, y1) < reach && c.sees(x0, y0, x1, y1, t.tallest + 5) }) { from, to ->
                count(from, to) { mesh.draw(from, to) }
            }
        }
    }

    /** Calls [use] for the houses in squares that are [wanted], neighbours together. */
    private inline fun houseCells(t: GpuTile, c: Camera, wanted: (Float, Float, Float, Float) -> Boolean, use: (Int, Int) -> Unit) {
        val n = TileMesher.HOUSE_CELLS
        val r = t.onto(c)
        val side = (r[2] - r[0]) / n
        val cells = t.houseCells
        var from = -1
        for (k in 0..n * n) {
            // Houses reach over the edge of their square.
            val yes = k < n * n && (r[0] + k % n * side).let { x -> (r[3] - k / n * side).let { y -> wanted(x - 60, y - side - 60, x + side + 60, y + 60) } }
            if (yes && from < 0) from = cells[k]
            if (!yes && from >= 0) {
                use(from, cells[k])
                from = -1
            }
        }
    }

    /** Calls [use] with the first and the number of copies in the squares that are [wanted], a row at a time. */
    private inline fun copyCells(t: GpuTile, c: Camera, all: Instances, kind: Int, wanted: (Float, Float, Float, Float) -> Boolean, use: (Int, Int) -> Unit) {
        val n = TileMesher.TREE_CELLS
        val r = t.onto(c)
        val side = (r[2] - r[0]) / n
        val base = kind * n * n
        if (all.cells[base] == all.cells[base + n * n]) return
        for (row in 0 until n) {
            val y1 = r[3] - row * side
            if (!wanted(r[0], y1 - side, r[2], y1)) continue
            var first = -1
            var last = -1
            for (col in 0 until n) {
                val x0 = r[0] + col * side
                if (wanted(x0 - 6, y1 - side - 6, x0 + side + 6, y1 + 6)) {
                    if (first < 0) first = col
                    last = col
                }
            }
            if (first < 0) continue
            val from = all.cells[base + row * n + first]
            val to = all.cells[base + row * n + last + 1]
            if (to > from) use(from, to - from)
        }
    }

    /** Draws copies [from].. of [mesh]; their places are in [places]. */
    private fun copies(mesh: GpuMesh, places: GpuBuffer, from: Int, n: Int) {
        mesh.bind()
        places.bind()
        GpuMesh.read(Attribute(3, 2, GLES30.GL_SHORT, 0), TileMesher.TREE_STRIDE, from * TileMesher.TREE_STRIDE)
        GpuMesh.read(Attribute(4, 4, GLES30.GL_UNSIGNED_BYTE, 4), TileMesher.TREE_STRIDE, from * TileMesher.TREE_STRIDE)
        GLES30.glVertexAttribDivisor(3, 1)
        GLES30.glVertexAttribDivisor(4, 1)
        drawn += mesh.count / 3 * n
        calls++
        mesh.drawMany(n)
    }

    /** Trees close by, picked one by one: metres from the camera's point, and their look. */
    private var nearData = FloatArray(4096)
    private var nearCount = 0

    private fun drawTrees(frame: Frame, visible: List<TileId>) {
        val c = frame.camera
        val reach = max(frame.quality.treeReachM, min(c.eye.z * 1.9f, 2600f))
        if (c.eye.z > 2600) return
        val near = visible.mapNotNull { tiles[it] }.filter { it.id.z == TileId.MAX_Z && it.onto(c).let { r -> c.distanceTo(r[0], r[1], r[2], r[3]) < reach } }
        if (near.isEmpty()) return

        // The nearest ones with all their leaves.
        var radius = 0f
        nearCount = 0
        if (c.eye.z < FULL_TREES_M) {
            for (t in near) pickTrees(t, c)
            radius = thin(frame.quality.fullTrees)
        }
        if (smooth) GLES30.glEnable(GLES30.GL_SAMPLE_ALPHA_TO_COVERAGE)
        tree.use()
        tree.matrices("uTo", c.view)
        if (nearCount > 0) drawNearTrees(radius)
        tree.set("uReach", radius * 0.82f, radius + 0.01f, reach, 0f)
        for (t in near) {
            val copies = t.trees() ?: continue
            t.place(tree, c, TileMesher.FINE)
            val grown = t.grow(frame.seconds)
            for (kind in 0 until TileMesher.KINDS) {
                tree.set("uSize", TREE_M[kind] * grown)
                copyCells(t, c, t.treeSpots, kind, { x0, y0, x1, y1 -> c.distanceTo(x0, y0, x1, y1) < reach && c.sees(x0, y0, x1, y1, 16f) }) { from, n ->
                    copies(farTrees[kind], copies, from, n)
                }
            }
        }
        GLES30.glDisable(GLES30.GL_SAMPLE_ALPHA_TO_COVERAGE)
    }

    private fun pickTrees(t: GpuTile, c: Camera) {
        val data = t.treeSpots.data
        val r = t.onto(c)
        val scale = (r[2] - r[0]) / (4096 * TileMesher.FINE)
        for (kind in 0 until TileMesher.KINDS) {
            copyCells(
                t, c, t.treeSpots, kind,
                { x0, y0, x1, y1 -> c.distanceTo(x0, y0, x1, y1) < FULL_TREES_M && c.sees(x0, y0, x1, y1, 16f) },
            ) { from, n ->
                for (i in from until from + n) {
                    val x = r[0] + data.getShort(i * 8) * scale
                    val y = r[3] - data.getShort(i * 8 + 2) * scale
                    val d = Mat4.length(x - c.eye.x, y - c.eye.y, c.eye.z)
                    if (d > FULL_TREES_M || !c.sees(x - 6, y - 6, x + 6, y + 6, 16f)) continue
                    if (nearCount * 5 + 5 > nearData.size) nearData = nearData.copyOf(nearData.size * 2)
                    val k = nearCount++ * 5
                    nearData[k] = x
                    nearData[k + 1] = y
                    nearData[k + 2] = Float.fromBits(data.getInt(i * 8 + 4))
                    nearData[k + 3] = d
                    nearData[k + 4] = TREE_M[kind] * t.grown
                }
            }
        }
    }

    /** Keeps the [most] nearest; returns how far away the last of them is. */
    private fun thin(most: Int): Float {
        if (nearCount == 0) return 0f
        if (nearCount <= most) return FULL_TREES_M
        val distances = FloatArray(nearCount) { nearData[it * 5 + 3] }.also { it.sort() }
        return distances[most]
    }

    private fun drawNearTrees(radius: Float) {
        tree.set("uReach", radius * 0.82f, radius, 1e6f, 1f)
        tree.set("uTile", 0f, 0f, 1f, 14f)
        val out = ByteBuffer.allocateDirect(nearCount * 12).order(ByteOrder.nativeOrder())
        val ranges = IntArray(TileMesher.KINDS + 1)
        for (kind in 0 until TileMesher.KINDS) {
            for (i in 0 until nearCount) {
                val k = i * 5
                val look = nearData[k + 2].toRawBits()
                if (look and 0xFF != kind || nearData[k + 3] > radius) continue
                out.putFloat(nearData[k]).putFloat(-nearData[k + 1]).putInt(look)
            }
            ranges[kind + 1] = out.position() / 12
        }
        out.flip()
        nearCopies.fill(out)
        for (kind in 0 until TileMesher.KINDS) {
            val n = ranges[kind + 1] - ranges[kind]
            if (n == 0) continue
            tree.set("uSize", TREE_M[kind])
            fullTrees[kind].bind()
            nearCopies.bind()
            GpuMesh.read(Attribute(3, 2, GLES30.GL_FLOAT, 0), 12, ranges[kind] * 12)
            GpuMesh.read(Attribute(4, 4, GLES30.GL_UNSIGNED_BYTE, 8), 12, ranges[kind] * 12)
            GLES30.glVertexAttribDivisor(3, 1)
            GLES30.glVertexAttribDivisor(4, 1)
            drawn += fullTrees[kind].count / 3 * n
            calls++
            fullTrees[kind].drawMany(n)
        }
    }

    private fun drawLamps(frame: Frame, visible: List<TileId>) {
        val c = frame.camera
        if (c.eye.z > LAMPS_M) return
        lamp.use()
        lamp.matrices("uTo", c.view)
        lamp.set("uPaint", 1f, 1f, 1f)
        lamp.set("uLights", 0f, 0f, frame.light.night, 0f)
        for (id in visible) {
            val t = tiles[id]?.takeIf { it.lampSpots.count > 0 && id.z == TileId.MAX_Z } ?: continue
            val r = t.onto(c)
            if (c.distanceTo(r[0], r[1], r[2], r[3]) > LAMPS_M) continue
            val copies = t.lamps() ?: continue
            t.place(lamp, c, TileMesher.FINE)
            copyCells(t, c, t.lampSpots, 0, { x0, y0, x1, y1 -> c.distanceTo(x0, y0, x1, y1) < LAMPS_M && c.sees(x0, y0, x1, y1, 9f) }) { from, n ->
                copies(lampModel, copies, from, n)
            }
        }
    }

    // ---------------------------------------------------------------- riders and their lines

    /** The bike's place and direction, without its wheels' turning. */
    private fun standMatrix(c: Camera, rider: WorldRider, scale: Float): FloatArray {
        val m = rider.motion
        val place = Mat4.mul(Mat4.move(c.east(m.x), c.north(m.y), 0f), Mat4.turn(90 - m.heading, UP))
        // Standing it rests on the left foot.
        return Mat4.mul(Mat4.mul(place, Mat4.scale(scale)), Mat4.turn(m.lean * (1 - m.stands) - 3.2f * m.stands, FORWARD))
    }

    private fun bodyMatrix(c: Camera, rider: WorldRider, scale: Float): FloatArray {
        val m = rider.motion
        return Mat4.mul(Mat4.mul(standMatrix(c, rider, scale), Mat4.move(0f, 0f, m.bounce)), Mat4.turnAround(V(0f, 0f, 0.3f), -m.pitch, LEFT))
    }

    private fun drawBike(program: Program, frame: Frame, rider: WorldRider, scale: Float) {
        val m = rider.motion
        val stand = standMatrix(frame.camera, rider, scale)
        val body = bodyMatrix(frame.camera, rider, scale)
        val steer = Mat4.turnAround(BikeModel.STEER_AT, m.steer, BikeModel.STEER_AXIS)
        val roll = Math.toDegrees(m.rolled / BikeModel.WHEEL_RADIUS % (2 * Math.PI)).toFloat()
        val duck = (m.speed / 30f).coerceIn(0f, 1f) * 2.5f - (if (m.braking) 1f else 0f)
        val parts = FloatArray(16 * BikeModel.PARTS)
        fun part(which: Int, matrix: FloatArray) = matrix.copyInto(parts, which * 16)
        part(BikeModel.BODY, body)
        part(BikeModel.STEER, Mat4.mul(body, steer))
        part(BikeModel.FRONT_WHEEL, Mat4.mul(Mat4.mul(stand, steer), Mat4.turnAround(BikeModel.FRONT_AXLE, roll, LEFT)))
        part(BikeModel.REAR_WHEEL, Mat4.mul(stand, Mat4.turnAround(BikeModel.REAR_AXLE, roll, LEFT)))
        val down = m.stands > 0.5f
        part(BikeModel.LEG_UP, if (down) GONE else body)
        part(BikeModel.LEG_DOWN, if (down) body else GONE)
        part(BikeModel.RIDER, Mat4.mul(body, Mat4.turnAround(BikeModel.HIP, duck, LEFT)))
        program.matrices("uParts", parts)
        bike.bind()
        count(0, bike.count) { bike.draw() }
    }

    private fun drawBikes(frame: Frame, scale: Float) {
        model.use()
        model.matrices("uTo", frame.camera.view)
        // Seen from far above, houses don't hide it.
        if (scale > 1.5f) GLES30.glDepthRangef(0f, 0.02f)
        for (rider in frame.riders) {
            if (!rider.motion.ready) continue
            model.set("uPaint", rider.paint[0], rider.paint[1], rider.paint[2])
            val night = frame.light.night
            model.set("uLights", 0.30f + 0.70f * night, if (rider.motion.braking) 1f else 0.10f + 0.25f * night, 0f, if (scale > 1.5f) 0.10f else 0f)
            drawBike(model, frame, rider, scale)
        }
        GLES30.glDepthRangef(0f, 1f)
    }

    private fun drawFlags(frame: Frame) {
        val c = frame.camera
        val tall = max(4.4f, 0.052f * c.height * c.pixel * c.distance)
        model.use()
        model.matrices("uTo", c.view)
        model.set("uPaint", 1f, 1f, 1f)
        model.set("uLights", 0f, 0f, 0f, 0.12f + 0.5f * frame.light.night)
        if (tall > 9f) GLES30.glDepthRangef(0f, 0.02f)
        fun flag(mesh: GpuMesh, x: Double, y: Double) {
            val e = c.east(x)
            val n = c.north(y)
            if (abs(e) > 200_000 || abs(n) > 200_000 || !c.sees(e - tall, n - tall, e + tall, n + tall, tall)) return
            // The cloth faces the camera, and lies back when it's looked at from above.
            val back = Mat4.turn(-(c.pitch - 35).coerceIn(0f, 50f), V(1f, 0f, 0f))
            val m = Mat4.mul(Mat4.mul(Mat4.move(e, n, 0f), Mat4.turn(-c.yaw - 14, UP)), Mat4.mul(back, Mat4.scale(tall)))
            val parts = FloatArray(16 * BikeModel.PARTS)
            for (k in 0 until BikeModel.PARTS) m.copyInto(parts, k * 16)
            model.matrices("uParts", parts)
            mesh.bind()
            count(0, mesh.count) { mesh.draw() }
        }
        for (rider in frame.riders) {
            val p = rider.path
            if (p.size == 0 || !rider.showLine) continue
            flag(startFlag, p.x[0], p.y[0])
            if (rider.finished && p.size > 1) flag(goalFlag, p.x[p.size - 1], p.y[p.size - 1])
        }
        GLES30.glDepthRangef(0f, 1f)
    }

    /** The lines ridden. [hidden]: only a hint of them where a house is in front. */
    private fun drawTrails(frame: Frame, hidden: Boolean, bikeScale: Float) {
        val c = frame.camera
        if (hidden && c.pitch > 80) return
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFuncSeparate(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA, GLES30.GL_ONE, GLES30.GL_ONE)
        if (hidden) {
            GLES30.glDepthFunc(GLES30.GL_GREATER)
            GLES30.glDepthMask(false)
        }
        trail.use()
        // From above the way matters more than the houses in front of it.
        val solid = if (hidden) 0.22f + 0.40f * above(c) else 0.92f
        for (rider in frame.riders) {
            if (!rider.showLine || rider.path.size < 2) continue
            val pieces = rider.pieces ?: TrailPieces(trailStrip).also { rider.pieces = it }
            pieces.update(rider.path, c)
            trail.set("uWidth", 0.17f * bikeScale.coerceAtMost(8f), 3.1f, rider.fullSpeed)
            if (rider.wholeLine && !hidden) {
                // What's still to come (in a replay): pale.
                trail.set("uBySpeed", 0f)
                trail.set("uColor", 0.75f, 0.78f, 0.82f, 0.55f)
                trail.set("uTo2", 1e9f)
                pieces.draw(trail, c, Double.MAX_VALUE, 0.02f) { count(0, it * 3) {} }
            }
            trail.set("uBySpeed", if (rider.bySpeed) 1f else 0f)
            trail.set("uColor", rider.line[0], rider.line[1], rider.line[2], solid)
            // It ends under the bike.
            val to = if (rider.motion.ready) rider.motion.along else rider.path.length
            pieces.draw(trail, c, to, 0.03f) { count(0, it * 3) {} }
            if (rider.motion.ready && to > rider.path.length) pieces.drawTip(trail, c, rider.path, rider.motion.x, rider.motion.y, 0.03f)
        }
        if (hidden) {
            GLES30.glDepthFunc(GLES30.GL_LEQUAL)
            GLES30.glDepthMask(true)
        }
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun drawDiscs(frame: Frame, scale: Float) {
        val c = frame.camera
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFuncSeparate(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA, GLES30.GL_ONE, GLES30.GL_ONE)
        disc.use()
        GLES30.glBindVertexArray(nothing[0])
        for (rider in frame.riders) {
            val m = rider.motion
            if (!m.ready) continue
            val e = c.east(m.x)
            val n = c.north(m.y)
            disc.set("uDisc", e, n, 0f)
            // How exact the position is, when that's worth knowing.
            val ring = rider.accuracy
            if (ring > 14 && ring > 2.5f * scale) {
                disc.set("uRing", 1f)
                disc.set("uAxes", ring, 0f, 0f, ring)
                disc.set("uInk", rider.line[0], rider.line[1], rider.line[2], 0.35f)
                GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
            }
            // No light gets under the bike.
            val fe = RidePath.east(m.heading)
            val fn = RidePath.north(m.heading)
            val side = Math.toRadians(m.lean.toDouble()).toFloat() * 0.5f * scale
            disc.set("uRing", 0f)
            disc.set("uDisc", e + fn * side, n - fe * side, 0f)
            disc.set("uAxes", fe * 1.35f * scale, fn * 1.35f * scale, fn * 0.55f * scale, -fe * 0.55f * scale)
            disc.set("uInk", 0f, 0f, 0f, 0.75f)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }
    }

    // ---------------------------------------------------------------- lights and signs

    private fun drawGlows(frame: Frame, visible: List<TileId>, scale: Float) {
        val c = frame.camera
        val night = frame.light.night
        val out = FloatList(256)
        fun light(x: Float, y: Float, z: Float, size: Float, r: Float, g: Float, b: Float, strength: Float) {
            out.add(x, y)
            out.add(z, size)
            out.add(r, g)
            out.add(b, strength)
        }
        for (rider in frame.riders) {
            if (!rider.motion.ready || scale > 4) continue
            val m = bodyMatrix(c, rider, scale)
            val front = Mat4.apply(m, BikeModel.HEADLIGHT)
            val back = Mat4.apply(m, BikeModel.TAILLIGHT)
            val ahead = (Mat4.apply(m, BikeModel.HEADLIGHT + V(1f, 0f, 0f)) - front).unit()
            val seen = ahead.dot((c.eye - front).unit())
            if (seen > 0.05f) light(front.x, front.y, front.z, (0.35f + 0.9f * night) * scale, 1f, .95f, .85f, (0.35f + 0.65f * night) * seen)
            val rear = (-seen).coerceAtLeast(0f)
            val strong = if (rider.motion.braking) 1f else 0.12f + 0.35f * night
            if (rear > 0.05f) light(back.x, back.y, back.z, (0.22f + 0.35f * strong) * scale, 1f, .10f, .05f, strong * rear)
        }
        if (night > 0.05f && c.eye.z < LAMPS_M * 2) {
            for (id in visible) {
                val t = tiles[id]?.takeIf { it.lampSpots.count > 0 } ?: continue
                val r = t.onto(c)
                val unit = (r[2] - r[0]) / (4096 * TileMesher.FINE)
                val data = t.lampSpots.data
                copyCells(t, c, t.lampSpots, 0, { x0, y0, x1, y1 -> c.distanceTo(x0, y0, x1, y1) < 900 && c.sees(x0, y0, x1, y1, 9f) }) { from, n ->
                    for (i in from until from + n) {
                        if (out.size > 8 * 900) break
                        val turn = Math.toRadians(-(data.get(i * 8 + 6).toInt() and 0xFF) * 360.0 / 256)
                        val x = r[0] + data.getShort(i * 8) * unit + 1.57f * kotlin.math.cos(turn).toFloat()
                        val y = r[3] - data.getShort(i * 8 + 2) * unit + 1.57f * kotlin.math.sin(turn).toFloat()
                        light(x, y, 7.9f, 1.5f, 1f, .68f, .36f, night * 0.8f)
                    }
                }
            }
        }
        if (out.size == 0) return
        glows.fill(direct(out.toArray()))
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFuncSeparate(GLES30.GL_ONE, GLES30.GL_ONE, GLES30.GL_ONE, GLES30.GL_ONE)
        GLES30.glDepthMask(false)
        glow.use()
        GLES30.glBindVertexArray(glowArray[0])
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, out.size / 8)
        calls++
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun drawSigns(signs: SignBatch, c: Camera) {
        val n = signs.upload()
        if (n == 0) return
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFuncSeparate(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA, GLES30.GL_ONE, GLES30.GL_ONE)
        sign.use()
        sign.set("uScreen", c.width.toFloat(), c.height.toFloat())
        signs.bind()
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, n)
        calls++
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    /**
     * A tile in the graphics chip's memory. Houses and trees only go there when they're near;
     * what's there needn't stay in the phone's memory too.
     */
    private class GpuTile(mesh: TileMesh) {
        val id = mesh.id
        val roadParts = mesh.roadParts
        val houseCells = mesh.buildingCells
        val tallest = mesh.tallest
        val treeSpots = mesh.trees
        val lampSpots = mesh.lamps
        val flat = GpuMesh.of(mesh.flat, TileMesher.FLAT_STRIDE, FLAT)
        val roads = GpuMesh.of(mesh.roads, TileMesher.ROAD_STRIDE, ROAD)
        val urban = Texture.values(TileMesher.URBAN, mesh.urban)
        private var waiting: Mesh? = mesh.buildings.takeIf { it.indexCount > 0 }
        private var houses: GpuMesh? = null
        private var trees: GpuBuffer? = null
        private var lamps: GpuBuffer? = null
        var near = false
        private var since = -1f
        /** New houses and trees rise from the ground: 0..1. */
        var grown = 0f
            private set

        fun grow(seconds: Float): Float {
            if (grown < 1f) {
                if (since < 0) since = seconds
                val t = ((seconds - since) / 0.8f).coerceIn(0f, 1f)
                grown = max(0.02f, t * t * (3 - 2 * t))
            }
            return grown
        }

        fun houses(): GpuMesh? {
            waiting?.let {
                houses = GpuMesh.of(it, TileMesher.HOUSE_STRIDE, HOUSE)
                waiting = null
            }
            return houses
        }

        fun trees(): GpuBuffer? = if (treeSpots.count == 0) null else trees ?: GpuBuffer(treeSpots.data).also { trees = it }
        fun lamps(): GpuBuffer? = if (lampSpots.count == 0) null else lamps ?: GpuBuffer(lampSpots.data).also { lamps = it }

        private val rectangle = FloatArray(4)

        /** Its edges in metres from the camera's point: west, south, east, north. */
        fun onto(c: Camera): FloatArray {
            rectangle[0] = c.east(id.west)
            rectangle[3] = c.north(id.north)
            rectangle[2] = c.east(id.west + id.size)
            rectangle[1] = c.north(id.north + id.size)
            return rectangle
        }

        fun place(program: Program, c: Camera, parts: Float) {
            program.set("uTile", c.east(id.west), c.north(id.north), (id.size * c.metres / 4096 / parts).toFloat(), id.z.toFloat())
        }

        fun delete() {
            flat.delete()
            roads.delete()
            urban.delete()
            houses?.delete()
            trees?.delete()
            lamps?.delete()
        }
    }

    companion object {
        private val UP = V(0f, 0f, 1f)
        private val FORWARD = V(1f, 0f, 0f)
        private val LEFT = V(0f, 1f, 0f)
        private val GONE = FloatArray(16).also { it[15] = 1f }
        /** From -1..1 to 0..1. */
        private val HALF = floatArrayOf(.5f, 0f, 0f, 0f, 0f, .5f, 0f, 0f, 0f, 0f, .5f, 0f, .5f, .5f, .5f, 1f)

        /** The lines between the squares of [bareGround], in units of at least 12 m. */
        private val BARE = listOf(1, 3, 9, 27, 81, 243, 729, 2187, 6561, 19683, 32767)

        /** Bikes are at least this part of the picture's height long. */
        private const val MIN_BIKE = 0.042f
        private const val LAMPS_M = 420f
        private const val FULL_TREES_M = 150f
        private const val SHADOWS_TO_M = 1400f
        /** How tall trees are: leafy, conifer, palm, bush. */
        private val TREE_M = floatArrayOf(8.5f, 12f, 9.5f, 1.9f)

        private val FLAT = listOf(Attribute(0, 2, GLES30.GL_SHORT, 0), Attribute(1, 1, GLES30.GL_UNSIGNED_INT, 4, whole = true))
        private val ROAD = listOf(
            Attribute(0, 2, GLES30.GL_SHORT, 0), Attribute(1, 3, GLES30.GL_BYTE, 4), Attribute(2, 1, GLES30.GL_UNSIGNED_BYTE, 7, whole = true),
            Attribute(3, 1, GLES30.GL_FLOAT, 8), Attribute(4, 4, GLES30.GL_UNSIGNED_BYTE, 12),
        )
        private val HOUSE = listOf(
            Attribute(0, 2, GLES30.GL_SHORT, 0), Attribute(1, 2, GLES30.GL_UNSIGNED_SHORT, 4), Attribute(2, 4, GLES30.GL_BYTE, 8),
            Attribute(3, 2, GLES30.GL_UNSIGNED_SHORT, 12), Attribute(4, 4, GLES30.GL_UNSIGNED_BYTE, 16),
        )
        private val MODEL = listOf(Attribute(0, 3, GLES30.GL_FLOAT, 0), Attribute(1, 4, GLES30.GL_BYTE, 12), Attribute(2, 4, GLES30.GL_UNSIGNED_BYTE, 16))
    }
}
