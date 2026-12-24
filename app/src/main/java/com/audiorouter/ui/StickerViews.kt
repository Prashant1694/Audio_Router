package com.audiorouter.ui

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.LruCache
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.Animatable as Moving
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.audiorouter.R
import com.audiorouter.chat.ChatMessage
import com.audiorouter.chat.ChatText
import com.audiorouter.stickers.OwnStickers
import com.audiorouter.stickers.Sticker
import com.audiorouter.ui.design.BlurBehindWindow
import com.audiorouter.ui.design.HeroButton
import com.audiorouter.ui.design.Springs
import com.audiorouter.ui.design.springClick
import com.audiorouter.ui.theme.LocalEffects
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/** Sticker pictures for the lists: small, still, and the last few hundred kept in memory. */
internal object StickerThumbs {
    private val kept = object : LruCache<String, ImageBitmap>(14 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4 / 1024
    }
    // (A quick scroll asks for dozens at once: a few at a time, and drawing the screen goes first.)
    private val readers = Executors.newFixedThreadPool(3) { work ->
        Thread({
            Process.setThreadPriority(4 * Process.THREAD_PRIORITY_LESS_FAVORABLE)
            work.run()
        }, "sticker pictures")
    }.asCoroutineDispatcher()

    fun peek(hash: String, side: Int): ImageBitmap? = kept.get("$hash $side")

    suspend fun load(resolver: ContentResolver, hash: String, uri: Uri, side: Int): ImageBitmap? = peek(hash, side) ?: withContext(readers) {
        decode(resolver, uri, side)?.asImageBitmap()?.also { kept.put("$hash $side", it) }
    }

    private fun decode(resolver: ContentResolver, uri: Uri, side: Int): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val scale = side.toFloat() / max(info.size.width, info.size.height)
                if (scale < 1f) decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1), (info.size.height * scale).roundToInt().coerceAtLeast(1))
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= side) sample *= 2
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

/** A sticker standing still, for lists. */
@Composable
internal fun StickerThumb(hash: String, uri: Uri, description: String?, modifier: Modifier = Modifier, side: Dp = 80.dp) {
    val resolver = LocalContext.current.contentResolver
    val px = with(LocalDensity.current) { side.roundToPx() }
    val picture by produceState(StickerThumbs.peek(hash, px), hash, px) {
        if (value == null) value = StickerThumbs.load(resolver, hash, uri, px)
    }
    val shown = picture
    if (shown != null) {
        Image(shown, contentDescription = description, contentScale = ContentScale.Fit, modifier = modifier)
    } else {
        Box(modifier)
    }
}

@Composable
internal fun StickerThumb(sticker: Sticker, modifier: Modifier = Modifier, side: Dp = 80.dp) =
    StickerThumb(sticker.hash, remember(sticker.path) { Uri.fromFile(File(sticker.path)) }, stickerDescription(sticker), modifier, side)

internal fun stickerDescription(sticker: Sticker): String =
    listOfNotNull("Sticker", sticker.own?.let(OwnStickers::words) ?: sticker.emoji).joinToString(": ")

/**
 * A sticker in full, moving if it does. It moves for a while and then rests on its last picture
 * (a chat full of stickers would keep the phone busy); [round] starts it again.
 */
@Composable
internal fun StickerPicture(path: String, loopMs: Int, description: String?, modifier: Modifier = Modifier, round: Int = 0, playMs: Int = PLAY_MS) {
    val motion = LocalEffects.current.motion
    val resolver = LocalContext.current.contentResolver
    if (loopMs > 0 && motion && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val painter by produceState<Painter?>(null, path, round) {
            value = withContext(Dispatchers.IO) {
                try {
                    val drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(File(path)))
                    if (drawable is AnimatedImageDrawable) drawable.repeatCount = (ceil(playMs / loopMs.toDouble()).toInt() - 1).coerceIn(1, 60)
                    MovingPainter(drawable)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
        }
        val shown = painter
        if (shown != null) {
            Image(remember(shown) { shown }, contentDescription = description, contentScale = ContentScale.Fit, modifier = modifier)
            return
        }
    }
    // Still, or the moving one isn't ready yet.
    val hash = path.substringAfterLast('/').substringBeforeLast('.')
    val picture by produceState(StickerThumbs.peek(hash, FULL_PX), path) {
        if (value == null) value = StickerThumbs.load(resolver, hash, Uri.fromFile(File(path)), FULL_PX)
    }
    val shown = picture
    if (shown != null) Image(shown, contentDescription = description, contentScale = ContentScale.Fit, modifier = modifier) else Box(modifier)
}

private const val FULL_PX = 512
private const val PLAY_MS = 9_000

/** Draws a [drawable] that changes by itself (an animated picture) while it's on screen. */
private class MovingPainter(private val drawable: Drawable) : Painter(), RememberObserver {
    private var tick by mutableIntStateOf(0)
    private val handler = Handler(Looper.getMainLooper())
    private val callback = object : Drawable.Callback {
        override fun invalidateDrawable(who: Drawable) {
            tick++
        }

        override fun scheduleDrawable(who: Drawable, what: Runnable, at: Long) {
            handler.postAtTime(what, who, at)
        }

        override fun unscheduleDrawable(who: Drawable, what: Runnable) = handler.removeCallbacks(what, who)
    }

    override val intrinsicSize = Size(drawable.intrinsicWidth.toFloat(), drawable.intrinsicHeight.toFloat())

    override fun DrawScope.onDraw() {
        tick // (read, so a new picture draws again)
        drawable.setBounds(0, 0, size.width.roundToInt(), size.height.roundToInt())
        drawIntoCanvas { drawable.draw(it.nativeCanvas) }
    }

    override fun applyAlpha(alpha: Float): Boolean {
        drawable.alpha = (alpha * 255).roundToInt().coerceIn(0, 255)
        return true
    }

    override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
        drawable.colorFilter = colorFilter?.asAndroidColorFilter()
        return true
    }

    override fun onRemembered() {
        drawable.callback = callback
        drawable.setVisible(true, true)
        (drawable as? Animatable)?.start()
    }

    override fun onForgotten() {
        (drawable as? Animatable)?.stop()
        drawable.setVisible(false, false)
        drawable.callback = null
        handler.removeCallbacksAndMessages(drawable)
    }

    override fun onAbandoned() = onForgotten()
}

