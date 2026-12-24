package com.audiorouter.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.audiorouter.Graph
import com.audiorouter.ride.track.RideLine
import com.audiorouter.ride.track.TrackPoint
import com.audiorouter.world.CameraRig
import com.audiorouter.world.Palette
import com.audiorouter.world.World
import com.audiorouter.world.WorldInfo
import com.audiorouter.world.WorldView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/** Someone on the 3D map with the way ridden so far. */
internal data class MapRider(
    val id: String,
    val name: String,
    val line: RideLine,
    val color: Color,
    /** The ride is over: a flag marks where. */
    val finished: Boolean = false,
)

/** What a 3D map shows and tells. Each of its values changes by itself, so only what shows it is drawn anew. */
@Stable
internal class WorldMapState(mode: CameraRig.Mode = CameraRig.Mode.RIDE) {
    /** The followed rider's speed as the picture shows it, in metres per second. */
    var speed by mutableFloatStateOf(0f)
        private set
    var road by mutableStateOf<String?>(null)
        private set
    /** "Chaillot, Paris". */
    var place by mutableStateOf<String?>(null)
        private set
    /** Which way they ride, in compass degrees (rounded). */
    var heading by mutableFloatStateOf(0f)
        private set
    /** The map was pushed away from the rider. */
    var away by mutableStateOf(false)
        private set
    /** There's no map here for want of internet. */
    var offline by mutableStateOf(false)
        private set
    /** Milliseconds since the last position, in steps of a second. */
    var late by mutableLongStateOf(0L)
        private set
    /** This phone can't draw in 3D. */
    var failed by mutableStateOf(false)
        internal set
    var mode by mutableStateOf(mode)
        private set

    private var view: WorldView? = null
    private val waiting = ArrayList<World.() -> Unit>()

    fun show(to: CameraRig.Mode) {
        mode = to
        post { camera.show(to) }
    }

    /** Back to the rider. */
    fun recenter() = post { camera.recenter() }

    /** Does something with the map before its next picture (as soon as there is one). */
    fun post(what: World.() -> Unit) {
        view?.world?.post(what) ?: waiting.add(what)
    }

    private var clear = floatArrayOf()

    /** Names on the map keep away from these buttons. The map fills the screen. */
    internal fun keepClear(buttons: LayoutCoordinates) {
        if (!buttons.isAttached) return
        val all = buttons.findRootCoordinates().size
        val b = buttons.boundsInRoot()
        val parts = floatArrayOf(b.left / all.width, b.top / all.height, b.right / all.width, b.bottom / all.height)
        if (parts.contentEquals(clear)) return
        clear = parts
        post { this.buttons = parts }
    }

    internal fun attach(to: WorldView) {
        view = to
        val first = mode
        to.world.post { camera.show(first) }
        waiting.forEach(to.world::post)
        waiting.clear()
    }

    internal fun detach() {
        view = null
    }

    /** The middle of what isn't covered, as a part of the height. */
    var middle = 0.5f
        internal set
    /** A picture is being taken: the map is drawn even if it's covered. */
    internal var posing by mutableStateOf(false)
        private set

    /** A picture of the whole way, with north at the top and everything on it. Null if this phone can't draw it. */
    suspend fun wholeWay(): Bitmap? {
        if (view == null || failed) return null
        posing = true
        try {
            val there = CompletableDeferred<Unit>()
            post { pose { there.complete(Unit) } }
            withTimeoutOrNull(6_000) { there.await() }
            delay(120) // until it's on the screen
            return view?.takeIf { it.isAvailable && !failed }?.bitmap
        } finally {
            posing = false
            post { endPose() }
        }
    }

    internal fun take(info: WorldInfo) {
        speed = info.speedMps
        road = info.road
        place = info.place
        heading = Math.floorMod((info.heading / 5).toInt() * 5, 360).toFloat()
        away = info.away
        offline = info.offline
        late = info.late / 1000 * 1000
    }
}

/** A picture instead of the 3D map, for looking at screens on the computer. */
internal val LocalMapPicture = staticCompositionLocalOf<ImageBitmap?> { null }

/**
 * The 3D map with [riders]; the camera stays with [focus]. [coveredTop], [coveredBottom] and
 * [coveredLeft]: the pixels at the edges that lie under something else, so the rider isn't hidden there.
 */
