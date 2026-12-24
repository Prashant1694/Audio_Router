package com.audiorouter.world

import com.audiorouter.ride.track.TrackPoint
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Which moment of a ride is shown. */
internal class PlayClock {
    /** Set for a finished ride being played: that moment. Null: live. */
    var replay: Long? = null
    /** How many times faster than it was ridden. */
    var rate = 1f
    /** The replay stands still. */
    var paused = false

    /** When points came in, and what time they were from: newest last. */
    private val heard = ArrayDeque<LongArray>()
    private var shown = Double.NaN
    private var from = 0L

    /** A point from [t] arrived at [now] (this phone's clock; the other's may be wrong by any amount). */
    fun heard(t: Long, now: Long) {
        heard.addLast(longArrayOf(t, now))
        while (heard.size > 24) heard.removeFirst()
    }

    /**
     * The moment to show at [now]: a little in the past, so that the next position is usually
     * there already. How little depends on how regularly they come in.
     */
    fun at(now: Long): Long {
        replay?.let { return it }
        if (heard.isEmpty()) return 0
        val offset = heard.maxOf { it[0] - it[1] }
        var wait = 1_100L
        for (i in 1 until heard.size) {
            val step = heard[i][0] - heard[i - 1][0]
            // Standing still, points are rare: that says nothing about the connection.
            if (step in 1..4_500) wait = max(wait, step + (offset - (heard[i][0] - heard[i][1])) + 120)
        }
        val goal = (now + offset - min(wait, 5_000L)).toDouble()
        val dt = (now - from).toDouble()
        from = now
        shown = if (shown.isNaN() || abs(goal - shown) > 9_000 || dt > 2_000 || dt < 0) {
            goal
        } else {
            // Never stops or jumps: it runs a little faster or slower until it's right.
            shown + dt + (goal - shown - dt).coerceIn(-0.25 * dt, 0.25 * dt)
        }
        return shown.toLong()
    }

    fun reset() {
        heard.clear()
        shown = Double.NaN
    }
}

/** A rider in the world with the line ridden. */
internal class WorldRider(val id: String, roads: RoadFinder) {
    val path = RidePath(roads)
    val motion = RiderMotion(path)
    val clock = PlayClock()
    var name = ""
    /** The colour of the bike and suit, and of the line. */
    var paint = Palette.linear(0xE8622A)
    var line = Palette.linear(0xF26B21)
    var color = 0xF26B21
    /** How exact the position is, in metres. */
    var accuracy = 0f
    var showLine = true
    /** The whole ride's line, not only as far as it's shown (in a replay). */
    var wholeLine = false
    /** The line shows how fast it was, in the colours of [SpeedRamp]: the last one at [fullSpeed] (m/s). */
    var bySpeed = false
    var fullSpeed = 25f
    /** The ride is over: a second flag at its end. */
    var finished = false
    var pieces: TrailPieces? = null

    /** No news for a while. */
    val stale: Boolean get() = !finished && clock.replay == null && motion.late > 20_000
}

/** What the screen shows about the followed rider, a few times a second. */
data class WorldInfo(
    val speedMps: Float = 0f,
    val road: String? = null,
    /** The map was pushed away from the rider, or turned. */
    val away: Boolean = false,
    /** No map could be loaded: no internet. */
    val offline: Boolean = false,
    /** The compass direction at the top of the picture. */
    val yaw: Float = 0f,
    /** Milliseconds since the last position. */
    val late: Long = 0,
    /** Where that is: "Chaillot, Paris". */
    val place: String? = null,
    /** Which way the rider goes, in compass degrees. */
    val heading: Float = 0f,
)

/**
 * The 3D map with its riders: which pieces of the map are needed, where everyone is by now and
 * what the camera does. It belongs to the thread that draws; everybody else uses [post].
 */
