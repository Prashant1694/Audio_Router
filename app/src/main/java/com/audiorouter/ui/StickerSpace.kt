package com.audiorouter.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import com.audiorouter.ui.design.Springs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The room under the message box, which the keyboard and the sticker panel take in turns. The
 * panel is as high as the keyboard was, and each stays until the other covers it, so the message
 * box doesn't move when you change between them.
 */
@Stable
internal class StickerSpaceState(open: Boolean, height: Float) {
    var open by mutableStateOf(open)
        private set
    var height by mutableFloatStateOf(height)
        internal set
    /** How much of the panel shows, in pixels. */
    val shown = Animatable(if (open) height else 0f)
    /** The message box. */
    val field = FocusRequester()

    internal var scope: CoroutineScope? = null
    internal var focus: FocusManager? = null
    internal var keyboard: SoftwareKeyboardController? = null
    /** How far the keyboard reaches above the navigation bar now, in pixels. */
    internal var keyboardNow: () -> Int = { 0 }
    private var job: Job? = null

    fun show() {
        if (open) return
        val typing = keyboardNow() > height * 0.5f
        open = true
        focus?.clearFocus()
        move { if (typing) shown.snapTo(height) else shown.animateTo(height, Springs.spatial()) }
    }

    fun close() {
        if (!open) return
        open = false
        move { shown.animateTo(0f, Springs.spatial()) }
    }

    /** Back to the keyboard. */
    fun type() {
        field.requestFocus()
        keyboard?.show()
    }

    /** The message box was tapped: the keyboard is on its way. */
    fun typing() {
        if (!open) return
        open = false
        move {
            val covered = withTimeoutOrNull(700) { snapshotFlow { keyboardNow() }.first { it >= shown.value * 0.97f } } != null
            if (covered) shown.snapTo(0f) else shown.animateTo(0f, Springs.spatial())
        }
    }

    private fun move(block: suspend () -> Unit) {
        job?.cancel()
        job = scope?.launch { block() }
    }
}

/** How high the keyboard was last, in pixels, with the phone upright and lying: the panel is as high. */
private object KeyboardHeight {
    private val last = IntArray(2) { -1 }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("keyboard", Context.MODE_PRIVATE)

    /** 0: not known yet. */
    fun get(context: Context, lying: Boolean): Int {
        val i = if (lying) 1 else 0
        if (last[i] < 0) last[i] = prefs(context).getInt("height$i", 0)
        return last[i]
    }

    fun set(context: Context, lying: Boolean, px: Int) {
        if (px == get(context, lying)) return
        val i = if (lying) 1 else 0
        last[i] = px
        prefs(context).edit { putInt("height$i", px) }
    }
}

@Composable
internal fun rememberStickerSpace(key: String): StickerSpaceState {
    val context = LocalContext.current
    val density = LocalDensity.current
    val size = LocalWindowInfo.current.containerSize
    val window = size.height
    val lying = size.width > size.height
    fun fitting(): Float = with(density) {
        val keyboard = KeyboardHeight.get(context, lying)
        val wanted = if (keyboard > 0) keyboard.toFloat() else 300.dp.toPx()
        if (window > 0) wanted.coerceAtMost(window * 0.48f) else wanted
    }
    var open by rememberSaveable(key) { mutableStateOf(false) }
    val state = remember(key) { StickerSpaceState(open, fitting()) }
    state.scope = rememberCoroutineScope()
    state.focus = LocalFocusManager.current
    state.keyboard = LocalSoftwareKeyboardController.current
    val ime = WindowInsets.ime
    val nav = WindowInsets.navigationBars
    state.keyboardNow = { (ime.getBottom(density) - nav.getBottom(density)).coerceAtLeast(0) }
    LaunchedEffect(state) { snapshotFlow { state.open }.collect { open = it } }
    LaunchedEffect(state, window, density) {
        // The phone was turned: another height fits.
        state.height = fitting()
        if (state.open) state.shown.snapTo(state.height)
        snapshotFlow { state.keyboardNow() }.collectLatest { px ->
            delay(200) // (once it's all there)
            if (px > with(density) { 140.dp.toPx() }) {
                KeyboardHeight.set(context, lying, px)
                if (!state.open && state.shown.value == 0f) state.height = fitting()
            }
        }
    }
    return state
}

/** The message box ([content]) with the keyboard or the [stickers] below it. */
@Composable
internal fun StickerSpace(
    state: StickerSpaceState,
    modifier: Modifier = Modifier,
    /** Gets the room to leave for the navigation bar at its bottom. */
    stickers: @Composable (Dp) -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val nav = WindowInsets.navigationBars
    val ime = WindowInsets.ime
    val below = remember(nav, ime, state) { nav.add(PanelInsets(state)).union(ime) }
    BackHandler(enabled = state.open, onBack = state::close)
    Box(modifier) {
        Column(Modifier.windowInsetsPadding(below), content = content)
        val there by remember(state) { derivedStateOf { state.open || state.shown.value > 0.5f } }
        if (there) {
            val density = LocalDensity.current
            val bar = with(density) { nav.getBottom(density).toDp() }
            // (Clipped, and not counted in the size of the whole: it slides in from below.)
            Box(Modifier.matchParentSize().clipToBounds()) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .wrapContentHeight(Alignment.Bottom, unbounded = true)
                        .height(with(density) { state.height.toDp() } + bar)
                        .graphicsLayer { translationY = state.height - state.shown.value },
                ) { stickers(bar) }
            }
        }
    }
}

/** The room the panel takes, read when the screen is laid out (so opening it doesn't compose the chat anew). */
private class PanelInsets(private val state: StickerSpaceState) : WindowInsets {
    override fun getLeft(density: Density, layoutDirection: LayoutDirection) = 0
    override fun getTop(density: Density) = 0
    override fun getRight(density: Density, layoutDirection: LayoutDirection) = 0
    override fun getBottom(density: Density) = state.shown.value.roundToInt()
}
