package com.audiorouter.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.audiorouter.APP_NAME
import com.audiorouter.Graph
import com.audiorouter.R
import com.audiorouter.call.CallPhase
import com.audiorouter.call.CallState
import com.audiorouter.chat.ChatSummary
import com.audiorouter.chat.ChatText
import com.audiorouter.chat.MsgState
import com.audiorouter.chat.MsgType
import com.audiorouter.data.Account
import com.audiorouter.data.Person
import com.audiorouter.data.RoomView
import com.audiorouter.rooms.RoomPhase
import com.audiorouter.ui.design.BottomBarSpacer
import com.audiorouter.ui.design.CallButton
import com.audiorouter.ui.design.GlassButton
import com.audiorouter.ui.design.GlassDialog
import com.audiorouter.ui.design.GlassIconButton
import com.audiorouter.ui.design.GlassLevel
import com.audiorouter.ui.design.HeroButton
import com.audiorouter.ui.design.LocalBottomBarSpace
import com.audiorouter.ui.design.PulseRings
import com.audiorouter.ui.design.Springs
import com.audiorouter.ui.design.appear
import com.audiorouter.ui.design.glass
import com.audiorouter.ui.design.glassFill
import com.audiorouter.ui.design.rememberLast
import com.audiorouter.ui.design.springClick
import com.audiorouter.ui.theme.CallGreen
import com.audiorouter.ui.theme.CallGreenBrush
import com.audiorouter.ui.theme.LiveCallBrush
import com.audiorouter.ui.theme.card
import com.audiorouter.ui.theme.heroBrush
import com.audiorouter.ui.theme.tabular
import java.util.Calendar

/** On the People tab until the build has both google-services.json (ringing) and the server address. */
@Composable
fun SetupScreen(pushReady: Boolean, serverReady: Boolean, onOpenAudio: () -> Unit, onOpenLab: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            Modifier.padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            BrandMark(size = 56.dp)
            Column {
                Text("Almost ready", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "Calling isn't set up in this build yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        CardColumn {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(
                    "Follow \"Set up calling\" in README.md, then build and install the app again.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                ChecklistRow(pushReady, "Ringing", "app/google-services.json, from your free Firebase project")
                ChecklistRow(serverReady, "Server address", "audioRouter.serverUrl in gradle.properties")
            }
        }
        Text(
            "Until then you can still test your devices and tune the call sound.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HeroButton("Open the Routing Lab", onClick = onOpenLab, icon = R.drawable.ic_tune, modifier = Modifier.fillMaxWidth())
        GlassButton("Choose devices and sound", onClick = onOpenAudio, icon = R.drawable.ic_headset, modifier = Modifier.fillMaxWidth())
        BottomBarSpacer()
    }
}

@Composable
private fun ChecklistRow(done: Boolean, title: String, detail: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (done) {
            Icon(
                painterResource(R.drawable.ic_check_circle),
                contentDescription = "Done",
                tint = CallGreen,
                modifier = Modifier.size(24.dp),
            )
        } else {
            Box(
                Modifier
                    .padding(2.dp)
                    .size(20.dp)
                    .border(2.dp, MaterialTheme.colorScheme.outline, CircleShape)
                    .semantics { contentDescription = "Missing" },
            )
        }
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** First start: pick the name other people see, or take over your account from your old phone. */
@Composable
fun WelcomeScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    WelcomeContent(
        busy = busy,
        error = error,
        onSignIn = { vm.signIn(it) },
        onScan = {
            scanQr(
                context,
                onResult = { text -> if (text != null) vm.importTransfer(text) },
                onError = { context.toast(it) },
            )
        },
    )
}

