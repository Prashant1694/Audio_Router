package com.audiorouter.ui

import android.content.ActivityNotFoundException
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.audiorouter.Graph
import com.audiorouter.R
import com.audiorouter.stickers.Findings
import com.audiorouter.stickers.FoundPack
import com.audiorouter.stickers.FoundSticker
import com.audiorouter.stickers.OwnStickers
import com.audiorouter.stickers.StickerImport
import com.audiorouter.stickers.StickerPack
import com.audiorouter.stickers.StickerScan
import com.audiorouter.stickers.Stickers
import com.audiorouter.ui.design.ChoiceMark
import com.audiorouter.ui.design.GlassButton
import com.audiorouter.ui.design.GlassCard
import com.audiorouter.ui.design.GlassDialog
import com.audiorouter.ui.design.GlassIconButton
import com.audiorouter.ui.design.GlassLevel
import com.audiorouter.ui.design.GlassMenu
import com.audiorouter.ui.design.GlassMenuItem
import com.audiorouter.ui.design.GlassTopBar
import com.audiorouter.ui.design.HeroButton
import com.audiorouter.ui.design.ScreenScaffold
import com.audiorouter.ui.design.appear
import com.audiorouter.ui.design.frosted
import com.audiorouter.ui.design.springClick
import com.audiorouter.ui.theme.heroColors

/** Your sticker packs, and how more of them get here: from WhatsApp's folder, or from files. */
@Composable
fun StickersScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val book by Graph.stickers.book.collectAsStateWithLifecycle()
    val import = remember { StickerImport(context.applicationContext, Graph.stickers, scope) }
    val step by import.step.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { Graph.stickers.load() }
    DisposableEffect(import) { onDispose(import::close) }
    LaunchedEffect(step) {
        // Added: back to the chat, where they're ready to be sent.
        val added = (step as? StickerImport.Step.Added)?.count ?: return@LaunchedEffect
        context.applicationContext.toast(if (added == 0) "These stickers were here already." else "${stickerCount(added)} added.")
        onBack()
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree -> if (tree != null) import.folder(tree) }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files -> import.files(files) }
    fun openPicker(open: () -> Unit) = try {
        open()
    } catch (_: ActivityNotFoundException) {
        context.toast("This phone has no file picker.")
    }

    BackHandler(enabled = step != StickerImport.Step.Start) { import.reset() }
    when (val s = step) {
        is StickerImport.Step.Choose -> StickerChooser(s.found, onBack = import::reset, onAdd = import::add)
        else -> StickersContent(
            book = book,
            step = s,
            apps = import.apps,
            openedBefore = remember(s) { import.openedBefore() },
            onBack = onBack,
            onWhatsApp = { app -> openPicker { folderPicker.launch(import.startOf(app)) } },
            onLookAgain = import::folder,
            onFiles = { openPicker { filePicker.launch(arrayOf("*/*")) } },
            onReset = import::reset,
            onRename = Graph.stickers::renamePack,
            onDelete = Graph.stickers::deletePack,
        )
    }
}

internal fun stickerCount(n: Int) = if (n == 1) "1 sticker" else "%,d stickers".format(n)