internal class World(source: TileBytes, painter: SignPainter, private var quality: Int = 0, private val onInfo: (WorldInfo) -> Unit = {}) {
    val camera = CameraRig()
    private val roads = Roads()
    private val store = TileStore(source)
    private var renderer: WorldRenderer? = null
    private val signs = SignBatch(painter)
    private val whereabouts = Whereabouts(source)
    private val riders = LinkedHashMap<String, WorldRider>()
    private var focusId: String? = null
    private val todo = ConcurrentLinkedQueue<World.() -> Unit>()

    /** The time whose light is shown; null: now. */
    var lightAt: Long? = null
        set(value) {
            field = value
            lightIn = 0f
        }
    /** How much of the picture's height is covered at the top and at the bottom, and of its width on the left. */
    var coveredTop = 0f
    var coveredBottom = 0f
    var coveredLeft = 0f
    /** Buttons lying on the picture, which names keep away from: left, top, right, bottom, as parts of it. */
    var buttons: FloatArray? = null

    private val held = HashMap<TileId, Held>()
    private var labels: List<MapLabel> = emptyList()
    private var labelsStale = true
    private var seconds = 0f
    private var tick = 0L
    private var infoIn = 0f
    private var placeIn = 0f
    private var place: String? = null
    private var light: Light? = null
    private var lightIn = 0f
    private var dry = 0f

    /** A tile in use: what it costs, when it was last seen, its names. */
    private class Held(val bytes: Int, val labels: List<MapLabel>) {
        var used = 0L
    }

    // ---------------------------------------------------------------- from any thread

    /** Runs [what] before the next picture, on the drawing thread. */
    fun post(what: World.() -> Unit) {
        todo.add(what)
    }

    // ---------------------------------------------------------------- on the drawing thread

    fun rider(id: String): WorldRider = riders.getOrPut(id) { WorldRider(id, roads) }

    fun focus(id: String?) {
        focusId = id
    }

    /** New points of a rider's line. [now]: when they came in, for a live ride. */
    fun ride(id: String, points: List<TrackPoint>, now: Long) {
        val r = rider(id)
        val newest = r.path.lastTime
        r.path.append(points)
        points.lastOrNull()?.let {
            if (it.t > newest) r.clock.heard(it.t, now)
            if (!it.acc.isNaN()) r.accuracy = it.acc
        }
    }

    fun remove(id: String) {
        riders.remove(id)?.let { renderer?.forget(it) }
        if (focusId == id) focusId = null
    }

    /** The graphics chip is ready (again): nothing of before is left there. */
    fun start(): WorldRenderer {
        held.keys.forEach(store::forget)
        held.clear()
        riders.values.forEach { it.pieces = null }
        signs.reset(gone = true)
        labelsStale = true
        return WorldRenderer().also {
            it.start()
            renderer = it
        }
    }

    fun close() {
        store.close()
        whereabouts.close()
    }

    private var onPosed: (() -> Unit)? = null
    private var posedFor = 0f
    /** A picture is being taken: everything is drawn as well as it can be, however long that takes. */
    var posing = false
        private set

    /** Shows the whole way at once, with north at the top. [onReady]: the map of it is there and drawn. */
    fun pose(onReady: () -> Unit) {
        camera.turntable = false
        camera.show(CameraRig.Mode.ROUTE)
        camera.jump()
        posing = true
        posedFor = 0f
        onPosed = onReady
    }

    /** Goes on turning slowly around the way. */
    fun endPose() {
        posing = false
        onPosed = null
        camera.turntable = true
    }

    private fun posed(dt: Float) {
        val ready = onPosed ?: return
        posedFor += min(dt, 0.1f)
        // The names need a moment to appear. Without internet there's nothing to wait for.
        if (posedFor > POSE_S && (store.settled || store.offline) || posedFor > MOST_POSE_S) {
            onPosed = null
            ready()
        }
    }

    /** The picture has another size: the names are painted anew. */
    fun repaintSigns() = signs.reset()