/** The welcome page itself, from its state. */
@Composable
internal fun WelcomeContent(busy: Boolean, error: String?, onSignIn: (String) -> Unit, onScan: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    val submit = { if (name.isNotBlank() && !busy) onSignIn(name) }

    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        PulseRings(
            MaterialTheme.colorScheme.primary,
            Modifier
                .appear(0)
                .size(150.dp),
            rings = 2,
            periodMs = 3200,
            reach = 0.32f,
        ) { BrandMark(size = 88.dp) }
        Text(
            "Welcome to $APP_NAME",
            style = MaterialTheme.typography.headlineLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.appear(1),
        )
        Text(
            "Free calls, messages and live rides between phones that have this app, with your helmet mic and your earphones working together.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.appear(2),
        )
        Row(
            Modifier.appear(3),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FeaturePill(R.drawable.ic_bluetooth, "Helmet mic")
            Text("+", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            FeaturePill(R.drawable.ic_headset, "Earphones")
        }
        Column(
            Modifier
                .fillMaxWidth()
                .aboveKeyboard()
                .padding(top = 8.dp)
                .appear(4)
                .glass(MaterialTheme.shapes.extraLarge)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("What should people call you?", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(Account.MAX_NAME) },
                label = { Text("Your name") },
                leadingIcon = { Icon(painterResource(R.drawable.ic_person), contentDescription = null) },
                singleLine = true,
                enabled = !busy,
                shape = MaterialTheme.shapes.medium,
                colors = glassFieldColors(),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Your contacts see this name. People add you with your friend code, which you'll find on the People tab.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HeroButton(
                if (busy) "Signing in…" else "Get started",
                onClick = submit,
                enabled = !busy && name.isNotBlank(),
                loading = busy,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        TextButton(
            onClick = onScan,
            enabled = !busy,
            modifier = Modifier.appear(5),
        ) {
            Icon(painterResource(R.drawable.ic_qr_scan), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Moving from another phone? Scan its code")
        }
        val shownError = rememberLast(error)
        AnimatedVisibility(
            visible = error != null,
            enter = fadeIn() + expandVertically(Springs.spatial()),
            exit = fadeOut() + shrinkVertically(Springs.spatial()),
        ) {
            Text(
                shownError.orEmpty(),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun FeaturePill(icon: Int, text: String) {
    Row(
        Modifier
            .glass(CircleShape, GlassLevel.Card, shadow = false)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

/** Home: what calls will use, anything that needs fixing, and your contacts with your chats. */
@Composable
fun PeopleScreen(
    vm: AppViewModel,
    openCall: () -> Unit,
    onOpenAudio: () -> Unit,
    onOpenChat: (String) -> Unit,
    onAddPeople: () -> Unit,
    onOpenRoom: () -> Unit,
) {
    val context = LocalContext.current
    val name by vm.name.collectAsStateWithLifecycle()
    val chats by vm.chats.collectAsStateWithLifecycle()
    val sync by vm.chatSync.collectAsStateWithLifecycle()
    val call by vm.call.collectAsStateWithLifecycle()
    val preview by vm.preview.collectAsStateWithLifecycle()
    val micKind by vm.micKind.collectAsStateWithLifecycle()
    val soundKind by vm.soundKind.collectAsStateWithLifecycle()
    val pendingCall by vm.pendingCall.collectAsStateWithLifecycle()
    val pushProblem by vm.pushProblem.collectAsStateWithLifecycle()

    var permissionTick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        permissionTick++
        vm.refreshDevices()
        onPauseOrDispose { }
    }

    val callPerson = rememberCallLauncher(vm, openCall) { permissionTick++ }
    val rooms = rememberRoomLauncher(onIn = onOpenRoom)
    val room by Graph.rooms.state.collectAsStateWithLifecycle()
    var pickingGroup by rememberSaveable { mutableStateOf(false) }

    // Ask once, right after signing in, for what calls need.
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionTick++
        vm.refreshDevices() // Bluetooth names appear once "Nearby devices" is allowed
    }
    var askedOnce by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!askedOnce) {
            askedOnce = true
            val missing = callPermissions().filterNot { context.isGranted(it) }
            if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
        }
    }

    val missingPermissions = remember(permissionTick) { callPermissions().filterNot { context.isGranted(it) } }
    val fullScreenBlocked = remember(permissionTick) {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            !context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
    }
    val liveCall = call?.takeIf { it.phase != CallPhase.ENDED }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = LocalBottomBarSpace.current + 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item { Greeting(name, Modifier.appear(0)) }
        item {
            AnimatedContent(
                targetState = liveCall != null,
                transitionSpec = { (fadeIn(tween(220, 80)) + scaleIn(initialScale = 0.96f)).togetherWith(fadeOut(tween(120))) },
                label = "hero",
                modifier = Modifier.appear(1),
            ) { onCall ->
                if (onCall && liveCall != null) {
                    LiveCallCard(liveCall, onReturn = openCall)
                } else {
                    val (mic, sound) = preview
                    RouteHero(
                        mic = mic,
                        sound = sound,
                        warning = routeWarning(mic, micKind, sound, soundKind),
                        title = "Your calls use",
                        onClick = onOpenAudio,
                    )
                }
            }
        }

        if (missingPermissions.isNotEmpty()) {
            item {
                InfoBanner(
                    title = "Allow ${missingPermissions.joinToString(" and ") { permissionName(it) }}",
                    text = "Needed to talk, to use your Bluetooth helmet, and to ring for calls and messages.",
                ) {
                    Button(onClick = { permissionLauncher.launch(callPermissions().toTypedArray()) }) { Text("Allow") }
                    BannerTextButton("App settings") {
                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
                    }
                }
            }
        }
        if (fullScreenBlocked) {
            item {
                InfoBanner(
                    title = "Allow full-screen calls",
                    text = "So an incoming call can show over the lock screen instead of only as a notification.",
                ) {
                    Button(onClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            context.startActivity(
                                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, "package:${context.packageName}".toUri()),
                            )
                        }
                    }) { Text("Open settings") }
                }
            }
        }
        pushProblem?.let { problem ->
            item { InfoBanner(title = "This phone can't be called yet", text = problem, tone = Tone.PROBLEM) }
        }
        if (sync.serverTooOld) {
            item {
                InfoBanner(
                    title = "The server needs updating",
                    text = "Contacts, messages and group rides need the latest server. On your computer, run " +
                        "\"npx wrangler deploy\" in server/worker. Calls keep working meanwhile.",
                    tone = Tone.PROBLEM,
                )
            }
        }

        item {
            SectionHeader("People") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (sync.refreshing) {
                        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        }
                    } else {
                        GlassIconButton(R.drawable.ic_refresh, "Refresh", size = 40.dp, level = GlassLevel.Card) { vm.refreshPeople() }
                    }
                    GlassIconButton(
                        R.drawable.ic_person_add,
                        "Add people",
                        size = 40.dp,
                        tint = MaterialTheme.colorScheme.primary,
                        level = GlassLevel.Card,
                        onClick = onAddPeople,
                    )
                }
            }
        }
        sync.problem?.let { problem ->
            item { RefreshProblem(problem) }
        }
        val list = chats
        when {
            list == null || (list.isEmpty() && !sync.loadedOnce && sync.problem == null) -> items(3) { PersonSkeleton() }
            list.isEmpty() -> item { EmptyPeople(onAddPeople) }
            else -> {
                itemsIndexed(list, key = { _, it -> it.contact.uid }) { index, summary ->
                    ChatRow(
                        summary,
                        callEnabled = liveCall == null,
                        modifier = Modifier
                            .animateItem()
                            .appear(index + 3),
                        onOpen = { onOpenChat(summary.contact.uid) },
                        onCall = { callPerson(summary.contact.toPerson()) },
                    )
                }
                item(key = "group-call") {
                    val inRoom = room?.let { it.phase != RoomPhase.ENDED } == true
                    CardColumn(Modifier.padding(top = 6.dp)) {
                        ActionRow(
                            icon = R.drawable.ic_people,
                            title = "Group call",
                            subtitle = when {
                                inRoom -> "You're in a group ${Graph.rooms.kindName} now."
                                liveCall != null -> "Hang up first."
                                else -> "Talk with several of your people at once, up to 6 together."
                            },
                            onClick = { pickingGroup = true },
                            enabled = !inRoom && liveCall == null,
                            chevron = true,
                        )
                    }
                }
            }
        }
    }

    if (pickingGroup) {
        PickPeopleDialog(
            title = "Group call",
            confirm = "Call",
            contacts = chats.orEmpty().map { it.contact }.filter { !it.removed },
            onConfirm = { uids, _ ->
                pickingGroup = false
                rooms.start(RoomView.KIND_CALL, uids, null)
            },
            onDismiss = { pickingGroup = false },
        )
    }

    pendingCall?.let { person ->
        GlassDialog(
            onDismissRequest = vm::clearPendingCall,
            icon = {
                Avatar(person.name, size = 56.dp)
            },
            title = { Text("Call ${person.name}?") },
            confirmButton = {
                HeroButton(
                    "Call",
                    icon = R.drawable.ic_call,
                    brush = CallGreenBrush,
                    glow = CallGreen,
                    onClick = {
                        vm.clearPendingCall()
                        callPerson(person)
                    },
                )
            },
            dismissButton = { TextButton(onClick = vm::clearPendingCall) { Text("Not now") } },
        )
    }
}

