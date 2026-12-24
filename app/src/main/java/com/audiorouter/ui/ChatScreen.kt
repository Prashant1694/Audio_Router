package com.audiorouter.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.TransferableContent
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.delete
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.audiorouter.Graph
import com.audiorouter.R
import com.audiorouter.audio.AudioPorts
import com.audiorouter.call.CallPhase
import com.audiorouter.chat.ChatMessage
import com.audiorouter.chat.ChatNotifications
import com.audiorouter.chat.ChatText
import com.audiorouter.chat.Chats
import com.audiorouter.chat.Contact
import com.audiorouter.chat.MsgState
import com.audiorouter.chat.MsgType
import com.audiorouter.media.Photos
import com.audiorouter.media.VoiceRecorder
import com.audiorouter.ride.Locator
import com.audiorouter.stickers.Sticker
import com.audiorouter.ui.design.BlurBehindWindow
import com.audiorouter.ui.design.CallButton
import com.audiorouter.ui.design.GlassDialog
import com.audiorouter.ui.design.GlassIconButton
import com.audiorouter.ui.design.GlassLevel
import com.audiorouter.ui.design.GlassMenu
import com.audiorouter.ui.design.GlassMenuItem
import com.audiorouter.ui.design.HeroButton
import com.audiorouter.ui.design.PulseRings
import com.audiorouter.ui.design.ScreenScaffold
import com.audiorouter.ui.design.Springs
import com.audiorouter.ui.design.StatusDot
import com.audiorouter.ui.design.frosted
import com.audiorouter.ui.design.glass
import com.audiorouter.ui.design.glassEdge
import com.audiorouter.ui.design.glassFill
import com.audiorouter.ui.design.pressScale
import com.audiorouter.ui.design.rememberLast
import com.audiorouter.ui.design.springClick
import com.audiorouter.ui.theme.CallGreen
import com.audiorouter.ui.theme.HangUpBrush
import com.audiorouter.ui.theme.HangUpRed
import com.audiorouter.ui.theme.LocalDarkTheme
import com.audiorouter.ui.theme.heroBrush
import com.audiorouter.ui.theme.heroColors
import com.audiorouter.ui.theme.tabular
import java.io.File
import java.util.Calendar
import java.util.Random
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One conversation: messages, voice notes, photos, videos and locations, and a box to write in. */
@Composable
fun ChatScreen(
    peer: String,
    vm: AppViewModel,
    onBack: () -> Unit,
    onOpenContact: () -> Unit,
    openCall: () -> Unit,
    /** Shows a live ride on the map: a friend's by its id, null for your own. */
    onOpenLive: (String?) -> Unit = {},
    /** Opens the screen that brings more stickers here. */
    onOpenStickers: () -> Unit = {},
) {
    val chats = Graph.chats
    val contact by remember(peer) { chats.contact(peer) }.collectAsStateWithLifecycle(initialValue = null)
    val messages by remember(peer) { chats.conversation(peer) }.collectAsStateWithLifecycle(initialValue = null)
    val call by vm.call.collectAsStateWithLifecycle()
    val live = call?.takeIf { it.phase != CallPhase.ENDED }
    val inCall = live != null
    val callPerson = rememberCallLauncher(vm, openCall)

    LifecycleResumeEffect(peer) {
        chats.setOpenPeer(peer)
        onPauseOrDispose { if (chats.openPeer == peer) chats.setOpenPeer(null) }
    }

    // The photo or video on screen (its file).
    var viewing by rememberSaveable(peer) { mutableStateOf<String?>(null) }
    var bigSticker by remember(peer) { mutableStateOf<Sticker?>(null) }
    val c = contact
    val name = c?.name ?: "…"
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // At the newest message, the chat stays there when more come in, however many at once (the app
    // was in the background). Scrolled back to older ones, it stays where it is.
    var following by rememberSaveable(peer) { mutableStateOf(true) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress to (listState.firstVisibleItemIndex <= 2) }
            .collect { (scrolling, near) -> if (scrolling) following = near }
    }

    // Asked for by a notification, or after a call they didn't answer, maybe with this chat open already.
    val request by vm.chatRequest.collectAsStateWithLifecycle()
    var recordNow by remember(peer) { mutableStateOf(false) }
    LaunchedEffect(request, peer) {
        val asked = request?.takeIf { it.peer == peer } ?: return@LaunchedEffect
        vm.chatRequestDone()
        viewing = null
        following = true
        if (asked.record) recordNow = true
        scope.launch { listState.scrollToItem(0) }
    }

    ScreenScaffold(
        topBar = {
            ChatTopBar(
                contact = c,
                name = name,
                onBack = onBack,
                onOpenContact = onOpenContact,
                onCall = { c?.let { callPerson(it.toPerson()) } },
                callEnabled = c != null && !c.removed && !inCall,
            ) {
                // On a call (with them or anyone): the way back to it.
                val shownCall = rememberLast(live)
                AnimatedVisibility(
                    visible = live != null,
                    enter = fadeIn() + expandVertically(Springs.spatial()),
                    exit = fadeOut() + shrinkVertically(Springs.spatial()),
                ) {
                    shownCall?.let { OngoingCallBar(it, openCall, Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) }
                }
                if (c != null && c.removed) {
                    ChatNotice(
                        title = "You're no longer contacts",
                        text = "You can't call or message ${c.name} until one of you adds the other again.",
                    )
                } else if (c != null && c.key == null) {
                    ChatNotice(
                        title = "${c.name} can't get messages yet",
                        text = "Their app is too old for messages. Calls still work. Ask them to update it.",
                    )
                }
            }
        },
        bottomBar = {
            if (c != null && !c.removed) {
                Composer(
                    peer = peer,
                    enabled = c.key != null,
                    inCall = inCall,
                    recordNow = recordNow,
                    onRecordNow = { recordNow = false },
                    onOpenStickers = onOpenStickers,
                )
            } else {
                Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize()) {
            MessageList(
                messages = messages,
                peerName = name,
                padding = padding,
                listState = listState,
                following = following,
                onOpen = { viewing = it.path },
                onCallBack = { c?.let { callPerson(it.toPerson()) } },
                onOpenLive = onOpenLive,
                onOpenSticker = { m ->
                    val file = m.media?.let(::File) ?: return@MessageList
                    Graph.stickers.load()
                    scope.launch { bigSticker = Graph.stickers.about(file, m.data.optString("emoji").ifEmpty { null }) }
                },
            )
            // Scrolled back through older messages: a way down to the newest.
            val away by remember { derivedStateOf { listState.firstVisibleItemIndex > 2 } }
            AnimatedVisibility(
                visible = away,
                enter = fadeIn(Springs.effect()) + scaleIn(Springs.bouncy(), initialScale = 0.5f),
                exit = fadeOut(Springs.effect()) + scaleOut(Springs.spatial(), targetScale = 0.5f),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = padding.calculateBottomPadding() + 14.dp),
            ) {
                GlassIconButton(
                    R.drawable.ic_arrow_downward,
                    "Go to the newest message",
                    level = GlassLevel.Solid,
                    tint = MaterialTheme.colorScheme.primary,
                ) { scope.launch { listState.animateScrollToItem(0) } }
            }
        }
    }

    viewing?.let { path ->
        val file = File(path)
        if (file.extension == "mp4") VideoViewer(file, onClose = { viewing = null }) else PhotoViewer(file, onClose = { viewing = null })
    }
    bigSticker?.let { s ->
        val book by Graph.stickers.book.collectAsStateWithLifecycle()
        StickerViewer(
            s,
            liked = book?.liked.orEmpty().any { it.hash == s.hash },
            onLike = {
                Graph.stickers.like(s, it)
                bigSticker = null
            },
            onClose = { bigSticker = null },
            onSend = if (c != null && !c.removed && c.key != null) {
                {
                    bigSticker = null
                    Graph.chats.sendSticker(peer, s)
                    Graph.stickers.used(s)
                }
            } else {
                null
            },
        )
    }
}

