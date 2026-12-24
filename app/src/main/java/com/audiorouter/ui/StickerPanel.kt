package com.audiorouter.ui

import android.net.Uri
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.audiorouter.R
import com.audiorouter.stickers.Sticker
import com.audiorouter.stickers.Stickers
import com.audiorouter.ui.design.GlassIconButton
import com.audiorouter.ui.design.GlassLevel
import com.audiorouter.ui.design.springClick
import com.audiorouter.ui.theme.heroColors
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.launch

/** What can be changed from the panel (a long press on a sticker). */
internal interface StickerActions {
    fun like(sticker: Sticker, on: Boolean)
    fun forgetUse(sticker: Sticker)
    fun removeFromPack(pack: String, sticker: Sticker)
}

private const val RECENT = "recent"
private const val LIKED = "liked"

/** One part of the long list: the last used ones, the liked ones, or a pack. */
private class Shelf(val key: String, val title: String, val stickers: List<Sticker>, @DrawableRes val icon: Int?)

/**
 * The stickers under the message box: the ones used last, the ones you like and your packs, in one
 * long list with a tab for each. A tap sends; a long press shows it big.
 */
@Composable
internal fun StickerPanel(
    book: Stickers.Book?,
    onSend: (Sticker) -> Unit,
    /** Opens the screen that brings more stickers here. */
    onAdd: () -> Unit,
    actions: StickerActions,
    modifier: Modifier = Modifier,
    /** Room for the navigation bar below the last row. */
    bottomSpace: Dp = 0.dp,
) {
    // The last used ones stay as they were when the panel opened: nothing moves under your finger.
    var before by remember { mutableStateOf<List<Sticker>?>(null) }
    if (book != null && before == null) before = book.recent
    val shelves = remember(book, before) { shelves(book ?: return@remember emptyList(), before.orEmpty()) }
    val inviting = book != null && book.added.isEmpty()
    // Where each part begins in the list (its title).
    val starts = remember(shelves, inviting) {
        var at = if (inviting) 1 else 0
        shelves.map { shelf -> at.also { at += 1 + shelf.stickers.size } }
    }
    val grid = rememberLazyGridState()
    val tabs = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val current by remember(starts) { derivedStateOf { starts.indexOfLast { it <= grid.firstVisibleItemIndex }.coerceAtLeast(0) } }
    LaunchedEffect(current) { if (shelves.isNotEmpty() && !tabs.isScrollInProgress) tabs.animateScrollToItem((current - 2).coerceAtLeast(0)) }
    var big by remember { mutableStateOf<Pair<Shelf, Sticker>?>(null) }

    Column(modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(52.dp)
                .padding(end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LazyRow(
                state = tabs,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                itemsIndexed(shelves, key = { _, s -> s.key }) { i, shelf ->
                    ShelfTab(shelf, selected = i == current) {
                        scope.launch {
                            val to = starts.getOrNull(i) ?: return@launch
                            if (abs(to - grid.firstVisibleItemIndex) > 60) grid.scrollToItem(to) else grid.animateScrollToItem(to)
                        }
                    }
                }
            }
            GlassIconButton(R.drawable.ic_add, "Get more stickers", size = 40.dp, level = GlassLevel.Card, tint = MaterialTheme.colorScheme.primary, onClick = onAdd)
        }
        if (book == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Column
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(76.dp),
            state = grid,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 10.dp, end = 10.dp, bottom = bottomSpace + 10.dp),
        ) {
            if (inviting) {
                item(key = "invite", span = { GridItemSpan(maxLineSpan) }, contentType = "invite") { WhatsAppInvite(onAdd) }
            }
            for (shelf in shelves) {
                item(key = "title ${shelf.key}", span = { GridItemSpan(maxLineSpan) }, contentType = "title") {
                    Text(
                        shelf.title,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 10.dp, bottom = 4.dp),
                    )
                }
                items(shelf.stickers, key = { "${shelf.key} ${it.hash}" }, contentType = { "sticker" }) { s ->
                    Box(
                        Modifier
                            .aspectRatio(1f)
                            .springClick(
                                pressed = 0.82f,
                                haptic = true,
                                onClickLabel = "Send",
                                onLongClickLabel = "Show it big",
                                onLongClick = { big = shelf to s },
                                surface = Modifier.clip(RoundedCornerShape(18.dp)),
                            ) { onSend(s) }
                            .padding(7.dp),
                    ) { StickerThumb(s, Modifier.fillMaxSize()) }
                }
            }
        }
    }

    big?.let { (shelf, sticker) ->
        val liked = book?.liked.orEmpty().any { it.hash == sticker.hash }
        StickerViewer(
            sticker,
            liked = liked,
            onLike = {
                actions.like(sticker, it)
                big = null
            },
            onClose = { big = null },
            onSend = {
                big = null
                onSend(sticker)
            },
        ) {
            val pack = book?.added?.firstOrNull { it.id == shelf.key }
            when {
                shelf.key == RECENT -> ViewerAction("Remove from recently used", R.drawable.ic_history) {
                    big = null
                    actions.forgetUse(sticker)
                }
                pack != null -> ViewerAction("Remove from this pack", R.drawable.ic_delete) {
                    big = null
                    actions.removeFromPack(pack.id, sticker)
                }
            }
        }
    }
}

private fun shelves(book: Stickers.Book, before: List<Sticker>): List<Shelf> = buildList {
    val recent = before.filter { b -> book.recent.any { it.hash == b.hash } }
    if (recent.isNotEmpty()) add(Shelf(RECENT, "Recently used", recent, R.drawable.ic_history))
    if (book.liked.isNotEmpty()) add(Shelf(LIKED, "Favourites", book.liked, R.drawable.ic_star))
    book.packs.filter { it.stickers.isNotEmpty() }.forEach { add(Shelf(it.id, it.name, it.stickers, null)) }
}

@Composable
private fun ShelfTab(shelf: Shelf, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .size(42.dp)
            .springClick(
                pressed = 0.88f,
                surface = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (selected) colors.primary.copy(alpha = 0.18f) else Color.Transparent),
                onClick = onClick,
            )
            .semantics {
                contentDescription = shelf.title
                this.selected = selected
            },
        contentAlignment = Alignment.Center,
    ) {
        if (shelf.icon != null) {
            Icon(painterResource(shelf.icon), contentDescription = null, tint = if (selected) colors.primary else colors.onSurfaceVariant, modifier = Modifier.size(22.dp))
        } else {
            val first = shelf.stickers.first()
            StickerThumb(first.hash, remember(first.path) { Uri.fromFile(File(first.path)) }, null, Modifier.size(32.dp))
        }
    }
}

/** For someone who hasn't brought any stickers over yet. */
@Composable
private fun WhatsAppInvite(onAdd: () -> Unit) {
    val hero = MaterialTheme.colorScheme.heroColors()
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 6.dp)
            .springClick(
                pressed = 0.97f,
                surface = Modifier
                    .clip(RoundedCornerShape(22.dp))
                    .background(Brush.linearGradient(hero)),
                onClick = onAdd,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.2f)),
            contentAlignment = Alignment.Center,
        ) { Icon(painterResource(R.drawable.ic_sticker), contentDescription = null, tint = Color.White, modifier = Modifier.size(21.dp)) }
        Column(Modifier.weight(1f)) {
            Text("Bring your WhatsApp stickers", style = MaterialTheme.typography.titleSmall, color = Color.White)
            Text("Two taps, and they're here too.", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.88f))
        }
        Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
    }
}