@Composable
internal fun StickersContent(
    book: Stickers.Book?,
    step: StickerImport.Step,
    apps: List<StickerScan.WhatsApp>,
    openedBefore: Uri?,
    onBack: () -> Unit,
    onWhatsApp: (StickerScan.WhatsApp) -> Unit,
    onLookAgain: (Uri) -> Unit,
    onFiles: () -> Unit,
    onReset: () -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    val scrolled by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 } }
    ScreenScaffold(topBar = { GlassTopBar("Stickers", onBack = onBack, solid = scrolled) }) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding() + 4.dp,
                bottom = 24.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "whatsapp") { WhatsAppCard(apps, openedBefore, onWhatsApp, onLookAgain, Modifier.appear(0)) }
            item(key = "files") {
                CardColumn(Modifier.appear(1)) {
                    ActionRow(
                        R.drawable.ic_photo,
                        "From files",
                        "Sticker packs (.wastickers, .zip), GIFs, or photos to make stickers of",
                        onClick = onFiles,
                        chevron = true,
                    )
                }
            }
            val packs = book?.packs.orEmpty()
            if (packs.isNotEmpty()) item(key = "title") { SectionHeader("Your packs") }
            items(packs, key = { it.id }) { pack ->
                PackCard(pack, onRename = { onRename(pack.id, it) }, onDelete = { onDelete(pack.id) }, modifier = Modifier.animateItem())
            }
            if (book != null) {
                item(key = "note") {
                    val mine = book.added.sumOf { it.stickers.size }
                    Footnote(
                        (if (mine > 0) "Your stickers take ${Formatter.formatShortFileSize(context, book.bytes)} on this phone and are nowhere else. " else "Stickers stay on this phone. ") +
                            "One you send is encrypted like your messages, and your friend can keep it.",
                        Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }

    when (step) {
        is StickerImport.Step.Looking -> Working(
            "Looking for stickers",
            if (step.total == 0) "One moment…" else "%,d of %,d".format(step.done, step.total),
            if (step.total == 0) null else step.done / step.total.toFloat(),
            onReset,
        )
        is StickerImport.Step.Adding -> Working("Adding them", "%,d of %,d".format(step.done, step.total), step.done / step.total.coerceAtLeast(1).toFloat(), onReset)
        is StickerImport.Step.Problem -> GlassDialog(
            onDismissRequest = onReset,
            icon = { IconBubble(R.drawable.ic_sticker, size = 52.dp) },
            title = { Text(step.title) },
            text = { Text(step.text) },
            confirmButton = { TextButton(onClick = onReset) { Text("OK") } },
        )
        else -> Unit
    }
}

@Composable
private fun Working(title: String, text: String, progress: Float?, onCancel: () -> Unit) {
    GlassDialog(
        onDismissRequest = {},
        icon = { IconBubble(R.drawable.ic_sticker, size = 52.dp) },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Text(text)
                if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

/** How the stickers get here from WhatsApp, in three steps. */
@Composable
private fun WhatsAppCard(
    apps: List<StickerScan.WhatsApp>,
    openedBefore: Uri?,
    onWhatsApp: (StickerScan.WhatsApp) -> Unit,
    onLookAgain: (Uri) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hero = MaterialTheme.colorScheme.heroColors()
    GlassCard(modifier = modifier, padding = PaddingValues(0.dp)) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Brush.linearGradient(hero))
                    .padding(horizontal = 18.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center,
                ) { Icon(painterResource(R.drawable.ic_sticker), contentDescription = null, tint = Color.White, modifier = Modifier.size(25.dp)) }
                Column(Modifier.weight(1f)) {
                    Text("Your WhatsApp stickers", style = MaterialTheme.typography.titleMedium, color = Color.White)
                    Text("The ones you sent and got there, sorted into their packs", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.9f))
                }
            }
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (openedBefore != null) {
                    Text("This app may still look into the folder you opened last time.", style = MaterialTheme.typography.bodyMedium)
                    HeroButton("Look for new ones", icon = R.drawable.ic_refresh, modifier = Modifier.fillMaxWidth(), onClick = { onLookAgain(openedBefore) })
                } else {
                    Step(1, "Android opens the folder with your WhatsApp stickers.")
                    Step(2, "Tap \"Use this folder\", then \"Allow\". This app can read that folder only, and changes nothing in it.")
                    Step(3, "Choose the packs you want here.")
                }
                apps.forEachIndexed { i, app ->
                    val text = if (openedBefore != null) "Open ${app.title}'s folder again" else "Open ${app.title}'s folder"
                    if (i == 0 && openedBefore == null) {
                        HeroButton(text, icon = R.drawable.ic_download, modifier = Modifier.fillMaxWidth(), onClick = { onWhatsApp(app) })
                    } else {
                        GlassButton(text, modifier = Modifier.fillMaxWidth(), onClick = { onWhatsApp(app) })
                    }
                }
            }
        }
    }
}