    /** Everything in view has arrived. */
    val settled: Boolean get() = store.settled

    fun slower() {
        quality = min(quality + 1, Quality.STEPS.size - 1)
    }

    val qualityStep: Int get() = if (posing) 0 else quality

    /** Does what other threads have asked for since the last picture. */
    internal fun catchUp() {
        while (true) (todo.poll() ?: break)(this)
    }

    /** Draws the next picture: [now] on the clock, [dt] seconds after the last one. */
    fun frame(now: Long, dt: Float, width: Int, height: Int) {
        val renderer = renderer ?: return
        catchUp()
        seconds = (seconds + dt) % 4096
        tick = now

        val focus = riders[focusId]
        store.take()?.let { ready ->
            val mesh = ready.mesh
            renderer.add(mesh)
            held[mesh.id] = Held(mesh.bytes, mesh.labels).also { it.used = now }
            if (ready.roads != null) {
                roads.add(mesh.id, ready.roads)
                for (r in riders.values) r.path.roadsChanged(mesh.id.west, mesh.id.north, mesh.id.size)
            }
            labelsStale = true
        }
        for (r in riders.values) r.motion.update(r.clock.at(now), dt, live = r.clock.replay == null && !r.finished, rate = if (r.clock.paused) 0f else r.clock.rate)
        camera.pace = focus?.clock?.rate ?: 1f

        val free = 1 - coveredTop - coveredBottom
        camera.update(dt, focus?.motion, box(focus), width.toFloat() / height.coerceAtLeast(1), free, 1 - coveredLeft)
        val view = camera.camera(width, height, coveredBottom - coveredTop, coveredLeft)
        val visible = choose(view, now)
        relight(view, now, dt)
        labelAll(view, focus, dt)
        renderer.draw(Frame(view, light!!, seconds, dry, riders.values.toList(), focus, Quality.STEPS[qualityStep], signs, coveredM), visible)
        clean(now)
        tell(focus, dt)
        posed(dt)
    }

    /** The box around all lines (or the followed rider's). */
    private fun box(focus: WorldRider?): DoubleArray? {
        val all = (if (focus != null) listOf(focus) else riders.values.toList()).filter { it.path.count > 0 }
        if (all.isEmpty()) return null
        return doubleArrayOf(all.minOf { it.path.box[0] }, all.minOf { it.path.box[1] }, all.maxOf { it.path.box[2] }, all.maxOf { it.path.box[3] })
    }

    private fun relight(c: Camera, now: Long, dt: Float) {
        lightIn -= dt
        if (light != null && lightIn > 0) return
        lightIn = if (lightAt != null) 0.1f else 5f
        val lat = Mercator.lat(c.y)
        val lng = Mercator.lng(c.x)
        light = Light.at(lightAt ?: now, lat, lng)
        dry = Palette.dryness(lat, lng)
    }

    // ---------------------------------------------------------------- which pieces of the map

    private val visible = LinkedHashSet<TileId>()
    private var coveredM = 0f
    private val wanted = ArrayList<Pair<TileId, Float>>()

    /** Picks the tiles for this view and asks for those that aren't there. Returns the ones to draw. */
    private fun choose(c: Camera, now: Long): List<TileId> {
        visible.clear()
        wanted.clear()
        // Low above the ground, what's far away is a thin line at the horizon: not worth the data.
        val most = min(max(2_600f, c.eye.z * 600), 32_000 + c.eye.z * 6)
        coveredM = most
        visit(TileId(0, 0, 0), c, most)
        // The ground under the rider comes first even if the camera looks elsewhere.
        riders[focusId]?.motion?.takeIf { it.ready && c.distance < 5_000 }?.let { m ->
            wanted += TileId.at(m.x, m.y, TileId.MAX_Z) to -1f
            val ahead = 700 / c.metres
            wanted += TileId.at(m.x + RidePath.east(m.heading) * ahead, m.y - RidePath.north(m.heading) * ahead, TileId.MAX_Z) to 400f
        }
        store.want(wanted.sortedBy { it.second }.map { it.first }.distinct().take(MOST_TILES))
        for (id in visible) held[id]?.used = now
        for ((id, _) in wanted) held[id]?.used = now
        return visible.sortedBy { it.z }
    }