/**
 * Starts a call to a person, first asking for the mic (and the rest calls need) if missing.
 * [onPermissionsChanged]: after the permission dialog closes.
 */
@Composable
fun rememberCallLauncher(vm: AppViewModel, openCall: () -> Unit, onPermissionsChanged: () -> Unit = {}): (Person) -> Unit {
    val context = LocalContext.current
    var callAfterGrant by remember { mutableStateOf<Person?>(null) }
    val placeCall: (Person) -> Unit = { person ->
        val problem = vm.call(person)
        if (problem == null) openCall() else context.toast(problem)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        onPermissionsChanged()
        vm.refreshDevices()
        val person = callAfterGrant
        callAfterGrant = null
        if (person != null) {
            if (context.isGranted(Manifest.permission.RECORD_AUDIO)) placeCall(person) else context.toast("Calls need the microphone.")
        }
    }
    return { person ->
        if (context.isGranted(Manifest.permission.RECORD_AUDIO)) {
            placeCall(person)
        } else {
            callAfterGrant = person
            launcher.launch(callPermissions().toTypedArray())
        }
    }
}

@Composable
internal fun Greeting(name: String?, modifier: Modifier = Modifier) {
    val first = name?.trim()?.substringBefore(' ')?.takeIf { it.isNotEmpty() }
    Row(
        modifier
            .fillMaxWidth()
            .padding(top = 14.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                if (first != null) "Hi, $first" else "Hi there",
                style = MaterialTheme.typography.headlineLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "Call or message your people",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        BrandMark(size = 46.dp)
    }
}

@Composable
internal fun LiveCallCard(call: CallState, onReturn: () -> Unit) {
    val shape = MaterialTheme.shapes.large
    Row(
        Modifier
            .fillMaxWidth()
            .springClick(
                pressed = 0.98f,
                onClickLabel = if (call.ringsHere) "Open the call" else "Return to the call",
                surface = Modifier
                    .dropShadow(shape, Shadow(radius = 24.dp, color = CallGreen, offset = DpOffset(0.dp, 10.dp), alpha = 0.35f))
                    .clip(shape)
                    .background(LiveCallBrush)
                    .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.16f), Color.Transparent), endY = 240f))
                    .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.4f), Color.Transparent)), shape),
                onClick = onReturn,
            )
            .padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        PulseRings(Color.White, Modifier.size(64.dp), rings = 2, reach = 0.35f) {
            Avatar(
                call.peerName,
                size = 52.dp,
                modifier = Modifier.border(2.dp, Color.White.copy(alpha = 0.7f), CircleShape),
            )
        }
        Column(Modifier.weight(1f)) {
            Text(
                if (call.ringsHere) "Calling you" else "On a call with",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.85f),
            )
            Text(
                call.peerName,
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(callStatusText(call), style = MaterialTheme.typography.bodyMedium.tabular(), color = Color.White)
        }
        Box(
            Modifier
                .clip(CircleShape)
                .background(Color.White)
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text(if (call.ringsHere) "Open" else "Return", style = MaterialTheme.typography.labelLarge, color = CallGreen)
        }
    }
}

