package com.audiorouter.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.audiorouter.APP_NAME
import com.audiorouter.BuildConfig
import com.audiorouter.Graph
import com.audiorouter.R
import com.audiorouter.chat.Chats
import com.audiorouter.data.FriendCode
import com.audiorouter.ui.design.GlassButton
import com.audiorouter.ui.design.GlassDialog
import com.audiorouter.ui.design.GlassTopBar
import com.audiorouter.ui.design.HeroButton
import com.audiorouter.ui.design.ScreenScaffold
import kotlinx.coroutines.launch

/**
 * Adding people: show your friend code (and its QR code and link) to them, or enter or scan
 * theirs. Either way round makes you each other's contacts.
 */
@Composable
fun AddPeopleScreen(vm: AppViewModel, initialCode: String?, onBack: () -> Unit, onAdded: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val code by vm.friendCode.collectAsStateWithLifecycle()
    val sync by vm.chatSync.collectAsStateWithLifecycle()
    var input by rememberSaveable { mutableStateOf(initialCode?.let(FriendCode::format).orEmpty()) }
    var adding by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var confirmNewCode by remember { mutableStateOf(false) }
    var renewing by remember { mutableStateOf(false) }

    // The code comes with the contact list; fetch it if this phone doesn't have it yet.
    LaunchedEffect(Unit) { if (code == null) vm.refreshPeople() }

    fun add(text: String) {
        if (adding) return
        adding = true
        problem = null
        scope.launch {
            when (val result = Graph.chats.addContact(text)) {
                is Chats.AddResult.Added -> {
                    context.toast(if (result.isNew) "${result.person.name} is now a contact" else "${result.person.name} was already a contact")
                    onAdded(result.person.uid)
                }
                is Chats.AddResult.Failed -> problem = result.message
            }
            adding = false
        }
    }

    // Opened from a friend-code link: add them right away.
    var autoAdded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(initialCode) {
        if (initialCode != null && !autoAdded) {
            autoAdded = true
            add(initialCode)
        }
    }

    val list = rememberLazyListState()
    val scrolled by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 0 } }
    ScreenScaffold(
        topBar = { GlassTopBar("Add people", onBack = onBack, solid = scrolled) },
    ) { padding ->
        LazyColumn(
            Modifier
                .fillMaxSize()
                .imePadding(),
            state = list,
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding(),
                bottom = 24.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { SectionHeader("Your code") }
            item {
                CardColumn {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val current = code
                        if (current == null) {
                            if (sync.serverTooOld) {
                                Text(
                                    "Your code appears once the server is updated (npx wrangler deploy in server/worker).",
                                    style = MaterialTheme.typography.bodyMedium,
                                    textAlign = TextAlign.Center,
                                )
                            } else if (sync.problem != null) {
                                Text(sync.problem.orEmpty(), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                                GlassButton("Try again", onClick = { vm.refreshPeople() }, icon = R.drawable.ic_refresh)
                            } else {
                                CircularProgressIndicator()
                            }
                        } else {
                            val link = FriendCode.link(BuildConfig.SERVER_URL, current)
                            Text(
                                "Show this to a friend. Their phone's camera opens the app (or a page that explains it).",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            // Always dark on white (cameras need it), on a tile glowing in the palette.
                            val tile = RoundedCornerShape(24.dp)
                            QrImage(
                                link,
                                modifier = Modifier
                                    .padding(top = 4.dp)
                                    .fillMaxWidth(0.72f)
                                    .dropShadow(tile, Shadow(radius = 28.dp, color = MaterialTheme.colorScheme.primary, offset = DpOffset(0.dp, 10.dp), alpha = 0.3f))
                                    .clip(tile),
                                description = "QR code with your friend code",
                            )
                            Text(
                                FriendCode.format(current),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 30.sp,
                                letterSpacing = 3.sp,
                                style = MaterialTheme.typography.headlineMedium,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                HeroButton(
                                    "Share",
                                    onClick = {
                                        val text = "Add me on $APP_NAME: $link (my code: ${FriendCode.format(current)})"
                                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                                        context.startActivity(Intent.createChooser(send, "Share your code"))
                                    },
                                    modifier = Modifier.weight(1f),
                                    icon = R.drawable.ic_share,
                                )
                                GlassButton(
                                    "Copy",
                                    onClick = { context.copyText("Friend code", FriendCode.format(current)) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 52.dp),
                                    icon = R.drawable.ic_content_copy,
                                )
                            }
                            TextButton(onClick = { confirmNewCode = true }, enabled = !renewing) {
                                Text(if (renewing) "Getting a new code…" else "Get a new code")
                            }
                        }
                    }
                }
            }

            item { SectionHeader("Add someone") }
            item {
                CardColumn {
                    Column(Modifier.aboveKeyboard().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(
                            value = input,
                            onValueChange = { input = it.uppercase().take(40) },
                            label = { Text("Their code") },
                            placeholder = { Text("ABCD-2345") },
                            singleLine = true,
                            enabled = !adding,
                            isError = problem != null,
                            supportingText = problem?.let { { Text(it) } },
                            shape = MaterialTheme.shapes.medium,
                            colors = glassFieldColors(),
                            textStyle = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace, letterSpacing = 2.sp),
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { if (input.isNotBlank()) add(input) }),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            HeroButton(
                                if (adding) "Adding…" else "Add",
                                onClick = { add(input) },
                                enabled = !adding && input.isNotBlank(),
                                icon = R.drawable.ic_person_add,
                                loading = adding,
                            )
                            GlassButton(
                                "Scan their code",
                                onClick = {
                                    scanQr(
                                        context,
                                        onResult = { scanned ->
                                            if (scanned != null) {
                                                input = FriendCode.normalize(scanned)?.let(FriendCode::format) ?: scanned.take(40)
                                                add(scanned)
                                            }
                                        },
                                        onError = { problem = it },
                                    )
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 52.dp),
                                enabled = !adding,
                                icon = R.drawable.ic_qr_scan,
                            )
                        }
                    }
                }
            }
            item {
                Footnote(
                    "Only your contacts can call or message you. Adding someone also adds you to their list, " +
                        "and either of you can remove the other at any time.",
                )
            }
        }
    }

    if (confirmNewCode) {
        GlassDialog(
            onDismissRequest = { confirmNewCode = false },
            title = { Text("Get a new code?") },
            text = { Text("Your current code stops working, so people who have it can't add you with it. Your contacts stay.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmNewCode = false
                    renewing = true
                    scope.launch {
                        runCatching { Graph.account.newCode() }.onFailure { context.toast("Couldn't get a new code: ${it.message}") }
                        renewing = false
                    }
                }) { Text("New code") }
            },
            dismissButton = { TextButton(onClick = { confirmNewCode = false }) { Text("Cancel") } },
        )
    }
}