/** The frosted bar on top: back, who it is (tap for their settings), call. Messages scroll under it. */
@Composable
internal fun ChatTopBar(
    contact: Contact?,
    name: String,
    onBack: () -> Unit,
    onOpenContact: () -> Unit,
    onCall: () -> Unit,
    callEnabled: Boolean,
    extras: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .frosted(RectangleShape, GlassLevel.Bar, edge = false),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .heightIn(min = 68.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassIconButton(R.drawable.ic_arrow_back, "Back", onClick = onBack)
            Row(
                Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp)
                    .springClick(
                        pressed = 0.97f,
                        onClickLabel = "Contact settings",
                        surface = Modifier.clip(MaterialTheme.shapes.medium),
                        onClick = onOpenContact,
                    )
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AvatarWithBadge(name, riding = contact?.riding == true, size = 42.dp)
                Column(Modifier.padding(start = 12.dp)) {
                    Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    PresenceLine(contact)
                }
            }
            CallButton(onClick = onCall, enabled = callEnabled, size = 44.dp, contentDescription = "Call $name")
            Spacer(Modifier.width(8.dp))
            GlassIconButton(R.drawable.ic_more_vert, "Contact settings", onClick = onOpenContact)
        }
        extras()
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (LocalDarkTheme.current) 0.25f else 0.4f)),
        )
    }
}

/** "Riding now" (pulsing), "Active just now" (green dot) or when they were last around. */
@Composable
private fun PresenceLine(contact: Contact?) {
    if (contact == null) return
    val seen = contact.seenAt
    val recent = seen != null && System.currentTimeMillis() - seen < 5 * 60_000L
    val text = when {
        contact.riding -> "Riding now"
        else -> lastSeenText(seen) ?: return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        when {
            contact.riding -> StatusDot(MaterialTheme.colorScheme.tertiary, size = 7.dp, pulse = true)
            recent -> StatusDot(CallGreen, size = 7.dp)
        }
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = if (contact.riding) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun ChatNotice(title: String, text: String) {
    Box(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) {
        InfoBanner(title = title, text = text, tone = Tone.INFO)
    }
}

private sealed interface ChatRow {
    val key: String

    data class Day(val at: Long, override val key: String) : ChatRow

    /** A message; [joinedAbove]: the one before is theirs too and close in time; [tail]: last of such a run. */
    data class Msg(val m: ChatMessage, val joinedAbove: Boolean, val tail: Boolean) : ChatRow {
        override val key: String get() = m.id
    }
}

/** Day labels between days, and runs of messages from the same side grouped; newest first. */
private fun chatRows(messages: List<ChatMessage>): List<ChatRow> = buildList {
    var lastDay = -1L
    for ((i, m) in messages.withIndex()) {
        val day = dayKey(m.sortAt)
        if (day != lastDay) {
            add(ChatRow.Day(m.sortAt, "day-$day"))
            lastDay = day
        }
        val before = messages.getOrNull(i - 1)
        val after = messages.getOrNull(i + 1)
        add(ChatRow.Msg(m, joinedAbove = before != null && sameRun(before, m), tail = after == null || !sameRun(m, after)))
    }
}.asReversed()

private val ChatMessage.isBubble: Boolean get() = type != MsgType.CALL && type != MsgType.SYSTEM

/** Whether [b] follows [a] closely enough to sit right under it, as one run of bubbles. */
private fun sameRun(a: ChatMessage, b: ChatMessage): Boolean =
    a.isBubble && b.isBubble && a.outgoing == b.outgoing &&
        b.sortAt - a.sortAt < 3 * 60_000L && dayKey(a.sortAt) == dayKey(b.sortAt)

@Composable
internal fun MessageList(
    messages: List<ChatMessage>?,
    peerName: String,
    padding: PaddingValues,
    listState: LazyListState,
    /** A photo or video was tapped. */
    onOpen: (File) -> Unit,
    onCallBack: () -> Unit,
    /** Keep the newest message in view as more come in. */
    following: Boolean = true,
    /** A live ride was tapped: a friend's by its id, null for your own. */
    onOpenLive: (String?) -> Unit = {},
    onOpenSticker: (ChatMessage) -> Unit = {},
) {
    // What was there when the chat opened stays put; messages that arrive later pop in.
    val initial = remember(messages != null) { messages?.mapTo(HashSet()) { it.id } }
    val popped = remember { HashSet<String>() }
    if (messages == null) {
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding),
            contentAlignment = Alignment.Center,
        ) { CircularProgressIndicator(color = MaterialTheme.colorScheme.primary) }
        return
    }
    if (messages.isEmpty()) {
        EmptyChat(peerName, Modifier.padding(padding))
        return
    }
    val rows = remember(messages) { chatRows(messages) }
    // Down to the newest message when it follows them, and always after sending one (the newest is
    // item 0: the list is upside down).
    val newest = rows.firstOrNull()
    LaunchedEffect(newest?.key) {
        val mine = (newest as? ChatRow.Msg)?.m?.outgoing == true
        if (mine || following) listState.animateScrollToItem(0)
    }
    LazyColumn(
        state = listState,
        reverseLayout = true,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 12.dp,
            end = 12.dp,
            top = padding.calculateTopPadding() + 8.dp,
            bottom = padding.calculateBottomPadding() + 12.dp,
        ),
    ) {
        items(rows, key = { it.key }, contentType = { if (it is ChatRow.Day) 0 else 1 }) { row ->
            when (row) {
                is ChatRow.Day -> DayLabel(row.at, Modifier.animateItem())
                is ChatRow.Msg -> {
                    val pop = remember(row.key) { initial != null && row.key !in initial && popped.add(row.key) }
                    MessageRow(row, peerName, pop, onOpen, onCallBack, onOpenLive, onOpenSticker, Modifier.animateItem(fadeInSpec = null))
                }
            }
        }
    }
}