/** A contact: name, latest message (or when they were last around), unread count, call button. */
@Composable
internal fun ChatRow(
    summary: ChatSummary,
    callEnabled: Boolean,
    modifier: Modifier = Modifier,
    onOpen: () -> Unit,
    onCall: () -> Unit,
) {
    val context = LocalContext.current
    val contact = summary.contact
    val last = summary.last
    val unread = contact.unread > 0
    Row(
        modifier
            .fillMaxWidth()
            .springClick(pressed = 0.98f, onClickLabel = "Open chat", surface = Modifier.glass(MaterialTheme.shapes.large), onClick = onOpen)
            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AvatarWithBadge(contact.name, riding = contact.riding, size = 52.dp)
        Column(
            Modifier
                .weight(1f)
                .padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // The name (and its star) take all the room the time leaves.
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        contact.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (contact.favourite) {
                        Icon(
                            painterResource(R.drawable.ic_star),
                            contentDescription = "Favourite",
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier
                                .padding(start = 4.dp)
                                .size(16.dp),
                        )
                    }
                }
                if (last != null) {
                    Text(
                        shortTime(context, last.sortAt),
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = if (unread) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val (line, strong) = previewLine(summary)
                if (last != null && last.outgoing && last.type !in setOf(MsgType.CALL, MsgType.SYSTEM)) {
                    StateTick(last.state, Modifier.padding(end = 4.dp))
                }
                Text(
                    line,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (strong) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (unread) UnreadBadge(contact.unread)
            }
        }
        CallButton(onClick = onCall, enabled = callEnabled, contentDescription = "Call ${contact.name}")
    }
}

/** What the second line of a chat row says, and whether it's worth bold (unread). */
private fun previewLine(summary: ChatSummary): Pair<String, Boolean> {
    val contact = summary.contact
    val last = summary.last
    if (contact.riding) {
        val note = last?.let { ChatText.preview(it) }
        // (That says it already.)
        if (note != null && last.type == MsgType.LIVE && !last.outgoing && !last.liveIsOver()) return note to (contact.unread > 0)
        return (if (note != null) "🏍 Riding · $note" else "🏍 Riding now") to (contact.unread > 0)
    }
    if (last == null) return (lastSeenText(contact.seenAt) ?: "Say hello") to false
    val text = ChatText.preview(last)
    val prefix = if (last.outgoing && last.type != MsgType.CALL) "You: " else ""
    return (prefix + text) to (contact.unread > 0)
}

/** An avatar with a small motorbike badge (and a soft ring) while they ride. */
@Composable
fun AvatarWithBadge(name: String, riding: Boolean, size: androidx.compose.ui.unit.Dp) {
    Box {
        Avatar(
            name,
            size = size,
            modifier = if (riding) Modifier.border(2.dp, MaterialTheme.colorScheme.tertiary, CircleShape) else Modifier,
        )
        if (riding) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .graphicsLayer {
                        translationX = 3.dp.toPx()
                        translationY = 3.dp.toPx()
                    }
                    .size(size * 0.44f)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.tertiary)
                    .border(2.dp, glassFill(GlassLevel.Solid), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_ride),
                    contentDescription = "Riding",
                    tint = MaterialTheme.colorScheme.onTertiary,
                    modifier = Modifier.size(size * 0.26f),
                )
            }
        }
    }
}