@Composable
private fun PackCard(pack: StickerPack, onRename: (String) -> Unit, onDelete: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val own = pack.id == OwnStickers.PACK
    GlassCard(modifier = modifier, padding = PaddingValues(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 14.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(pack.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(
                            stickerCount(pack.stickers.size),
                            if (own) "part of the app" else Formatter.formatShortFileSize(context, pack.bytes),
                            pack.by?.let { "by $it" },
                        ).joinToString("  ·  "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!own) {
                    Box {
                        GlassIconButton(R.drawable.ic_more_vert, "Change this pack", size = 40.dp) { menu = true }
                        GlassMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            GlassMenuItem("Rename", icon = R.drawable.ic_edit, onClick = {
                                menu = false
                                renaming = true
                            })
                            GlassMenuItem("Delete", icon = R.drawable.ic_delete, color = MaterialTheme.colorScheme.error, onClick = {
                                menu = false
                                deleting = true
                            })
                        }
                    }
                }
            }
            Row(Modifier.padding(end = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val shown = pack.stickers.take(5)
                shown.forEach { StickerThumb(it, Modifier.weight(1f).aspectRatio(1f)) }
                repeat(5 - shown.size) { Box(Modifier.weight(1f)) }
            }
        }
    }
    if (renaming) TextDialog("Name of the pack", pack.name, singleLine = true, onSave = onRename, onDismiss = { renaming = false })
    if (deleting) {
        GlassDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete \"${pack.name}\"?") },
            text = { Text("Its ${stickerCount(pack.stickers.size)} will be gone from this app. Your favourites, the stickers in your chats and WhatsApp stay as they are.") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = false
                    onDelete()
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
        )
    }
}

/** What was found, pack by pack: take everything, some packs, or single stickers. */
@Composable
internal fun StickerChooser(found: Findings, onBack: () -> Unit, onAdd: (List<FoundPack>) -> Unit) {
    var picked by remember(found) { mutableStateOf(emptySet<String>()) }
    var search by remember(found) { mutableStateOf("") }
    val packs = remember(found, search) {
        if (search.isBlank()) found.packs else found.packs.filter { p -> search.trim().let { it in p.title.lowercase() || p.by.orEmpty().lowercase().contains(it) } }
    }
    // Nothing picked: the button takes all that's on the page.
    val fresh = remember(packs) { packs.sumOf { p -> p.stickers.count { !it.here } } }
    val grid = rememberLazyGridState()
    val scrolled by remember { derivedStateOf { grid.firstVisibleItemIndex > 0 || grid.firstVisibleItemScrollOffset > 0 } }
    ScreenScaffold(
        topBar = {
            GlassTopBar(
                "Choose stickers",
                onBack = onBack,
                solid = scrolled,
                subtitle = remember(found) {
                    val named = found.packs.count { !it.loose }
                    stickerCount(found.count) + if (found.packs.size == 1 || named == 0) "" else "  ·  " + if (named == 1) "1 pack" else "$named packs"
                },
                actions = { if (picked.isNotEmpty()) TextButton(onClick = { picked = emptySet() }) { Text("Clear") } },
            )
        },
        bottomBar = {
            Box(
                Modifier
                    .fillMaxWidth()
                    .frosted(RectangleShape, GlassLevel.Bar, edge = false)
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                HeroButton(
                    when {
                        picked.isNotEmpty() -> "Add ${stickerCount(picked.size)}"
                        packs.isEmpty() -> "No pack of that name"
                        fresh == 0 -> "All of them are here already"
                        fresh == 1 -> "Add it"
                        else -> "Add all %,d".format(fresh)
                    },
                    icon = R.drawable.ic_add,
                    enabled = picked.isNotEmpty() || fresh > 0,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        onAdd(
                            (if (picked.isEmpty()) packs else found.packs).mapNotNull { pack ->
                                val chosen = pack.stickers.filter { !it.here && (picked.isEmpty() || it.hash in picked) }
                                if (chosen.isEmpty()) null else pack.copy(stickers = chosen)
                            },
                        )
                    },
                )
            }
        },
    ) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(78.dp),
            state = grid,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 12.dp,
                end = 12.dp,
                top = padding.calculateTopPadding() + 4.dp,
                bottom = padding.calculateBottomPadding() + 12.dp,
            ),
        ) {
            if (found.packs.size > SEARCH_FROM) {
                item(key = "search", span = { GridItemSpan(maxLineSpan) }) {
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it.lowercase().take(40) },
                        placeholder = { Text("Find a pack") },
                        singleLine = true,
                        shape = CircleShape,
                        colors = glassFieldColors(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                    )
                }
            }
            for (pack in packs) {
                item(key = "title ${pack.id}", span = { GridItemSpan(maxLineSpan) }, contentType = "title") {
                    val new = pack.stickers.filter { !it.here }
                    val all = new.isNotEmpty() && new.all { it.hash in picked }
                    FoundTitle(pack, new.size, all) {
                        val these = new.mapTo(HashSet()) { it.hash }
                        picked = if (all) picked - these else picked + these
                    }
                }
                items(pack.stickers, key = { it.hash }, contentType = { "sticker" }) { s ->
                    FoundCell(s, s.hash in picked) { picked = if (s.hash in picked) picked - s.hash else picked + s.hash }
                }
            }
            if (found.unusable > 0 && search.isBlank()) {
                item(key = "unusable", span = { GridItemSpan(maxLineSpan) }) {
                    Footnote(
                        "${if (found.unusable == 1) "1 more file" else "${found.unusable} more files"} can't be used here: WhatsApp's newest moving stickers are of a kind only WhatsApp can play.",
                        Modifier.padding(top = 16.dp),
                    )
                }
            }
        }
    }
}