@Composable
private fun EmptyChat(peerName: String, modifier: Modifier) {
    Box(
        modifier
            .fillMaxSize()
            .padding(28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .glass(MaterialTheme.shapes.extraLarge)
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PulseRings(MaterialTheme.colorScheme.primary, Modifier.size(104.dp), rings = 2, reach = 0.4f) {
                IconBubble(R.drawable.ic_lock, size = 60.dp)
            }
            Text("Say hello to $peerName", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Text(
                "Messages, voice notes, photos and videos are end-to-end encrypted: only you two can see them. " +
                    "The server only holds them until $peerName's phone has them.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun DayLabel(at: Long, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val text = remember(at) {
        val days = daysBetween(Calendar.getInstance().apply { timeInMillis = at }, Calendar.getInstance())
        when (days) {
            0 -> "Today"
            1 -> "Yesterday"
            else -> DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_ALL)
        }
    }
    Box(
        modifier
            .fillMaxWidth()
            .padding(top = 16.dp, bottom = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .glass(CircleShape, GlassLevel.Clear, shadow = false)
                .padding(horizontal = 14.dp, vertical = 5.dp),
        )
    }
}

/** How a bubble looks: what it's filled with, the text on it, its edge, and its glow (if any). */
private class BubbleStyle(val fill: Brush, val content: Color, val edge: Brush, val glow: Color?)

@Composable
private fun bubbleStyle(m: ChatMessage): BubbleStyle {
    val colors = MaterialTheme.colorScheme
    val lit = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.32f), Color.White.copy(alpha = 0.04f)))
    return when {
        m.type == MsgType.SOS -> BubbleStyle(HangUpBrush, Color.White, lit, HangUpRed)
        // A sticker stands on the background itself.
        m.type == MsgType.STICKER -> BubbleStyle(SolidColor(Color.Transparent), colors.onSurface, SolidColor(Color.Transparent), null)
        // Yours: the palette's gradient, glowing a little.
        m.outgoing -> BubbleStyle(heroBrush(), Color.White, lit, colors.heroColors().first())
        // Theirs: frosted glass.
        else -> BubbleStyle(SolidColor(glassFill(GlassLevel.Card)), colors.onSurface, glassEdge(), null)
    }
}

/** Ticks on your bubbles: white, and a bright cyan once read (it shows on every palette's gradient). */
private val ReadTick = Color(0xFF8DF0FF)

@Composable
private fun MessageRow(
    row: ChatRow.Msg,
    peerName: String,
    pop: Boolean,
    onOpen: (File) -> Unit,
    onCallBack: () -> Unit,
    onOpenLive: (String?) -> Unit,
    onOpenSticker: (ChatMessage) -> Unit,
    modifier: Modifier = Modifier,
) {
    val m = row.m
    when (m.type) {
        MsgType.CALL -> {
            CallLine(m, onCallBack, modifier)
            return
        }
        MsgType.SYSTEM -> {
            Text(
                m.text.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 10.dp),
            )
            return
        }
        else -> Unit
    }
    var menu by remember { mutableStateOf(false) }
    val failed = m.outgoing && m.state == MsgState.FAILED
    val style = bubbleStyle(m)
    val round = 22.dp
    // Corners on the sender's side tuck in where bubbles of one run meet.
    val shape = if (m.outgoing) {
        RoundedCornerShape(topStart = round, topEnd = if (row.joinedAbove) 8.dp else round, bottomEnd = if (row.tail) 6.dp else 8.dp, bottomStart = round)
    } else {
        RoundedCornerShape(topStart = if (row.joinedAbove) 8.dp else round, topEnd = round, bottomEnd = round, bottomStart = if (row.tail) 6.dp else 8.dp)
    }
    // A new message springs out of its sender's corner.
    val arrival = remember { Animatable(if (pop) 0f else 1f) }
    LaunchedEffect(Unit) { if (pop) arrival.animateTo(1f, Springs.bouncy()) }
    val interaction = remember { MutableInteractionSource() }
    val bare = m.type == MsgType.STICKER
    val tight = m.type == MsgType.PHOTO || m.type == MsgType.VIDEO || m.type == MsgType.LIVE || (m.type == MsgType.LOCATION && m.lat != null)
    val inset = if (tight) 10.dp else 0.dp
    Column(
        modifier
            .fillMaxWidth()
            .padding(top = if (row.joinedAbove) 3.dp else 10.dp)
            .padding(start = if (m.outgoing) 52.dp else 0.dp, end = if (m.outgoing) 0.dp else 52.dp),
        horizontalAlignment = if (m.outgoing) Alignment.End else Alignment.Start,
    ) {
        Box {
            Column(
                Modifier
                    .graphicsLayer {
                        val p = arrival.value
                        alpha = p.coerceIn(0f, 1f)
                        scaleX = 0.6f + 0.4f * p
                        scaleY = 0.6f + 0.4f * p
                        transformOrigin = TransformOrigin(if (m.outgoing) 1f else 0f, 1f)
                    }
                    .pressScale(interaction, 0.97f)
                    .then(
                        if (style.glow != null) {
                            Modifier.dropShadow(shape, Shadow(radius = 14.dp, color = style.glow, offset = DpOffset(0.dp, 4.dp), alpha = 0.22f))
                        } else {
                            Modifier
                        },
                    )
                    .then(
                        if (bare) {
                            Modifier
                        } else {
                            Modifier
                                .clip(shape)
                                .background(style.fill)
                                .border(1.dp, style.edge, shape)
                        },
                    )
                    .combinedClickable(
                        interactionSource = interaction,
                        indication = if (bare) null else ripple(color = style.content),
                        onLongClickLabel = MESSAGE_OPTIONS,
                        onLongClick = { menu = true },
                        onClickLabel = if (bare) "Show it big" else null,
                        onClick = { if (failed) Graph.chats.retry(m.id) else if (bare) onOpenSticker(m) },
                    )
                    .padding(
                        when {
                            bare -> PaddingValues(2.dp)
                            tight -> PaddingValues(4.dp)
                            else -> PaddingValues(horizontal = 14.dp, vertical = 9.dp)
                        },
                    ),
                verticalArrangement = Arrangement.spacedBy(if (tight) 6.dp else 3.dp),
            ) {
                CompositionLocalProvider(LocalContentColor provides style.content) {
                    MessageBody(
                        m,
                        peerName,
                        inset,
                        onOpen = if (failed) ({ Graph.chats.retry(m.id) }) else onOpen,
                        onMenu = { menu = true },
                        onCallBack = onCallBack,
                        onOpenLive = onOpenLive,
                    )
                    MetaLine(
                        m,
                        if (bare) {
                            Modifier
                                .align(if (m.outgoing) Alignment.End else Alignment.Start)
                                .glass(CircleShape, GlassLevel.Card, shadow = false)
                                .padding(horizontal = 9.dp, vertical = 3.dp)
                        } else {
                            Modifier
                                .align(Alignment.End)
                                .padding(end = inset, bottom = if (tight) 4.dp else 0.dp)
                        },
                    )
                }
            }
            MessageMenu(m, failed, expanded = menu, onDismiss = { menu = false })
        }
        if (failed) {
            Text(
                ChatText.failure(m.data.optString("error").ifEmpty { null }),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                // ("Tap to try again": that has to work on these words too, not only on the bubble.)
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClickLabel = "Send again") { Graph.chats.retry(m.id) }
                    .padding(horizontal = 8.dp, vertical = 5.dp),
            )
        }
    }
}