@Composable
private fun UnreadBadge(count: Int) {
    Box(
        Modifier
            .padding(start = 8.dp)
            .defaultMinSize(minWidth = 22.dp, minHeight = 22.dp)
            .clip(CircleShape)
            .background(heroBrush())
            .padding(horizontal = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (count > 99) "99+" else count.toString(),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
        )
    }
}

/** Clock, one tick, two ticks, two blue ticks, or a red mark: where an outgoing message is. */
@Composable
fun StateTick(
    state: Int,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    readTint: Color = MaterialTheme.colorScheme.primary,
) {
    val (icon, color, label) = when (state) {
        MsgState.PENDING -> Triple(R.drawable.ic_schedule, tint, "Sending")
        MsgState.SENT -> Triple(R.drawable.ic_check, tint, "Sent")
        MsgState.DELIVERED -> Triple(R.drawable.ic_done_all, tint, "Delivered")
        MsgState.READ -> Triple(R.drawable.ic_done_all, readTint, "Read")
        else -> Triple(R.drawable.ic_error, MaterialTheme.colorScheme.error, "Not sent")
    }
    Icon(painterResource(icon), contentDescription = label, tint = color, modifier = modifier.size(16.dp))
}

/** A glass placeholder row with a light sweeping across it while the list loads. */
@Composable
internal fun PersonSkeleton() {
    val sweep by rememberInfiniteTransition(label = "loading").animateFloat(
        initialValue = -1f,
        targetValue = 2f,
        animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart),
        label = "sweep",
    )
    val block = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val shine = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)
    val brush = Brush.linearGradient(
        listOf(block, shine, block),
        start = Offset(sweep * 600f, 0f),
        end = Offset(sweep * 600f + 300f, 120f),
    )
    Row(
        Modifier
            .fillMaxWidth()
            .glass(MaterialTheme.shapes.large)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(brush),
        )
        Column(Modifier.padding(start = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier
                    .size(width = 140.dp, height = 14.dp)
                    .clip(CircleShape)
                    .background(brush),
            )
            Box(
                Modifier
                    .size(width = 90.dp, height = 10.dp)
                    .clip(CircleShape)
                    .background(brush),
            )
        }
    }
}

