package com.audiorouter.ui

import android.content.Context
import android.content.pm.ShortcutInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.audiorouter.APP_NAME
import com.audiorouter.Graph
import com.audiorouter.R
import com.audiorouter.chat.ChatSummary
import com.audiorouter.chat.Contact
import com.audiorouter.ui.theme.avatarColor
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The shortcuts on the app's icon (long-press it): "Start ride mode", then the people you talk
 * to most, favourites first, each opening their chat. Chats with a notification also get a
 * conversation shortcut, so Android shows them as conversations (Android 11 and later).
 */
object AppShortcuts {
    private const val TAG = "AudioRouter"
    private const val RIDE_ID = "ride"
    private const val CHAT_PREFIX = "chat:"
    private const val MAX_PEOPLE = 3
    private const val RIDE_COLOR = 0xFF3B63D6.toInt()

    /** What a person's shortcut shows: when this changes, the shortcut is made again. */
    private data class Pick(val uid: String, val name: String)

    /** Conversation shortcuts pushed since the app started (uid to name), so each is pushed once. */
    private val pushed = HashMap<String, String>()

    /** Keeps the shortcuts in step with your contacts. Once, at startup. */
    fun watch(context: Context, scope: CoroutineScope) {
        val app = context.applicationContext
        scope.launch {
            Graph.chats.summaries
                // Not loaded yet (null) while signed in: wait, rather than drop everyone's shortcut.
                .map { list -> if (list == null && Graph.account.isSignedIn) null else pick(list.orEmpty()) }
                .filterNotNull()
                // The same people in another order: leave the shortcuts be (Android limits how often they change).
                .distinctUntilChanged { a, b -> a.toSet() == b.toSet() }
                .collect { people ->
                    withContext(Dispatchers.Default) {
                        runCatching { publish(app, people) }.onFailure { Log.w(TAG, "Couldn't update the shortcuts", it) }
                    }
                }
        }
    }

