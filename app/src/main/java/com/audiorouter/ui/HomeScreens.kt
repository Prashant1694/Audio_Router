package com.audiorouter.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.audiorouter.R
import com.audiorouter.audio.kind
import com.audiorouter.call.CallPhase
import com.audiorouter.data.Account
import com.audiorouter.data.PeopleState
import com.audiorouter.data.Person

/** Shown until the build has both google-services.json (ringing) and the server address. */
@Composable
fun SetupScreen(pushReady: Boolean, serverReady: Boolean, onOpenSettings: () -> Unit, onOpenLab: () -> Unit) {
    Scaffold { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Audio Router", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Calling isn't set up in this build yet", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Follow \"Set up calling\" in README.md, then build and install the app again. " +
                            "This build is missing:",
                    )
                    if (!pushReady) Text("• app/google-services.json, from your free Firebase project (for ringing)")
                    if (!serverReady) Text("• your server's address: audioRouter.serverUrl in gradle.properties")
                }
            }
            Text("Until then you can still test your devices and tune the call sound.")
            OutlinedButton(onClick = onOpenLab, modifier = Modifier.fillMaxWidth()) { Text("Open the Routing Lab") }
            OutlinedButton(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth()) { Text("Settings") }
        }
    }
}

/** First start: pick the name other people see. */
@Composable
fun WelcomeScreen(vm: AppViewModel) {
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf("") }
    val submit = { if (name.isNotBlank() && !busy) vm.signIn(name) }

    Scaffold { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Audio Router", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
            Text(
                "Free, high-quality calls between phones that have this app, with your helmet mic " +
                    "and your earphones working together.",
            )
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(Account.MAX_NAME) },
                label = { Text("Your name") },
                singleLine = true,
                enabled = !busy,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Everyone who has the app sees this name and can call you.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = submit, enabled = !busy && name.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                Text(if (busy) "Signing in…" else "Continue")
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