/** The time a message was sent and, on yours, how far it got. */
@Composable
private fun MetaLine(m: ChatMessage, modifier: Modifier) {
    val context = LocalContext.current
    val tint = LocalContentColor.current.copy(alpha = 0.7f)
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            DateFormat.getTimeFormat(context).format(m.sortAt),
            style = MaterialTheme.typography.labelSmall.tabular(),
            color = tint,
        )
        if (m.outgoing) {
            StateTick(
                m.state,
                tint = tint,
                readTint = when (m.type) {
                    MsgType.SOS -> Color.White
                    MsgType.STICKER -> MaterialTheme.colorScheme.primary // (on glass, not on the gradient)
                    else -> ReadTick
                },
            )
        }
    }
}

/** Long-press on a message: copy, read aloud, map link, keep a sticker, send again, delete. */
@Composable
private fun MessageMenu(m: ChatMessage, failed: Boolean, expanded: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    GlassMenu(expanded = expanded, onDismissRequest = onDismiss) {
        val sticker = m.media?.takeIf { m.type == MsgType.STICKER }
        if (sticker != null) {
            LaunchedEffect(Unit) { Graph.stickers.load() }
            val book by Graph.stickers.book.collectAsStateWithLifecycle()
            val file = File(sticker)
            val liked = book?.liked.orEmpty().any { it.hash == file.nameWithoutExtension }
            GlassMenuItem(if (liked) "Remove from favourites" else "Add to favourites", icon = R.drawable.ic_star, onClick = {
                onDismiss()
                scope.launch {
                    val s = Graph.stickers.about(file, m.data.optString("emoji").ifEmpty { null }) ?: return@launch
                    Graph.stickers.like(s, !liked)
                }
            })
        }
        val text = m.text
        if (!text.isNullOrBlank()) {
            GlassMenuItem("Copy text", icon = R.drawable.ic_content_copy, onClick = {
                onDismiss()
                context.copyText("Message", text)
            })
            GlassMenuItem("Read aloud", icon = R.drawable.ic_speak, onClick = {
                onDismiss()
                Graph.speaker.say(text, anyOutput = true)
            })
        }
        val lat = m.lat
        val lng = m.lng
        if (lat != null && lng != null) {
            GlassMenuItem("Copy map link", icon = R.drawable.ic_place, onClick = {
                onDismiss()
                context.copyText("Location", Locator.mapLink(lat, lng))
            })
        }
        if (failed) {
            GlassMenuItem("Send again", icon = R.drawable.ic_refresh, onClick = {
                onDismiss()
                Graph.chats.retry(m.id)
            })
        }
        GlassMenuItem("Delete from this phone", icon = R.drawable.ic_delete, color = MaterialTheme.colorScheme.error, onClick = {
            onDismiss()
            Graph.chats.deleteMessage(m.id)
        })
    }
}

/** What a long press on a message does, for screen readers. */
internal const val MESSAGE_OPTIONS = "Message options"