@Composable
internal fun EmptyPeople(onAddPeople: () -> Unit) {
    CardColumn {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PulseRings(MaterialTheme.colorScheme.primary, Modifier.size(96.dp), rings = 2, reach = 0.3f, periodMs = 3200) {
                IconBubble(R.drawable.ic_people, size = 64.dp, container = MaterialTheme.colorScheme.primary, content = MaterialTheme.colorScheme.onPrimary)
            }
            Text("No contacts yet", style = MaterialTheme.typography.titleLarge)
            Text(
                "Send your friend code to the people you ride with, or enter theirs. Once one of you adds the other, you can call and message each other.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            HeroButton("Add people", onClick = onAddPeople, icon = R.drawable.ic_person_add, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

@Composable
private fun RefreshProblem(problem: String) {
    Row(
        Modifier.padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            painterResource(R.drawable.ic_info),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(16.dp),
        )
        Text("Couldn't refresh: $problem", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}

/** "Active 5 min ago", from when they last opened the app. */
fun lastSeenText(lastSeenMs: Long?): String? {
    if (lastSeenMs == null) return null
    val minutes = (System.currentTimeMillis() - lastSeenMs).coerceAtLeast(0) / 60_000
    return when {
        minutes < 5 -> "Active just now"
        minutes < 60 -> "Active $minutes min ago"
        minutes < 24 * 60 -> "Active ${minutes / 60} h ago"
        minutes < 2 * 24 * 60 -> "Active yesterday"
        minutes < 7 * 24 * 60 -> "Active ${minutes / (24 * 60)} days ago"
        else -> "Active over a week ago"
    }
}

/** 14:05 today, "Yesterday", "Mon" this week, else "12 Dec". */
fun shortTime(context: Context, at: Long): String {
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = at }
    val sameYear = now.get(Calendar.YEAR) == then.get(Calendar.YEAR)
    val days = daysBetween(then, now)
    return when {
        days == 0 -> DateFormat.getTimeFormat(context).format(then.time)
        days == 1 -> "Yesterday"
        days < 7 -> DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY)
        sameYear -> DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_YEAR or DateUtils.FORMAT_ABBREV_MONTH)
        else -> DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
    }
}

/** Calendar days from [a] to [b] (0 = same day). */
fun daysBetween(a: Calendar, b: Calendar): Int {
    fun dayNumber(c: Calendar): Long {
        val copy = c.clone() as Calendar
        copy.set(Calendar.HOUR_OF_DAY, 12)
        copy.set(Calendar.MINUTE, 0)
        copy.set(Calendar.SECOND, 0)
        copy.set(Calendar.MILLISECOND, 0)
        return (copy.timeInMillis + copy.get(Calendar.ZONE_OFFSET) + copy.get(Calendar.DST_OFFSET)) / DateUtils.DAY_IN_MILLIS
    }
    return (dayNumber(b) - dayNumber(a)).toInt()
}