@Composable
internal fun WorldMap(
    state: WorldMapState,
    riders: List<MapRider>,
    focus: String?,
    modifier: Modifier = Modifier,
    coveredTop: Int = 0,
    coveredBottom: Int = 0,
    coveredLeft: Int = 0,
    interactive: Boolean = true,
    /** The points don't come in live: it's a finished ride. */
    past: Boolean = false,
    /** False while something covers it: it isn't drawn then. */
    running: Boolean = true,
    onTap: () -> Unit = {},
) {
    val picture = LocalMapPicture.current
    if (picture != null) {
        Image(picture, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier.fillMaxSize())
        return
    }
    if (state.failed) {
        FlatMap(riders, focus, modifier)
        return
    }
    val context = LocalContext.current
    val view = remember { WorldView(context, Graph.mapTiles, onInfo = state::take, onFail = { state.failed = true }).also(state::attach) }
    DisposableEffect(view) {
        onDispose {
            state.detach()
            view.close()
        }
    }
    val drawn = running || state.posing
    LifecycleStartEffect(view, drawn) {
        view.active = drawn
        onStopOrDispose { view.active = false }
    }
    var size by remember { mutableStateOf(IntSize.Zero) }
    AndroidView(
        factory = { view },
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { size = it }
            .semantics { contentDescription = "Map" },
        update = {
            it.interactive = interactive
            it.onTap = onTap
        },
    )
    LaunchedEffect(coveredTop, coveredBottom, coveredLeft, size) {
        if (size.height == 0 || size.width == 0) return@LaunchedEffect
        val top = (coveredTop.toFloat() / size.height).coerceIn(0f, 0.6f)
        val bottom = (coveredBottom.toFloat() / size.height).coerceIn(0f, 0.7f)
        val left = (coveredLeft.toFloat() / size.width).coerceIn(0f, 0.6f)
        state.middle = (top + 1 - bottom) / 2
        state.post {
            this.coveredTop = top
            this.coveredBottom = bottom
            this.coveredLeft = left
        }
    }
    LaunchedEffect(focus) { state.post { focus(focus) } }
    for (rider in riders) key(rider.id) {
        LaunchedEffect(rider.name, rider.color, rider.finished) {
            val rgb = rider.color.toArgb() and 0xFFFFFF
            state.post {
                rider(rider.id).apply {
                    name = rider.name
                    paint = Palette.linear(rgb)
                    line = Palette.linear(rgb)
                    color = rgb
                    finished = rider.finished
                }
            }
        }
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(rider.line, lifecycle) {
            var sent = 0
            // Nothing piles up while nobody looks: what was missed comes at once.
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                rider.line.totals.collect {
                    val new = rider.line.from(sent)
                    if (new.isEmpty()) return@collect
                    sent += new.size
                    val now = System.currentTimeMillis()
                    state.post { ride(rider.id, new, if (past) 0L else now) }
                }
            }
        }
        DisposableEffect(Unit) { onDispose { state.post { remove(rider.id) } } }
    }
}

/** Whose map it is: this has to be on every picture of it. */
@Composable
internal fun MapCredit(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Text(
        "OpenFreeMap © OpenMapTiles, data from OpenStreetMap",
        style = MaterialTheme.typography.labelSmall,
        color = Color.White.copy(alpha = 0.85f),
        maxLines = 1,
        modifier = modifier
            .clip(CircleShape)
            .clickable(onClickLabel = "Copyright") { context.openWeb("https://www.openstreetmap.org/copyright") }
            .background(Color.Black.copy(alpha = 0.32f))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/** The lines alone on plain ground, for phones that can't draw the 3D map. */
@Composable
private fun FlatMap(riders: List<MapRider>, focus: String?, modifier: Modifier) {
    val lines = riders.map { rider ->
        val totals by rider.line.totals.collectAsState()
        remember(rider.line, totals.points) { rider.line.all() }
    }
    val dark = Color(0xFF1B2430)
    Box(modifier.fillMaxSize().background(dark)) {
        Canvas(Modifier.fillMaxSize().padding(48.dp)) {
            val all = lines.flatten()
            if (all.isEmpty()) return@Canvas
            val shrink = cos(Math.toRadians(all.first().lat))
            val west = all.minOf { it.lng } * shrink
            val east = all.maxOf { it.lng } * shrink
            val south = all.minOf { it.lat }
            val north = all.maxOf { it.lat }
            // At least a few hundred metres, so standing still isn't blown up to a zigzag.
            val k = min(size.width / max(east - west, 0.004), size.height / max(north - south, 0.004)).toFloat()
            fun at(p: TrackPoint) = Offset(
                size.width / 2 + ((p.lng * shrink - (west + east) / 2) * k).toFloat(),
                size.height / 2 - ((p.lat - (south + north) / 2) * k).toFloat(),
            )
            riders.forEachIndexed { i, rider ->
                val points = lines[i]
                if (points.isEmpty()) return@forEachIndexed
                val path = Path()
                points.forEachIndexed { n, p -> at(p).let { if (n == 0) path.moveTo(it.x, it.y) else path.lineTo(it.x, it.y) } }
                drawPath(path, rider.color, style = Stroke(5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawCircle(Color.White, 5.dp.toPx(), at(points.first()))
                val now = at(points.last())
                drawCircle(Color.White, (if (rider.id == focus) 11 else 9).dp.toPx(), now)
                drawCircle(rider.color, (if (rider.id == focus) 8 else 6).dp.toPx(), now)
            }
        }
    }
}