/** The people you can call, plus anything that needs fixing before calls work well. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: AppViewModel, openCall: () -> Unit, onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    val name by vm.name.collectAsStateWithLifecycle()
    val people by vm.people.collectAsStateWithLifecycle()
    val call by vm.call.collectAsStateWithLifecycle()
    val preview by vm.preview.collectAsStateWithLifecycle()
    val micKind by vm.micKind.collectAsStateWithLifecycle()
    val pendingCall by vm.pendingCall.collectAsStateWithLifecycle()
    val pushProblem by vm.pushProblem.collectAsStateWithLifecycle()

    var permissionTick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        permissionTick++
        vm.refreshDevices()
        vm.refreshPeople(maxAgeMs = PEOPLE_MAX_AGE_MS)
        onPauseOrDispose { }
    }

    var callAfterGrant by remember { mutableStateOf<Person?>(null) }
    val placeCall: (Person) -> Unit = { person ->
        val problem = vm.call(person)
        if (problem == null) openCall() else context.toast(problem)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionTick++
        vm.refreshDevices() // Bluetooth names appear once "Nearby devices" is allowed
        val person = callAfterGrant
        callAfterGrant = null
        if (person != null) {
            if (context.isGranted(Manifest.permission.RECORD_AUDIO)) placeCall(person) else context.toast("Calls need the microphone.")
        }
    }
    val callPerson: (Person) -> Unit = { person ->
        if (context.isGranted(Manifest.permission.RECORD_AUDIO)) {
            placeCall(person)
        } else {
            callAfterGrant = person
            permissionLauncher.launch(callPermissions().toTypedArray())
        }
    }

    // Ask once, right after signing in, for what calls need.
    var askedOnce by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!askedOnce) {
            askedOnce = true
            val missing = callPermissions().filterNot { context.isGranted(it) }
            if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Audio Router") },
                actions = { TextButton(onClick = onOpenSettings) { Text("Settings") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val current = call
            if (current != null && current.phase != CallPhase.ENDED) {
                item {
                    Card(
                        onClick = openCall,
                        colors = CardDefaults.cardColors(containerColor = CallGreen, contentColor = Color.White),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "On a call with ${current.peerName}. Tap to return.",
                            modifier = Modifier.padding(16.dp),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
            }

            item {
                PermissionCards(permissionTick) { permissionLauncher.launch(callPermissions().toTypedArray()) }
            }

            pushProblem?.let { problem ->
                item { NoticeCard(title = "This phone can't be called yet", text = problem) }
            }

            item {
                val (mic, sound) = preview
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Calls use", style = MaterialTheme.typography.labelLarge)
                        Text("Mic: ${mic?.label ?: "the phone's choice"}")
                        Text("Sound: ${sound?.label ?: "the phone's choice"}")
                        if (mic != null && mic.kind != micKind) {
                            Text(
                                "Your preferred mic (${micKind.micLabel}) isn't connected.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        TextButton(onClick = onOpenSettings) { Text("Change defaults") }
                    }
                }
            }

            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                ) {
                    Text("People", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.refreshPeople() }, enabled = people !is PeopleState.Loading) {
                        Text("Refresh")
                    }
                }
            }
            when (val state = people) {
                PeopleState.Loading -> item { Text("Loading…", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                is PeopleState.Failed -> item {
                    NoticeCard("Couldn't load people", state.message) {
                        Button(onClick = { vm.refreshPeople() }) { Text("Try again") }
                    }
                }
                is PeopleState.Ready -> {
                    state.problem?.let { problem ->
                        item {
                            Text(
                                "Couldn't refresh: $problem",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    if (state.people.isEmpty()) {
                        item {
                            Text(
                                "No one else yet. Send the app to the people you want to call; " +
                                    "once they open it and enter a name, they appear here (tap Refresh).",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    items(state.people, key = { it.uid }) { person ->
                        PersonRow(person, enabled = current == null || current.phase == CallPhase.ENDED) { callPerson(person) }
                    }
                }
            }

            item {
                Text(
                    "You appear to others as ${name.orEmpty()}.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            }
        }
    }

    pendingCall?.let { person ->
        AlertDialog(
            onDismissRequest = vm::clearPendingCall,
            title = { Text("Call ${person.name}?") },
            confirmButton = {
                TextButton(onClick = {
                    vm.clearPendingCall()
                    callPerson(person)
                }) { Text("Call") }
            },
            dismissButton = { TextButton(onClick = vm::clearPendingCall) { Text("Cancel") } },
        )
    }
}

@Composable
private fun PersonRow(person: Person, enabled: Boolean, onCall: () -> Unit) {
    val seen = person.lastSeenMs?.let {
        "Opened the app " + DateUtils.getRelativeTimeSpanString(it, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
    }
    ListItem(
        headlineContent = { Text(person.name) },
        supportingContent = seen?.let { { Text(it) } },
        leadingContent = { Avatar(person.name) },
        trailingContent = {
            FilledIconButton(
                onClick = onCall,
                enabled = enabled,
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = CallGreen, contentColor = Color.White),
            ) {
                Icon(painterResource(R.drawable.ic_call), contentDescription = "Call ${person.name}")
            }
        },
    )
}

@Composable
private fun PermissionCards(tick: Int, onRequest: () -> Unit) {
    val context = LocalContext.current
    val missing = remember(tick) { callPermissions().filterNot { context.isGranted(it) } }
    val fullScreenBlocked = remember(tick) {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            !context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (missing.isNotEmpty()) {
            NoticeCard(
                title = "Allow ${missing.joinToString(" and ") { permissionName(it) }}",
                text = "Needed to talk, to use your Bluetooth helmet, and to ring for incoming calls.",
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onRequest) { Text("Allow") }
                    TextButton(onClick = {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
                        )
                    }) { Text("App settings") }
                }
            }
        }
        if (fullScreenBlocked) {
            NoticeCard(
                title = "Allow full-screen calls",
                text = "So an incoming call can show over the lock screen instead of only as a notification.",
            ) {
                Button(onClick = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        context.startActivity(
                            Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${context.packageName}")),
                        )
                    }
                }) { Text("Open settings") }
            }
        }
    }
}

/** The people list refreshes on returning to the app if it's older than this. */
private const val PEOPLE_MAX_AGE_MS = 30_000L

@Composable
fun NoticeCard(title: String, text: String, actions: @Composable () -> Unit = {}) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onErrorContainer)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
            actions()
        }
    }
}