/** A sticker in the chat: no bubble, just the sticker. GIFs (from the keyboard) get round corners. */
@Composable
internal fun StickerBody(m: ChatMessage) {
    val file = m.media?.let(::File)?.takeIf { it.exists() }
    val gif = m.data.optBoolean("gif")
    val w = m.data.optInt("w", 512).coerceAtLeast(1)
    val h = m.data.optInt("h", 512).coerceAtLeast(1)
    val ratio = (w.toFloat() / h).coerceIn(0.5f, 2f)
    val side = if (gif) 208.dp else 156.dp
    val size = if (ratio >= 1f) Modifier.width(side) else Modifier.width(side * ratio)
    val words = ChatText.stickerWords(m) ?: m.data.optString("emoji").ifEmpty { null }
    when {
        file != null -> StickerPicture(
            file.path,
            m.data.optInt("loop"),
            description = listOfNotNull(if (gif) "GIF" else "Sticker", words).joinToString(": "),
            modifier = size
                .aspectRatio(ratio)
                .then(if (gif) Modifier.clip(RoundedCornerShape(20.dp)) else Modifier),
        )
        m.mediaPending -> Box(
            size
                .aspectRatio(ratio)
                .padding(10.dp)
                .clip(RoundedCornerShape(28.dp))
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
            contentAlignment = Alignment.Center,
        ) { CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.dp) }
        else -> Text(
            if (gif) "GIF no longer available" else "Sticker no longer available",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

/** One sticker, big, over the blurred screen, with what can be done with it. Tap beside it to close. */
@Composable
internal fun StickerViewer(
    sticker: Sticker,
    liked: Boolean,
    onLike: (Boolean) -> Unit,
    onClose: () -> Unit,
    /** Null: nowhere to send it from here. */
    onSend: (() -> Unit)? = null,
    actions: @Composable () -> Unit = {},
) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BlurBehindWindow(radius = 36.dp)
        val shown = remember { Moving(0f) }
        LaunchedEffect(Unit) { shown.animateTo(1f, Springs.bouncy()) }
        val opened = remember { SystemClock.uptimeMillis() }
        var round by remember { mutableIntStateOf(0) }
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = shown.value.coerceIn(0f, 1f) }
                .background(Color.Black.copy(alpha = 0.6f))
                .pointerInput(Unit) { detectTapGestures { if (SystemClock.uptimeMillis() - opened > 250) onClose() } },
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
                val ratio = (sticker.width.toFloat() / sticker.height).coerceIn(0.4f, 2.5f)
                StickerPicture(
                    sticker.path,
                    sticker.loopMs,
                    stickerDescription(sticker),
                    Modifier
                        .width(if (ratio >= 1f) 280.dp else 280.dp * ratio)
                        .aspectRatio(ratio)
                        .graphicsLayer {
                            scaleX = 0.7f + 0.3f * shown.value
                            scaleY = 0.7f + 0.3f * shown.value
                        }
                        .pointerInput(Unit) { detectTapGestures { round++ } },
                    round = round,
                    playMs = 20_000,
                )
                if (onSend != null) HeroButton("Send", icon = R.drawable.ic_send, onClick = onSend)
                ViewerAction(if (liked) "Remove from favourites" else "Add to favourites", R.drawable.ic_star) { onLike(!liked) }
                actions()
            }
        }
    }
}

/** A quiet action under the big sticker, white on the dimmed screen. */
@Composable
internal fun ViewerAction(text: String, @DrawableRes icon: Int, onClick: () -> Unit) {
    Row(
        Modifier
            .springClick(
                pressed = 0.95f,
                surface = Modifier
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.16f)),
                onClick = onClick,
            )
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = Color.White, maxLines = 1)
    }
}