    private fun visit(id: TileId, c: Camera, most: Float) {
        val x0 = c.east(id.west)
        val x1 = c.east(id.west + id.size)
        val y1 = c.north(id.north)
        val y0 = c.north(id.north + id.size)
        val d = c.distanceTo(x0, y0, x1, y1)
        if (d > most || !c.sees(x0, y0, x1, y1, 40f)) return
        if (id.z < TileId.MAX_Z && x1 - x0 > d * DETAIL) {
            for (child in id.children()) visit(child, c, most)
            return
        }
        wanted += id to d
        if (id in held) {
            visible += id
            return
        }
        // Not there yet: something coarser, or what's there of its parts.
        var up = id.parent
        while (up != null && up !in held) up = up.parent
        if (up != null) visible += up else coveredM = 0f
        if (id.z < TileId.MAX_Z) for (child in id.children()) {
            if (child in held) visible += child else if (child.z < TileId.MAX_Z) child.children().filterTo(visible) { it in held }
        }
    }

    /** Lets go of tiles that weren't seen for a while. */
    private fun clean(now: Long) {
        var bytes = held.values.sumOf { it.bytes.toLong() }
        if (bytes < KEEP_BYTES && held.size < KEEP_TILES) return
        for ((id, h) in held.entries.sortedBy { it.value.used }.map { it.key to it.value }) {
            if ((bytes < KEEP_BYTES && held.size < KEEP_TILES) || now - h.used < 1500) break
            bytes -= h.bytes
            held -= id
            roads.remove(id)
            renderer?.remove(id)
            store.forget(id)
            labelsStale = true
        }
    }

    private fun labelAll(c: Camera, focus: WorldRider?, dt: Float) {
        if (labelsStale) {
            labelsStale = false
            labels = held.values.flatMap { it.labels }
        }
        val scale = renderer?.scaleOf(c) ?: 1f
        val tags = riders.values.filter { it.motion.ready && it.name.isNotEmpty() && (it !== focus || c.distance > 60) }.map {
            SignBatch.Tag(it.name, it.color, V(c.east(it.motion.x), c.north(it.motion.y), 1.9f * scale))
        }
        val bikes = riders.values.filter { it.motion.ready }.map { SignBatch.Keep(V(c.east(it.motion.x), c.north(it.motion.y), 0f), 1.1f * scale) }
        signs.layout(c, labels, tags, dt, coveredTop, coveredBottom, coveredLeft, bikes, buttons)
    }

    private fun tell(focus: WorldRider?, dt: Float) {
        infoIn -= dt
        if (infoIn > 0) return
        infoIn = 0.2f
        val m = focus?.motion?.takeIf { it.ready }
        placeIn -= 0.2f
        if (placeIn <= 0) {
            place = m?.let { whereabouts.at(it.x, it.y, tick)?.full }
            placeIn = if (place == null) 0.4f else 2f
        }
        onInfo(
            WorldInfo(
                speedMps = m?.speed ?: 0f,
                road = m?.let { roads.nameAt(it.x, it.y, it.heading) },
                away = camera.free,
                offline = store.offline,
                yaw = camera.heading,
                late = m?.late ?: 0,
                place = place,
                heading = m?.heading ?: 0f,
            ),
        )
    }

    companion object {
        /** A tile is split when it's wider than this many times its distance. */
        private const val DETAIL = 0.9f
        private const val MOST_TILES = 40
        private const val KEEP_TILES = 60
        private const val POSE_S = 0.7f
        private const val MOST_POSE_S = 4f
        private const val KEEP_BYTES = 110L * 1024 * 1024
    }
}