private const val SEARCH_FROM = 8

@Composable
private fun FoundTitle(pack: FoundPack, new: Int, all: Boolean, onToggle: () -> Unit) {
    val here = pack.stickers.size - new
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .springClick(
                enabled = new > 0,
                pressed = 0.98f,
                role = Role.Checkbox,
                onClickLabel = if (all) "Leave this pack out" else "Take this pack",
                surface = Modifier.clip(RoundedCornerShape(16.dp)),
                onClick = onToggle,
            )
            .semantics { selected = all }
            .padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (new > 0) ChoiceMark(all)
        Column(Modifier.weight(1f)) {
            Text(pack.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(
                    stickerCount(pack.stickers.size),
                    pack.by?.let { "by $it" },
                    when {
                        new == 0 -> "all here already"
                        here > 0 -> "$here here already"
                        else -> null
                    },
                ).joinToString("  ·  "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun FoundCell(s: FoundSticker, picked: Boolean, onToggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .aspectRatio(1f)
            .padding(3.dp)
            .springClick(
                enabled = !s.here,
                pressed = 0.88f,
                role = Role.Checkbox,
                surface = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(if (picked) colors.primary.copy(alpha = 0.16f) else Color.Transparent)
                    .border(2.dp, if (picked) colors.primary.copy(alpha = 0.8f) else Color.Transparent, RoundedCornerShape(18.dp)),
                onClick = onToggle,
            )
            .semantics { selected = picked },
    ) {
        StickerThumb(
            s.hash,
            s.uri,
            description = listOfNotNull("Sticker", s.about.tag?.emojis?.firstOrNull(), if (s.here) "here already" else null).joinToString(" "),
            Modifier
                .fillMaxSize()
                .padding(6.dp)
                .graphicsLayer { alpha = if (s.here) 0.35f else 1f },
        )
        if (picked) {
            ChoiceMark(
                true,
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp),
                size = 20.dp,
            )
        }
        if (s.here) {
            Icon(
                painterResource(R.drawable.ic_check),
                contentDescription = null,
                tint = colors.onSurfaceVariant,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(18.dp),
            )
        }
    }
}