/** [onMenu]: a long press on something in the message that can be tapped itself. */
@Composable
private fun MessageBody(
    m: ChatMessage,
    peerName: String,
    inset: Dp,
    onOpen: (File) -> Unit,
    onMenu: () -> Unit,
    onCallBack: () -> Unit,
    onOpenLive: (String?) -> Unit,
) {
    when (m.type) {
        MsgType.TEXT -> Text(m.text.orEmpty(), style = MaterialTheme.typography.bodyLarge)
        MsgType.AUTO -> {
            Text(
                "Automatic reply",
                style = MaterialTheme.typography.labelSmall,
                fontStyle = FontStyle.Italic,
                color = LocalContentColor.current.copy(alpha = 0.75f),
            )
            Text(m.text.orEmpty(), style = MaterialTheme.typography.bodyLarge, fontStyle = FontStyle.Italic)
        }
        MsgType.VOICE -> VoiceNote(m)
        MsgType.PHOTO -> {
            PhotoThumb(m, onOpen, onMenu)
            if (!m.text.isNullOrBlank()) {
                Text(m.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = inset))
            }
        }
        MsgType.VIDEO -> VideoThumb(m, onOpen, onMenu)
        MsgType.LOCATION -> LocationBody(m, if (m.outgoing) "Your location" else "$peerName's location", inset, onMenu)
        MsgType.LIVE -> LiveRideBody(m, peerName, inset, onOpen = { onOpenLive(if (m.outgoing) null else m.data.optString("live")) }, onMenu)
        MsgType.STICKER -> StickerBody(m)
        MsgType.SOS -> {
            val crash = m.data.optString("reason") == "crash"
            Text(
                when {
                    m.outgoing -> "🆘 You sent a help alert"
                    crash -> "🆘 $peerName may have crashed"
                    else -> "🆘 $peerName needs help"
                },
                style = MaterialTheme.typography.titleMedium,
            )
            if (!m.text.isNullOrBlank()) Text(m.text, style = MaterialTheme.typography.bodyMedium)
            if (m.lat != null) LocationBody(m, if (m.outgoing) "Where you were" else "Where they are", 0.dp, onMenu)
            if (!m.outgoing) {
                Row(
                    Modifier
                        .padding(top = 4.dp)
                        .springClick(
                            pressed = 0.94f,
                            haptic = true,
                            surface = Modifier
                                .clip(CircleShape)
                                .background(Color.White),
                            onClick = onCallBack,
                        )
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_call), contentDescription = null, tint = HangUpRed, modifier = Modifier.size(18.dp))
                    Text("Call $peerName", style = MaterialTheme.typography.labelLarge, color = HangUpRed)
                }
            }
        }
        MsgType.ARRIVED -> {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    painterResource(R.drawable.ic_check_circle),
                    contentDescription = null,
                    tint = if (m.outgoing) Color.White else CallGreen,
                    modifier = Modifier.size(22.dp),
                )
                Text(m.text ?: "Arrived safely", style = MaterialTheme.typography.bodyLarge)
            }
        }
        MsgType.CALL, MsgType.SYSTEM -> Text(ChatText.preview(m))
    }
    if (m.type == MsgType.LOCATION && m.lat == null) {
        Text("(no position)", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun VoiceNote(m: ChatMessage) {
    val playing by Graph.player.playing.collectAsStateWithLifecycle()
    val mine = playing?.takeIf { it.id == m.id }
    val file = m.media?.let(::File)?.takeIf { it.exists() }
    val content = LocalContentColor.current
    // Yours sit on the palette's gradient: a white button there, a gradient one on theirs.
    val onColour = m.outgoing
    Row(
        Modifier.width(240.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        when {
            file != null -> {
                val pause = mine != null && !mine.paused
                Box(
                    Modifier
                        .size(42.dp)
                        .springClick(
                            pressed = 0.88f,
                            onClickLabel = if (pause) "Pause" else "Play",
                            surface = Modifier
                                .clip(CircleShape)
                                .background(if (onColour) SolidColor(Color.White) else heroBrush()),
                        ) {
                            Graph.player.toggle(m.id, file)
                            if (!m.outgoing) Graph.chats.markPlayed(m.id)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    val iconTint = if (onColour) MaterialTheme.colorScheme.heroColors().first() else Color.White
                    AnimatedContent(
                        targetState = pause,
                        transitionSpec = {
                            (scaleIn(Springs.bouncy(), initialScale = 0.4f) + fadeIn(Springs.effect()))
                                .togetherWith(scaleOut(Springs.effect(), targetScale = 0.4f) + fadeOut(Springs.effect()))
                        },
                        label = "playPause",
                    ) { p ->
                        Icon(
                            painterResource(if (p) R.drawable.ic_pause else R.drawable.ic_play),
                            contentDescription = if (p) "Pause" else "Play",
                            tint = iconTint,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
            m.mediaPending -> Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = content)
            }
            else -> Icon(painterResource(R.drawable.ic_error), contentDescription = null, modifier = Modifier.size(24.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (file == null && !m.mediaPending) {
                Text("Voice message no longer available", style = MaterialTheme.typography.bodySmall)
            } else {
                val target = mine?.let { if (it.durationMs > 0) it.positionMs.toFloat() / it.durationMs else 0f } ?: 0f
                val progress by animateFloatAsState(target.coerceIn(0f, 1f), tween(250, easing = LinearEasing), label = "voice")
                VoiceWave(
                    seed = m.id.hashCode(),
                    progress = progress,
                    color = content,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(30.dp)
                        .then(
                            // While it's the one playing (or paused): tap or slide along it to jump.
                            if (mine != null) {
                                Modifier
                                    .pointerInput(m.id) { detectTapGestures { Graph.player.seekTo(it.x / size.width) } }
                                    .pointerInput(m.id) {
                                        detectHorizontalDragGestures { change, _ ->
                                            change.consume()
                                            Graph.player.seekTo(change.position.x / size.width)
                                        }
                                    }
                            } else {
                                Modifier
                            },
                        ),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        ChatText.duration(mine?.positionMs ?: m.durationMs),
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = content.copy(alpha = 0.8f),
                    )
                    Spacer(Modifier.weight(1f))
                    val heard = if (m.outgoing) m.data.optBoolean("heard") else m.played
                    if (!heard && !m.outgoing) {
                        StatusDot(MaterialTheme.colorScheme.primary, size = 6.dp)
                        Text("New", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    } else if (m.outgoing && heard) {
                        Text("Listened", style = MaterialTheme.typography.labelSmall, color = content.copy(alpha = 0.8f))
                    }
                }
            }
        }
    }
}

/**
 * A voice note as a row of bars, filling in as it plays. The outline is drawn from the message
 * (the same every time), not from the sound itself.
 */
@Composable
private fun VoiceWave(seed: Int, progress: Float, color: Color, modifier: Modifier) {
    val bars = remember(seed) { waveShape(seed) }
    Canvas(modifier) {
        val n = bars.size
        val gap = 2.5.dp.toPx()
        val w = ((size.width - gap * (n - 1)) / n).coerceAtLeast(1f)
        val played = progress * n
        for (i in 0 until n) {
            val h = size.height * bars[i]
            val a = when {
                i + 1 <= played -> 1f
                i < played -> 0.35f + 0.65f * (played - i)
                else -> 0.35f
            }
            drawRoundRect(
                color.copy(alpha = color.alpha * a),
                topLeft = Offset(i * (w + gap), (size.height - h) / 2f),
                size = Size(w, h),
                cornerRadius = CornerRadius(w / 2f),
            )
        }
    }
}

private fun waveShape(seed: Int): FloatArray {
    val random = Random(seed.toLong())
    val raw = FloatArray(30) { 0.18f + random.nextFloat() * 0.82f }
    // Smoothed so it reads as speech rather than noise, and tapered at both ends.
    return FloatArray(raw.size) { i ->
        val before = raw[(i - 1).coerceAtLeast(0)]
        val after = raw[(i + 1).coerceAtMost(raw.size - 1)]
        val taper = minOf(1f, (minOf(i, raw.size - 1 - i) + 1) / 4f)
        ((before + 2 * raw[i] + after) / 4f * (0.45f + 0.55f * taper)).coerceIn(0.14f, 1f)
    }
}

@Composable
private fun PhotoThumb(m: ChatMessage, onOpen: (File) -> Unit, onMenu: () -> Unit) {
    val file = m.media?.let(::File)?.takeIf { it.exists() }
    val bitmap by produceState<ImageBitmap?>(null, m.media) {
        value = file?.let { withContext(Dispatchers.IO) { Photos.thumbnail(it, 720)?.asImageBitmap() } }
    }
    val w = m.data.optInt("w", 4).coerceAtLeast(1)
    val h = m.data.optInt("h", 3).coerceAtLeast(1)
    val content = LocalContentColor.current
    Box(
        Modifier
            .width(248.dp)
            .aspectRatio((w.toFloat() / h).coerceIn(0.6f, 1.8f))
            .then(
                if (file != null) {
                    Modifier.springClick(
                        pressed = 0.97f,
                        onClickLabel = "Open photo",
                        onLongClickLabel = MESSAGE_OPTIONS,
                        onLongClick = onMenu,
                        surface = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(content.copy(alpha = 0.1f)),
                    ) { onOpen(file) }
                } else {
                    Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(content.copy(alpha = 0.1f))
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Crossfade(targetState = bitmap, animationSpec = tween(300), label = "photo") { image ->
            if (image != null) {
                Image(image, contentDescription = "Photo", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    when {
                        m.mediaPending -> CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp, color = content)
                        file == null -> Text(
                            "Photo no longer available",
                            style = MaterialTheme.typography.bodySmall,
                            color = content.copy(alpha = 0.75f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LocationBody(m: ChatMessage, title: String, inset: Dp, onMenu: () -> Unit) {
    val context = LocalContext.current
    val lat = m.lat ?: return
    val lng = m.lng ?: return
    val open = { openMap(context, lat, lng, title) }
    Column(Modifier.width(248.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MapTile(onClick = open, onMenu = onMenu)
        Row(Modifier.padding(horizontal = inset), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val accuracy = m.data.optDouble("acc", Double.NaN)
                Text(
                    if (accuracy.isNaN()) "%.5f, %.5f".format(lat, lng) else "Within about ${accuracy.toInt()} m",
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalContentColor.current.copy(alpha = 0.78f),
                )
            }
            BubbleChip("Open map", onClick = open)
        }
    }
}

/**
 * A drawn hint of a map (streets on a grid, a pin): not the real place, which the map app shows
 * when this is tapped.
 */
@Composable
private fun MapTile(onClick: () -> Unit, onMenu: () -> Unit) {
    val content = LocalContentColor.current
    Box(
        Modifier
            .fillMaxWidth()
            .height(116.dp)
            .springClick(
                pressed = 0.97f,
                onClickLabel = "Open map",
                onLongClickLabel = MESSAGE_OPTIONS,
                onLongClick = onMenu,
                surface = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(content.copy(alpha = 0.08f)),
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.matchParentSize()) {
            val step = 22.dp.toPx()
            val grid = content.copy(alpha = 0.07f)
            var x = step / 2f
            while (x < size.width) {
                drawLine(grid, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                x += step
            }
            var y = step / 2f
            while (y < size.height) {
                drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                y += step
            }
            val road = content.copy(alpha = 0.16f)
            drawLine(road, Offset(-10f, size.height * 0.78f), Offset(size.width + 10f, size.height * 0.34f), 7.dp.toPx(), StrokeCap.Round)
            drawLine(road, Offset(size.width * 0.28f, -10f), Offset(size.width * 0.64f, size.height + 10f), 5.dp.toPx(), StrokeCap.Round)
        }
        PulseRings(content, Modifier.size(70.dp), rings = 2, reach = 0.5f) {
            Box(
                Modifier
                    .size(34.dp)
                    .dropShadow(CircleShape, Shadow(radius = 10.dp, color = HangUpRed, offset = DpOffset(0.dp, 3.dp), alpha = 0.4f))
                    .clip(CircleShape)
                    .background(HangUpBrush)
                    .border(2.dp, Color.White, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(R.drawable.ic_place), contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** A small button inside a bubble, in the bubble's text colour. */
@Composable
internal fun BubbleChip(text: String, strong: Boolean = false, onClick: () -> Unit) {
    val content = if (strong) Color.White else LocalContentColor.current
    val ground = if (strong) heroBrush() else SolidColor(content.copy(alpha = 0.14f))
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = content,
        maxLines = 1,
        modifier = Modifier
            .springClick(
                pressed = 0.94f,
                surface = Modifier
                    .clip(CircleShape)
                    .background(ground),
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

/** Opens a map app at the point, or the browser if there's none. */
fun openMap(context: Context, lat: Double, lng: Double, label: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, ChatNotifications.mapUri(lat, lng, label)))
    } catch (_: ActivityNotFoundException) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Locator.mapLink(lat, lng).toUri()))
        } catch (_: ActivityNotFoundException) {
            context.toast("No app here can show maps.")
        }
    }
}

/** A call in the conversation: a glass pill (red if you missed it). Tap to call back. */
@Composable
private fun CallLine(m: ChatMessage, onCallBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val missed = !m.outgoing && m.data.optString("outcome") in setOf("missed", "cancelled", "failed")
    val accent = if (missed) MaterialTheme.colorScheme.error else CallGreen
    Box(
        modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .springClick(
                    pressed = 0.95f,
                    onClickLabel = "Call back",
                    surface = Modifier.glass(CircleShape, GlassLevel.Card, shadow = false),
                    onClick = onCallBack,
                )
                .padding(start = 6.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(R.drawable.ic_call), contentDescription = null, tint = accent, modifier = Modifier.size(15.dp))
            }
            Text(
                ChatText.call(m),
                style = MaterialTheme.typography.labelLarge,
                color = if (missed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                DateFormat.getTimeFormat(context).format(m.sortAt),
                style = MaterialTheme.typography.labelSmall.tabular(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * The box at the bottom: text, or a voice note being recorded; stickers, photo, video and location
 * buttons. [recordNow]: starts a voice note right away, once (told by [onRecordNow]).
 */
@Composable
internal fun Composer(
    peer: String,
    enabled: Boolean,
    inCall: Boolean,
    recordNow: Boolean = false,
    onRecordNow: () -> Unit = {},
    onOpenStickers: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val text = rememberTextFieldState()
    val panel = rememberStickerSpace(peer)
    var pasted by remember { mutableStateOf<Uri?>(null) }
    var attachMenu by remember { mutableStateOf(false) }
    var locating by remember { mutableStateOf(false) }
    var confirmLocation by remember { mutableStateOf(false) }
    val recorder = remember { VoiceRecorder(context.applicationContext) { Graph.calls.log(it) } }
    val recording by recorder.recording.collectAsStateWithLifecycle()
    val elapsed by recorder.elapsedMs.collectAsStateWithLifecycle()
    DisposableEffect(Unit) { onDispose { recorder.cancel() } }

    fun startRecording() {
        if (inCall) {
            context.toast("You can't record a voice message during a call.")
            return
        }
        panel.close()
        scope.launch {
            val file = Graph.chats.newMediaFile("voice", "m4a")
            val result = recorder.record(file, VoiceRecorder.Options(input = AudioPorts.preferredMic(context)))
            if (result != null) Graph.chats.sendVoice(peer, result.file, result.durationMs)
        }
    }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startRecording() else context.toast("Voice messages need the microphone.")
    }
    // After a call that wasn't answered: start the voice message right away.
    LaunchedEffect(recordNow, enabled) {
        if (recordNow && enabled) {
            onRecordNow()
            if (context.isGranted(Manifest.permission.RECORD_AUDIO)) startRecording() else micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) Graph.chats.sendPicked(peer, uri) { problem -> context.applicationContext.toast(problem) }
    }

    fun shareLocation() {
        if (!Locator.isEnabled(context)) {
            context.toast("Turn on location in the phone's settings first.")
            return
        }
        locating = true
        scope.launch {
            val fix = Locator.current(context)
            locating = false
            if (fix == null) {
                context.toast("Couldn't find where you are. Try again in the open.")
            } else {
                Graph.chats.sendLocation(peer, fix.lat, fix.lng, fix.accuracyM)
            }
        }
    }
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.any { it }) shareLocation() else context.toast("Sharing where you are needs location access.")
    }

    StickerSpace(
        panel,
        Modifier
            .fillMaxWidth()
            .frosted(RectangleShape, GlassLevel.Bar, edge = false),
        stickers = { space ->
            val book by Graph.stickers.book.collectAsStateWithLifecycle()
            LaunchedEffect(Unit) { Graph.stickers.load() }
            StickerPanel(
                book,
                onSend = { s ->
                    Graph.chats.sendSticker(peer, s)
                    Graph.stickers.used(s)
                },
                onAdd = onOpenStickers,
                actions = remember { YourStickers },
                modifier = Modifier.fillMaxSize(),
                bottomSpace = space,
            )
        },
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (LocalDarkTheme.current) 0.25f else 0.4f)),
        )
        AnimatedContent(
            targetState = recording,
            transitionSpec = {
                (fadeIn(tween(220, delayMillis = 60)) + slideInVertically(Springs.spatial()) { it / 2 })
                    .togetherWith(fadeOut(tween(120)))
                    .using(SizeTransform(clip = false))
            },
            label = "composer",
        ) { isRecording ->
            if (isRecording) {
                RecordingRow(
                    recorder = recorder,
                    elapsed = elapsed,
                    onCancel = { recorder.cancel() },
                    onSend = { recorder.stop() },
                )
            } else {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box {
                        // The plus turns into a cross while its menu is open.
                        val turn by animateFloatAsState(if (attachMenu) 45f else 0f, Springs.bouncy(), label = "attach")
                        GlassIconButton(
                            R.drawable.ic_add,
                            "Attach",
                            modifier = Modifier.graphicsLayer { rotationZ = turn },
                            size = 48.dp,
                            enabled = enabled,
                            level = GlassLevel.Card,
                        ) { attachMenu = true }
                        GlassMenu(expanded = attachMenu, onDismissRequest = { attachMenu = false }, offset = DpOffset(0.dp, (-8).dp)) {
                            GlassMenuItem("Photo or video", icon = R.drawable.ic_photo, onClick = {
                                attachMenu = false
                                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                            })
                            GlassMenuItem("Where I am", icon = R.drawable.ic_place, onClick = {
                                attachMenu = false
                                confirmLocation = true
                            })
                        }
                    }
                    MessageField(
                        text = text,
                        enabled = enabled,
                        placeholder = if (locating) "Finding where you are…" else "Message",
                        stickersOpen = panel.open,
                        onStickers = { if (panel.open) panel.type() else panel.show() },
                        onPicture = { uri, fromKeyboard ->
                            if (fromKeyboard) {
                                Graph.chats.sendFromKeyboard(peer, uri, onPicture = { pasted = it }, onProblem = { context.applicationContext.toast(it) })
                            } else {
                                pasted = uri
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(panel.field)
                            .onFocusChanged { if (it.isFocused) panel.typing() },
                    )
                    SendButton(
                        hasText = text.text.isNotBlank(),
                        enabled = enabled,
                        onSend = { if (Graph.chats.sendText(peer, text.text.toString())) text.clearText() },
                        onRecord = {
                            if (context.isGranted(Manifest.permission.RECORD_AUDIO)) startRecording() else micPermission.launch(Manifest.permission.RECORD_AUDIO)
                        },
                    )
                }
            }
        }
    }

    pasted?.let { uri ->
        PastedPicture(uri, onDismiss = { pasted = null }) {
            pasted = null
            Graph.chats.sendPicked(peer, uri) { problem -> context.applicationContext.toast(problem) }
        }
    }

    if (confirmLocation) {
        GlassDialog(
            onDismissRequest = { confirmLocation = false },
            icon = {
                IconBubble(R.drawable.ic_place, size = 52.dp)
            },
            title = { Text("Send where you are?") },
            text = { Text("Sends your current position once. It isn't updated after that.") },
            confirmButton = {
                HeroButton("Send", icon = R.drawable.ic_send, onClick = {
                    confirmLocation = false
                    if (Locator.hasPermission(context)) {
                        shareLocation()
                    } else {
                        locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    }
                })
            },
            dismissButton = { TextButton(onClick = { confirmLocation = false }) { Text("Cancel") } },
        )
    }
}

/**
 * The text box: a glass pill that grows to five lines, with the sticker button at its end.
 * [onPicture]: the keyboard gave a sticker, GIF or picture (true), or one was pasted (false).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageField(
    text: TextFieldState,
    enabled: Boolean,
    placeholder: String,
    stickersOpen: Boolean,
    onStickers: () -> Unit,
    onPicture: (Uri, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val picture by rememberUpdatedState(onPicture)
    val pictures = remember {
        ReceiveContentListener { content ->
            if (!content.hasMediaType(MediaType.Image)) return@ReceiveContentListener content
            content.consume { item ->
                val uri = item.uri
                if (uri != null) picture(uri, content.source == TransferableContent.Source.Keyboard)
                uri != null
            }
        }
    }
    BasicTextField(
        state = text,
        enabled = enabled,
        inputTransformation = remember { InputTransformation { if (length > Chats.MAX_TEXT) delete(Chats.MAX_TEXT, length) } },
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 5),
        modifier = modifier
            .contentReceiver(pictures)
            .heightIn(min = 48.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.5f }
            .glass(RoundedCornerShape(24.dp), GlassLevel.Card, shadow = false),
        decorator = { field ->
            Row(verticalAlignment = Alignment.Bottom) {
                Box(
                    Modifier
                        .weight(1f)
                        .padding(start = 18.dp, top = 13.dp, bottom = 13.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (text.text.isEmpty()) {
                        Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, maxLines = 1)
                    }
                    field()
                }
                Box(
                    Modifier
                        .size(48.dp)
                        .springClick(
                            enabled = enabled,
                            pressed = 0.86f,
                            onClickLabel = if (stickersOpen) "Keyboard" else "Stickers",
                            surface = Modifier.clip(CircleShape),
                            onClick = onStickers,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Crossfade(targetState = stickersOpen, animationSpec = tween(160), label = "stickers") { open ->
                        Icon(
                            painterResource(if (open) R.drawable.ic_keyboard else R.drawable.ic_sticker),
                            contentDescription = if (open) "Keyboard" else "Stickers",
                            tint = if (open) colors.primary else colors.onSurfaceVariant,
                            modifier = Modifier.size(23.dp),
                        )
                    }
                }
            }
        },
    )
}

/** A picture was pasted into the message box, or came from the keyboard: asks before it goes out. */
@Composable
private fun PastedPicture(uri: Uri, onDismiss: () -> Unit, onSend: () -> Unit) {
    GlassDialog(
        onDismissRequest = onDismiss,
        title = { Text("Send this picture?") },
        text = {
            StickerThumb(
                "pasted $uri",
                uri,
                "The picture to send",
                Modifier
                    .fillMaxWidth()
                    .height(220.dp),
                side = 320.dp,
            )
        },
        confirmButton = { HeroButton("Send", icon = R.drawable.ic_send, onClick = onSend) },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private object YourStickers : StickerActions {
    override fun like(sticker: Sticker, on: Boolean) = Graph.stickers.like(sticker, on)
    override fun forgetUse(sticker: Sticker) = Graph.stickers.forgetUse(sticker)
    override fun removeFromPack(pack: String, sticker: Sticker) = Graph.stickers.removeFromPack(pack, sticker)
}

/** Send when there's text, else record a voice note: one glowing button that changes its icon. */
@Composable
private fun SendButton(hasText: Boolean, enabled: Boolean, onSend: () -> Unit, onRecord: () -> Unit) {
    val glow = MaterialTheme.colorScheme.heroColors().first()
    Box(
        Modifier
            .size(48.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .springClick(
                enabled = enabled,
                pressed = 0.86f,
                haptic = true,
                onClickLabel = if (hasText) "Send" else "Record a voice message",
                surface = Modifier
                    .dropShadow(CircleShape, Shadow(radius = 14.dp, color = glow, offset = DpOffset(0.dp, 5.dp), alpha = 0.35f))
                    .clip(CircleShape)
                    .background(heroBrush())
                    .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.4f), Color.Transparent)), CircleShape),
            ) { if (hasText) onSend() else onRecord() },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = hasText,
            transitionSpec = {
                (scaleIn(Springs.bouncy(), initialScale = 0.3f) + fadeIn(Springs.effect()))
                    .togetherWith(scaleOut(Springs.effect(), targetScale = 0.3f) + fadeOut(Springs.effect()))
            },
            label = "send",
        ) { send ->
            Icon(
                painterResource(if (send) R.drawable.ic_send else R.drawable.ic_mic),
                contentDescription = if (send) "Send" else "Record a voice message",
                tint = Color.White,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

/** Recording a voice note: cancel, a red dot and the time, the voice as live bars, send. */
@Composable
private fun RecordingRow(recorder: VoiceRecorder, elapsed: Long, onCancel: () -> Unit, onSend: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        GlassIconButton(
            R.drawable.ic_delete,
            "Cancel the voice message",
            size = 48.dp,
            tint = MaterialTheme.colorScheme.error,
            level = GlassLevel.Card,
            onClick = onCancel,
        )
        Row(
            Modifier
                .weight(1f)
                .height(48.dp)
                .glass(CircleShape, GlassLevel.Card, shadow = false)
                .padding(start = 8.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            StatusDot(HangUpRed, size = 9.dp, pulse = true)
            Text(ChatText.duration(elapsed), style = MaterialTheme.typography.titleSmall.tabular())
            LiveWave(
                recorder,
                MaterialTheme.colorScheme.primary,
                Modifier
                    .weight(1f)
                    .padding(start = 6.dp)
                    .height(26.dp),
            )
        }
        SendButton(hasText = true, enabled = true, onSend = onSend, onRecord = {})
    }
}

/** The last few seconds of the microphone's loudness, newest on the right. */
@Composable
private fun LiveWave(recorder: VoiceRecorder, color: Color, modifier: Modifier) {
    val history = remember { mutableStateListOf<Float>() }
    LaunchedEffect(recorder) {
        while (true) {
            history.add(recorder.level.value)
            if (history.size > 72) history.removeAt(0)
            delay(55)
        }
    }
    Canvas(modifier) {
        val bar = 3.dp.toPx()
        val gap = 2.dp.toPx()
        val slots = ((size.width + gap) / (bar + gap)).toInt().coerceAtLeast(1)
        val shown = history.takeLast(slots)
        val start = size.width - shown.size * (bar + gap) + gap
        shown.forEachIndexed { i, level ->
            val h = (0.14f + 0.86f * sqrt(level.coerceIn(0f, 1f))) * size.height
            // Older bars fade towards the left.
            val a = 0.3f + 0.7f * (i + 1f) / shown.size
            drawRoundRect(
                color.copy(alpha = a),
                topLeft = Offset(start + i * (bar + gap), (size.height - h) / 2f),
                size = Size(bar, h),
                cornerRadius = CornerRadius(bar / 2f),
            )
        }
    }
}

/** A photo over the blurred chat: pinch or double-tap to zoom, tap to close. */
@Composable
private fun PhotoViewer(file: File, onClose: () -> Unit) {
    val bitmap by produceState<ImageBitmap?>(null, file) {
        value = withContext(Dispatchers.IO) { Photos.thumbnail(file, 2000)?.asImageBitmap() }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BlurBehindWindow(radius = 36.dp)
        val shown = remember { Animatable(0f) }
        LaunchedEffect(Unit) { shown.animateTo(1f, Springs.spatial()) }
        var zoom by remember { mutableFloatStateOf(1f) }
        var pan by remember { mutableStateOf(Offset.Zero) }
        val scope = rememberCoroutineScope()
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = shown.value.coerceIn(0f, 1f) }
                .background(Color.Black.copy(alpha = 0.88f))
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { onClose() },
                        onDoubleTap = {
                            val from = zoom
                            val to = if (zoom > 1.05f) 1f else 2.5f
                            if (to == 1f) pan = Offset.Zero
                            scope.launch { animate(from, to, animationSpec = Springs.spatial()) { v, _ -> zoom = v } }
                        },
                    )
                }
                .pointerInput(Unit) {
                    detectTransformGestures { _, move, scale, _ ->
                        zoom = (zoom * scale).coerceIn(1f, 5f)
                        pan = if (zoom <= 1.01f) Offset.Zero else pan + move
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val image = bitmap
            if (image != null) {
                Image(
                    image,
                    contentDescription = "Photo",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val enter = 0.9f + 0.1f * shown.value
                            scaleX = zoom * enter
                            scaleY = zoom * enter
                            translationX = pan.x
                            translationY = pan.y
                        },
                )
            } else {
                CircularProgressIndicator(color = Color.White)
            }
            GlassIconButton(
                R.drawable.ic_close,
                "Close",
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(12.dp),
                tint = Color.White,
                onClick = onClose,
            )
        }
    }
}

/** The local calendar day of [at], as a number. */
private fun dayKey(at: Long): Long {
    val c = Calendar.getInstance().apply { timeInMillis = at }
    return c.get(Calendar.YEAR) * 1000L + c.get(Calendar.DAY_OF_YEAR)
}