    /** Before showing [contact]'s message notification: their conversation shortcut, or null if it couldn't be made. */
    fun conversation(context: Context, contact: Contact): ShortcutInfoCompat? = runCatching {
        val shortcut = personShortcut(context, Pick(contact.uid, contact.name), rank = MAX_PEOPLE + 1)
        synchronized(pushed) {
            if (pushed[contact.uid] != contact.name) {
                ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)
                pushed[contact.uid] = contact.name
            }
        }
        shortcut
    }.onFailure { Log.w(TAG, "Couldn't make the conversation shortcut", it) }.getOrNull()

    /** Signing out: no one's shortcuts stay behind. */
    fun clear(context: Context) {
        runCatching {
            val ids = ShortcutManagerCompat.getShortcuts(
                context,
                ShortcutManagerCompat.FLAG_MATCH_DYNAMIC or ShortcutManagerCompat.FLAG_MATCH_CACHED,
            ).map { it.id }.filter { it.startsWith(CHAT_PREFIX) }
            ShortcutManagerCompat.removeLongLivedShortcuts(context, ids)
            ShortcutManagerCompat.disableShortcuts(context, ids, "You signed out of $APP_NAME on this phone.")
            synchronized(pushed) { pushed.clear() }
        }.onFailure { Log.w(TAG, "Couldn't remove the shortcuts", it) }
    }

    private fun pick(list: List<ChatSummary>): List<Pick> =
        list.asSequence()
            .filter { !it.contact.removed }
            .sortedWith(compareByDescending<ChatSummary> { it.contact.favourite }.thenByDescending { it.activityAt })
            .take(MAX_PEOPLE)
            .map { Pick(it.contact.uid, it.contact.name) }
            .toList()

    private fun publish(context: Context, people: List<Pick>) {
        // Launchers show about four; ride mode takes the first place.
        val room = (ShortcutManagerCompat.getMaxShortcutCountPerActivity(context) - 1).coerceAtLeast(0)
        val wanted = people.take(room)
        // Already there (the app started again): don't spend one of Android's updates on it.
        val current = ShortcutManagerCompat.getDynamicShortcuts(context)
        val same = current.any { it.id == RIDE_ID } &&
            current.filter { it.id.startsWith(CHAT_PREFIX) && it.rank in 1..MAX_PEOPLE }
                .map { Pick(it.id.removePrefix(CHAT_PREFIX), it.longLabel?.toString().orEmpty()) }
                .toSet() == wanted.map { it.copy(name = it.name.take(LONG_LABEL_MAX)) }.toSet()
        if (!same) {
            val shortcuts = buildList {
                add(rideShortcut(context))
                wanted.forEachIndexed { i, p -> add(personShortcut(context, p, rank = i + 1)) }
            }
            ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
        }
        synchronized(pushed) {
            pushed.clear()
            wanted.forEach { pushed[it.uid] = it.name }
        }
    }

    private fun rideShortcut(context: Context): ShortcutInfoCompat =
        ShortcutInfoCompat.Builder(context, RIDE_ID)
            .setShortLabel("Start ride")
            .setLongLabel("Start ride mode")
            .setIcon(glyphIcon(context, R.drawable.ic_ride, RIDE_COLOR))
            .setIntent(MainActivity.startRideIntent(context))
            .setRank(0)
            .build()

    private fun personShortcut(context: Context, p: Pick, rank: Int): ShortcutInfoCompat {
        val first = p.name.trim().substringBefore(' ').ifEmpty { p.name }
        return ShortcutInfoCompat.Builder(context, CHAT_PREFIX + p.uid)
            .setShortLabel(first.take(SHORT_LABEL_MAX))
            .setLongLabel(p.name.take(LONG_LABEL_MAX))
            .setIcon(letterIcon(context, p.name))
            .setIntent(MainActivity.chatIntent(context, p.uid))
            .setPerson(Person.Builder().setName(p.name).setKey(p.uid).build())
            .setCategories(setOf(ShortcutInfo.SHORTCUT_CATEGORY_CONVERSATION))
            .setLongLived(true)
            .setRank(rank)
            .build()
    }

    // ---------------------------------------------------------------- icons

    /** A full-bleed square for the launcher to cut into its own shape; what matters sits in the middle. */
    private fun adaptiveIcon(context: Context, color: Int, draw: (Canvas, Float) -> Unit): IconCompat {
        val px = (ICON_DP * context.resources.displayMetrics.density).roundToInt().coerceIn(ICON_DP, MAX_ICON_PX)
        val bitmap = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(color)
        draw(canvas, px.toFloat())
        return IconCompat.createWithAdaptiveBitmap(bitmap)
    }

    /** The person's first letter on their avatar colour, as in the app. */
    private fun letterIcon(context: Context, name: String): IconCompat =
        adaptiveIcon(context, avatarColor(name).toArgb()) { canvas, size ->
            val trimmed = name.trim()
            val letter = if (trimmed.isEmpty()) "?" else trimmed.substring(0, trimmed.offsetByCodePoints(0, 1)).uppercase()
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.WHITE
                textSize = size * 0.32f
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            canvas.drawText(letter, size / 2, size / 2 - (paint.descent() + paint.ascent()) / 2, paint)
        }

    private fun glyphIcon(context: Context, @DrawableRes res: Int, color: Int): IconCompat =
        adaptiveIcon(context, color) { canvas, size ->
            val glyph = ContextCompat.getDrawable(context, res)?.mutate() ?: return@adaptiveIcon
            glyph.setTint(android.graphics.Color.WHITE)
            val inner = (size * 0.36f).roundToInt()
            val left = ((size - inner) / 2).roundToInt()
            glyph.setBounds(left, left, left + inner, left + inner)
            glyph.draw(canvas)
        }

    private const val ICON_DP = 108
    private const val MAX_ICON_PX = 432
    private const val SHORT_LABEL_MAX = 10
    private const val LONG_LABEL_MAX = 25
}
