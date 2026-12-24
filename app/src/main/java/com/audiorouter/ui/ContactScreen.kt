package com.audiorouter.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.audiorouter.Graph
import com.audiorouter.R
import com.audiorouter.chat.Contact
import com.audiorouter.data.E2e
import com.audiorouter.ui.design.GlassButton
import com.audiorouter.ui.design.GlassDialog
import com.audiorouter.ui.design.GlassTopBar
import com.audiorouter.ui.design.HeroButton
import com.audiorouter.ui.design.PulseRings
import com.audiorouter.ui.design.ScreenScaffold
import com.audiorouter.ui.design.StatusPill
import com.audiorouter.ui.theme.CallGreen
import com.audiorouter.ui.theme.CallGreenBrush
import com.audiorouter.ui.theme.avatarColor
import com.audiorouter.ui.theme.raised
import kotlinx.coroutines.launch

/** One contact: call or message them, what they're told about you, and removing them. */
@Composable
fun ContactScreen(
    peer: String,
    vm: AppViewModel,
    onBack: () -> Unit,
    onMessage: () -> Unit,
    onRemoved: () -> Unit,
    openCall: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val contact by remember(peer) { Graph.chats.contact(peer) }.collectAsStateWithLifecycle(initialValue = null)
    val call by vm.call.collectAsStateWithLifecycle()
    val callPerson = rememberCallLauncher(vm, openCall)
    var confirmRemove by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }

    val c = contact
    val list = rememberLazyListState()
    val scrolled by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 0 } }
    val pastHero by remember { derivedStateOf { list.firstVisibleItemIndex > 0 } }
    ScreenScaffold(
        topBar = { GlassTopBar(c?.name ?: "Contact", onBack = onBack, solid = scrolled, titleVisible = pastHero) },
    ) { padding ->
        if (c == null) return@ScreenScaffold
        LazyColumn(
            Modifier.fillMaxSize(),
            state = list,
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding(),
                bottom = 24.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                ContactHero(c, callEnabled = call == null, onCall = { callPerson(c.toPerson()) }, onMessage = onMessage)
            }

            if (!c.removed) {
                item { SectionHeader("While you ride") }
                item {
                    CardColumn {
                        ToggleRow(
                            icon = R.drawable.ic_star,
                            title = "Favourite",
                            subtitle = "Ride mode can answer their calls by itself, so you don't have to touch the phone.",
                            checked = c.favourite,
                            onChange = { Graph.chats.setFavourite(c.uid, it) },
                        )
                        ToggleRow(
                            icon = R.drawable.ic_shield,
                            title = "Tell them if I crash",
                            subtitle = "If a crash is detected (or you ask for help), they get a loud alert with where you are.",
                            checked = c.sos,
                            onChange = { Graph.chats.setSosContact(c.uid, it) },
                        )
                        ToggleRow(
                            icon = R.drawable.ic_home,
                            title = "Tell them when I arrive",
                            subtitle = "A \"reached safely\" message when your ride ends at one of your saved places.",
                            checked = c.arrival,
                            onChange = { Graph.chats.setArrivalContact(c.uid, it) },
                        )
                    }
                }
            }

            val theirKey = c.key
            if (theirKey != null) {
                item { SectionHeader("Privacy") }
                item {
                    CardColumn {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                IconBubble(R.drawable.ic_lock)
                                Text(
                                    "Messages with ${c.name} are end-to-end encrypted.",
                                    style = MaterialTheme.typography.bodyLarge,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            val code = remember(theirKey) {
                                runCatching { E2e.safetyCode(Graph.account.publicKey, theirKey) }.getOrNull()
                            }
                            if (code != null) {
                                Text(
                                    "To be sure, compare this number with the one on ${c.name}'s phone. It matches only if no one is in between.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    code,
                                    fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.titleMedium.copy(letterSpacing = 1.sp),
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 4.dp)
                                        .clip(MaterialTheme.shapes.medium)
                                        .background(MaterialTheme.colorScheme.raised)
                                        .padding(horizontal = 8.dp, vertical = 12.dp),
                                )
                            }
                        }
                    }
                }
            }

            item { SectionHeader("Manage") }
            item {
                CardColumn {
                    ActionRow(
                        icon = R.drawable.ic_delete,
                        title = "Clear chat",
                        subtitle = "Deletes your messages with ${c.name} from this phone",
                        onClick = { confirmClear = true },
                    )
                    if (!c.removed) {
                        ActionRow(
                            icon = R.drawable.ic_close,
                            title = "Remove ${c.name}",
                            subtitle = "You can't call or message each other until one of you adds the other again",
                            onClick = { confirmRemove = true },
                            enabled = !removing,
                        )
                    }
                }
            }
        }
    }

    val c2 = contact
    if (confirmClear && c2 != null) {
        GlassDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear your chat with ${c2.name}?") },
            text = { Text("The messages, voice notes, photos and videos are deleted from this phone. ${c2.name} keeps their copy.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClear = false
                        Graph.chats.clearConversation(c2.uid)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
    if (confirmRemove && c2 != null) {
        GlassDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove ${c2.name}?") },
            text = { Text("You disappear from each other's lists. Your chat history stays on this phone.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRemove = false
                        removing = true
                        scope.launch {
                            val problem = Graph.chats.removeContact(c2.uid)
                            removing = false
                            if (problem == null) onRemoved() else context.toast(problem)
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
        )
    }
}

/** Their face glowing in their own colour (rings while they ride), name, status, Call and Message. */
@Composable
internal fun ContactHero(c: Contact, callEnabled: Boolean, onCall: () -> Unit, onMessage: () -> Unit) {
    val glow = avatarColor(c.name)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PulseRings(MaterialTheme.colorScheme.tertiary, Modifier.size(156.dp), active = c.riding, reach = 0.3f) {
            Box(Modifier.dropShadow(CircleShape, Shadow(radius = 32.dp, color = glow, offset = DpOffset(0.dp, 12.dp), alpha = 0.45f))) {
                AvatarWithBadge(c.name, riding = c.riding, size = 112.dp)
            }
        }
        Text(c.name, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        if (c.riding) {
            StatusPill("Riding now", MaterialTheme.colorScheme.tertiary, pulse = true)
        } else {
            lastSeenText(c.seenAt)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (!c.removed) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                HeroButton(
                    "Call",
                    onClick = onCall,
                    modifier = Modifier.weight(1f),
                    icon = R.drawable.ic_call,
                    enabled = callEnabled,
                    brush = CallGreenBrush,
                    glow = CallGreen,
                )
                GlassButton(
                    "Message",
                    onClick = onMessage,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp),
                    icon = R.drawable.ic_chat,
                )
            }
        }
    }
}
