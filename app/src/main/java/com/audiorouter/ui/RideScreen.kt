package com.audiorouter.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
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
import com.audiorouter.chat.Contact
import com.audiorouter.data.RoomView
import com.audiorouter.live.Sharing
import com.audiorouter.media.HelmetButton
import com.audiorouter.ride.CrashSensitivity
import com.audiorouter.ride.HelmetStart
import com.audiorouter.ride.Helmets
import com.audiorouter.ride.Locator
import com.audiorouter.ride.OthersCalling
import com.audiorouter.ride.Place
import com.audiorouter.ride.RideService
import com.audiorouter.ride.RideSettings
import com.audiorouter.ride.RideState
import com.audiorouter.ride.Sms
import com.audiorouter.ride.track.RideText
import com.audiorouter.rooms.RoomPhase
import com.audiorouter.ui.design.ChoiceMark
import com.audiorouter.ui.design.GlassDialog
import com.audiorouter.ui.design.GlassIconButton
import com.audiorouter.ui.design.GlassLevel
import com.audiorouter.ui.design.GlassSegmented
import com.audiorouter.ui.design.HeroButton
import com.audiorouter.ui.design.LocalBottomBarSpace
import com.audiorouter.ui.design.PulseRings
import com.audiorouter.ui.design.Springs
import com.audiorouter.ui.design.glass
import com.audiorouter.ui.design.springClick
import com.audiorouter.ui.theme.LocalDarkTheme
import com.audiorouter.ui.theme.heroColors
import com.audiorouter.ui.theme.tabular
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Ride mode: start/stop, and what it does with calls, messages, crashes and arrivals. */
@Composable
fun RideScreen(
    vm: AppViewModel,
    onOpenContact: (String) -> Unit,
    onOpenRoom: () -> Unit,
    /** Your ride on the 3D map. */
    onOpenLive: () -> Unit,
    onOpenRides: () -> Unit,
    onOpenReport: (String) -> Unit,
) {
    val context = LocalContext.current
    val ride by Graph.ride.state.collectAsStateWithLifecycle()
    val room by Graph.rooms.state.collectAsStateWithLifecycle()
    val rooms = rememberRoomLauncher(onIn = onOpenRoom)
    val s by Graph.ride.settings.collectAsStateWithLifecycle()
    val summaries by vm.chats.collectAsStateWithLifecycle()
    val log by Graph.ride.logLines.collectAsStateWithLifecycle()
    val sharing by Graph.live.sharing.collectAsStateWithLifecycle()
    val rides by Graph.ride.history.rides.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { Graph.ride.loadHistory() }
    val contacts = summaries.orEmpty().map { it.contact }.filter { !it.removed }
    val scope = rememberCoroutineScope()
    val update: ((RideSettings) -> RideSettings) -> Unit = { Graph.ride.prefs.update(it) }

    // Permissions change in Settings while the app is away: look again when it's back.
    var permissionsTick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        permissionsTick++
        onPauseOrDispose { }
    }
    val hasLocation = remember(permissionsTick) { Locator.hasPermission(context) }
    val hasBluetooth = remember(permissionsTick) { Helmets.canList(context) }
    val hasNotifications = remember(permissionsTick) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || context.isGranted(Manifest.permission.POST_NOTIFICATIONS)
    }
    val fullScreen = remember(permissionsTick) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
    }

    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    // What has to wait until the location is allowed.
    var afterLocation by rememberSaveable { mutableStateOf<String?>(null) }
    val open: (String) -> Unit = { what -> if (what == MAP) onOpenLive() else dialog = what }

    var startAfterPermissions by remember { mutableStateOf(false) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionsTick++
        if (Graph.ride.state.value.active) RideService.refresh(context)
        // Sharing in the group ride you're in was waiting for location access.
        val group = Graph.rooms.state.value
        if (group != null && group.isRide && group.phase != RoomPhase.ENDED && !group.sharing &&
            Graph.ride.prefs.current.shareInGroup && Locator.hasPermission(context)
        ) {
            Graph.rooms.setSharing(true)
        }
        if (startAfterPermissions) {
            startAfterPermissions = false
            Graph.ride.start()?.let(context::toast)
        }
        afterLocation?.let { what ->
            afterLocation = null
            if (Locator.hasPermission(context)) open(what) else context.toast("Without your location there's nothing to show. You can allow it in the phone's settings for this app.")
        }
    }
    val startRide: () -> Unit = {
        val missing = ridePermissions().filter { !context.isGranted(it) }
        if (missing.isEmpty()) {
            Graph.ride.start()?.let(context::toast)
        } else {
            startAfterPermissions = true
            permissions.launch(missing.toTypedArray())
        }
    }
    val askLocation: () -> Unit = { permissions.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }
    val withLocation: (String) -> Unit = { what ->
        if (Locator.hasPermission(context)) {
            open(what)
        } else {
            afterLocation = what
            askLocation()
        }
    }

    // The "Start ride" shortcut on the app's icon.
    val rideStartAsked by vm.rideStart.collectAsStateWithLifecycle()
    LaunchedEffect(rideStartAsked) {
        if (rideStartAsked && vm.takeRideStart() && !Graph.ride.state.value.active) startRide()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = LocalBottomBarSpace.current + 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { ScreenHeader("Ride", "Hands-free while you ride, and help if you crash") }
        item {
            RideHero(
                ride = ride,
                crashDetection = s.crashDetection,
                onStart = startRide,
                onStop = { Graph.ride.stop() },
                sharing = sharing,
                onMap = { withLocation(MAP) },
                onShare = { withLocation("share") },
            )
        }
        if (!hasNotifications) {
            item {
                InfoBanner("Notifications are off", "Ride mode needs them for its alerts, and to ask about starting when your helmet connects.") {
                    BannerTextButton("Allow") { permissions.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS)) }
                }
            }
        }
        if (!hasLocation && (s.crashDetection || s.arrivalAlerts)) {
            item {
                InfoBanner(
                    "Location is off for $APP_NAME",
                    "Help alerts can't say where you are, crash detection can't tell riding from walking, and arriving at a place can't be noticed.",
                ) { BannerTextButton("Allow location", askLocation) }
            }
        }
        if (!fullScreen && s.crashDetection) {
            item {
                InfoBanner(
                    "Alerts can't take over the screen",
                    "Allow full-screen notifications, so the crash countdown and its I'm OK button show over the lock screen.",
                ) {
                    BannerTextButton("Open settings") {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, "package:${context.packageName}".toUri()),
                                )
                            }
                        }
                    }
                }
            }
        }

        // ------------------------------------------------------------ live and recorded
        item {
            SectionHeader("Your rides") {
                if (!rides.isNullOrEmpty()) TextButton(onClick = onOpenRides) { Text("See all") }
            }
        }
        rides?.firstOrNull()?.let { last ->
            item { RideCard(last, onClick = { onOpenReport(last.id) }) }
        }
        item {
            CardColumn {
                val people = contacts.filter { it.uid in s.liveWith }
                ToggleRow(
                    icon = R.drawable.ic_visibility,
                    title = "Share every ride live",
                    subtitle = if (s.liveEveryRide && people.isNotEmpty()) {
                        "From its start, with ${people.joinToString { it.name }}."
                    } else {
                        "The people you choose can follow each ride on the 3D map, from its start until it ends."
                    },
                    checked = s.liveEveryRide && people.isNotEmpty(),
                    onChange = { v ->
                        if (v) withLocation("every") else update { it.copy(liveEveryRide = false) }
                    },
                )
                if (s.liveEveryRide && people.isNotEmpty()) {
                    ActionRow(icon = R.drawable.ic_edit, title = "Change who can follow", subtitle = null, onClick = { dialog = "every" })
                }
                RowDivider(inset = 16.dp, end = 16.dp)
                ToggleRow(
                    icon = R.drawable.ic_route,
                    title = "Record my rides",
                    subtitle = "The way, the speeds and the stops, for a report when you arrive. Only on this phone.",
                    checked = s.recordRides,
                    onChange = { v ->
                        update { it.copy(recordRides = v) }
                        if (v && !hasLocation) askLocation() else if (ride.active) RideService.refresh(context)
                    },
                )
            }
        }

        // ------------------------------------------------------------ group rides
        item { SectionHeader("Ride together") }
        item {
            CardColumn {
                val group = room?.takeIf { it.phase != RoomPhase.ENDED }
                if (group?.isRide == true) {
                    ActionRow(
                        icon = R.drawable.ic_people,
                        title = "Open the group ride",
                        subtitle = roomTitle(group),
                        onClick = onOpenRoom,
                        chevron = true,
                    )
                } else {
                    ActionRow(
                        icon = R.drawable.ic_people,
                        title = "Start a group ride",
                        subtitle = if (group != null) {
                            "Leave the group call first."
                        } else {
                            "Talk with up to 5 friends on the way, like an intercom, and see where they are."
                        },
                        onClick = { dialog = "group" },
                        enabled = group == null,
                        chevron = true,
                    )
                }
                RowDivider(inset = 16.dp, end = 16.dp)
                val sharingNow = group?.takeIf { it.isRide }?.sharing
                ToggleRow(
                    icon = R.drawable.ic_place,
                    title = "Share where I am in group rides",
                    subtitle = "With the people in the ride only, while you're in it, for their radar.",
                    checked = sharingNow ?: (s.shareInGroup && hasLocation),
                    onChange = { v ->
                        when {
                            v && !hasLocation -> {
                                update { it.copy(shareInGroup = true) }
                                askLocation()
                            }
                            sharingNow != null -> Graph.rooms.setSharing(v)?.let(context::toast)
                            else -> update { it.copy(shareInGroup = v) }
                        }
                    },
                )
            }
        }

        // ------------------------------------------------------------ helmet
        item { SectionHeader("When the helmet connects") }
        item {
            CardColumn {
                ChoiceRow(
                    icon = R.drawable.ic_ride,
                    title = "Start ride mode",
                    subtitle = when (s.helmetStart) {
                        HelmetStart.OFF -> "Only when you tap Start."
                        HelmetStart.ASK -> "A notification asks. Its button starts the ride with everything allowed."
                        HelmetStart.AUTO -> "Starts by itself. Android then holds back the mic and location until you open the app once."
                    },
                    options = listOf(HelmetStart.OFF to "Off", HelmetStart.ASK to "Ask me", HelmetStart.AUTO to "Always"),
                    selected = s.helmetStart,
                    onSelect = { v -> update { it.copy(helmetStart = v) } },
                )
                RowDivider(inset = 16.dp, end = 16.dp)
                ActionRow(
                    icon = R.drawable.ic_bluetooth,
                    title = "Helmet",
                    subtitle = if (s.helmetAddress == null) "Any Bluetooth headset" else s.helmetName ?: s.helmetAddress,
                    onClick = {
                        if (hasBluetooth) dialog = "helmet" else permissions.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT))
                    },
                    chevron = true,
                )
                if (!hasBluetooth && s.helmetStart != HelmetStart.OFF) {
                    Footnote(
                        "Allow \"Nearby devices\" so the app hears the helmet connect.",
                        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                    )
                }
                ToggleRow(
                    icon = R.drawable.ic_stop,
                    title = "End the ride when it disconnects",
                    subtitle = "After a minute and a half, in case it's only a Bluetooth hiccup.",
                    checked = s.stopWithHelmet,
                    onChange = { v -> update { it.copy(stopWithHelmet = v) } },
                )
                RowDivider(inset = 16.dp, end = 16.dp)
                ButtonTestRow()
            }
        }

        // ------------------------------------------------------------ calls
        item { SectionHeader("Calls while riding") }
        item {
            CardColumn {
                ToggleRow(
                    icon = R.drawable.ic_star,
                    title = "Answer favourites by themselves",
                    subtitle = "After ${s.autoAnswerDelaySec} s. Make someone a favourite with the star on their page.",
                    checked = s.autoAnswerFavourites,
                    onChange = { v -> update { it.copy(autoAnswerFavourites = v) } },
                )
                if (s.autoAnswerFavourites) {
                    StepperRow(
                        title = "Answer after",
                        value = s.autoAnswerDelaySec,
                        unit = "s",
                        onMinus = { update { it.copy(autoAnswerDelaySec = it.autoAnswerDelaySec - 1) } },
                        onPlus = { update { it.copy(autoAnswerDelaySec = it.autoAnswerDelaySec + 1) } },
                    )
                }
                RowDivider(inset = 16.dp, end = 16.dp)
                ChoiceRow(
                    icon = R.drawable.ic_call,
                    title = "Everyone else",
                    subtitle = when (s.othersCalling) {
                        OthersCalling.RING -> "Rings as usual."
                        OthersCalling.DECLINE_WITH_TEXT -> "Not answered: they get \"${RideSettings.DECLINE_TEXT}\" and you get a missed call."
                    },
                    options = listOf(OthersCalling.RING to "Ring", OthersCalling.DECLINE_WITH_TEXT to "Send a message"),
                    selected = s.othersCalling,
                    onSelect = { v -> update { it.copy(othersCalling = v) } },
                )
                RowDivider(inset = 16.dp, end = 16.dp)
                ToggleRow(
                    icon = R.drawable.ic_speak,
                    title = "Say who's calling",
                    subtitle = "In your earphones, between rings.",
                    checked = s.announceCallers,
                    onChange = { v -> update { it.copy(announceCallers = v) } },
                )
            }
        }

        // ------------------------------------------------------------ messages
        item { SectionHeader("Messages while riding") }
        item {
            CardColumn {
                ToggleRow(
                    icon = R.drawable.ic_speak,
                    title = "Read messages aloud",
                    subtitle = "Who it's from and what it says, in your earphones. Help alerts are always read.",
                    checked = s.readMessages,
                    onChange = { v -> update { it.copy(readMessages = v) } },
                )
                ToggleRow(
                    icon = R.drawable.ic_play,
                    title = "Play voice messages",
                    subtitle = "Right after saying who sent them.",
                    checked = s.playVoiceNotes,
                    onChange = { v -> update { it.copy(playVoiceNotes = v) } },
                    enabled = s.readMessages,
                )
                ToggleRow(
                    icon = R.drawable.ic_mic,
                    title = "Reply by voice",
                    subtitle = "After a message is read: a tone, then what you say goes back as a voice message. Say nothing to skip.",
                    checked = s.voiceReplies,
                    onChange = { v -> update { it.copy(voiceReplies = v) } },
                    enabled = s.readMessages,
                )
                ToggleRow(
                    icon = R.drawable.ic_send,
                    title = "Auto-reply",
                    subtitle = "Once per person per ride: \"${s.autoReplyText}\"",
                    checked = s.autoReply,
                    onChange = { v -> update { it.copy(autoReply = v) } },
                )
                if (s.autoReply) {
                    ActionRow(icon = R.drawable.ic_edit, title = "Change the reply", subtitle = null, onClick = { dialog = "reply" })
                }
            }
        }

        // ------------------------------------------------------------ safety
        item { SectionHeader("If you crash") }
        item {
            CardColumn {
                ToggleRow(
                    icon = R.drawable.ic_shield,
                    title = "Crash detection",
                    subtitle = "A hard impact, then no movement: an alarm and a countdown, then a help alert with your location.",
                    checked = s.crashDetection,
                    onChange = { v -> update { it.copy(crashDetection = v) } },
                )
                if (s.crashDetection) {
                    ChoiceRow(
                        icon = R.drawable.ic_tune,
                        title = "Sensitivity",
                        subtitle = when (s.crashLevel) {
                            CrashSensitivity.LOW -> "Only very hard impacts. Fewest false alarms."
                            CrashSensitivity.MEDIUM -> "Recommended."
                            CrashSensitivity.HIGH -> "Also lighter falls. A hard bump followed by a stop can set it off."
                        },
                        options = listOf(CrashSensitivity.LOW to "Low", CrashSensitivity.MEDIUM to "Medium", CrashSensitivity.HIGH to "High"),
                        selected = s.crashLevel,
                        onSelect = { v -> update { it.copy(crashLevel = v) } },
                    )
                    StepperRow(
                        title = "Countdown before it's sent",
                        value = s.sosCountdownSec,
                        unit = "s",
                        onMinus = { update { it.copy(sosCountdownSec = it.sosCountdownSec - 5) } },
                        onPlus = { update { it.copy(sosCountdownSec = it.sosCountdownSec + 5) } },
                    )
                }
                RowDivider(inset = 16.dp, end = 16.dp)
                val sosPeople = contacts.filter { it.sos }
                ActionRow(
                    icon = R.drawable.ic_people,
                    title = "Who gets your help alerts",
                    subtitle = if (sosPeople.isEmpty()) "No one yet: choose at least one person" else sosPeople.joinToString { it.name },
                    onClick = { dialog = "sos" },
                    chevron = true,
                )
                if (Sms.available(context)) {
                    ToggleRow(
                        icon = R.drawable.ic_chat,
                        title = "Also text people without the app",
                        subtitle = if (s.sosNumbers.isEmpty()) {
                            "After an alert, a text with where you are is ready in your messaging app: one tap on Send. Uses your phone plan."
                        } else {
                            s.sosNumbers.joinToString() + ". Ready in your messaging app after an alert: one tap on Send."
                        },
                        checked = s.sosSms,
                        onChange = { v ->
                            update { it.copy(sosSms = v) }
                            if (v && s.sosNumbers.isEmpty()) dialog = "numbers"
                        },
                    )
                    if (s.sosSms) {
                        ActionRow(icon = R.drawable.ic_edit, title = "Phone numbers", subtitle = "Up to 5", onClick = { dialog = "numbers" })
                    }
                }
                RowDivider(inset = 16.dp, end = 16.dp)
                ActionRow(
                    icon = R.drawable.ic_check_circle,
                    title = "Test the alert",
                    subtitle = "The countdown and alarm, without sending anything.",
                    onClick = {
                        Graph.ride.testAlert()
                        context.startActivity(CrashAlertActivity.intent(context))
                    },
                )
                ActionRow(
                    icon = R.drawable.ic_stat_sos,
                    title = "I need help",
                    subtitle = "Sends your help alert after 5 seconds.",
                    onClick = { context.startActivity(CrashAlertActivity.helpIntent(context)) },
                )
            }
        }

        // ------------------------------------------------------------ arrival
        item { SectionHeader("When you arrive") }
        item {
            CardColumn {
                ToggleRow(
                    icon = R.drawable.ic_home,
                    title = "Tell people I arrived safely",
                    subtitle = "When a ride ends at one of your places (after being away from it).",
                    checked = s.arrivalAlerts,
                    onChange = { v -> update { it.copy(arrivalAlerts = v) } },
                )
                if (s.arrivalAlerts) {
                    val arrivalPeople = contacts.filter { it.arrival }
                    ActionRow(
                        icon = R.drawable.ic_people,
                        title = "Who's told",
                        subtitle = if (arrivalPeople.isEmpty()) "No one yet" else arrivalPeople.joinToString { it.name },
                        onClick = { dialog = "arrival" },
                        chevron = true,
                    )
                    s.places.forEach { place ->
                        PlaceRow(place, onRemove = { update { st -> st.copy(places = st.places - place) } })
                    }
                    ActionRow(
                        icon = R.drawable.ic_add,
                        title = "Add the place I'm at",
                        subtitle = "E.g. Home or Work",
                        onClick = { if (hasLocation) dialog = "place" else askLocation() },
                    )
                }
            }
        }

        // ------------------------------------------------------------ sharing
        item { SectionHeader("Your contacts") }
        item {
            CardColumn {
                ToggleRow(
                    icon = R.drawable.ic_ride,
                    title = "Show \"riding\" next to my name",
                    subtitle = "So they know why you don't pick up.",
                    checked = s.shareRiding,
                    onChange = { v -> update { it.copy(shareRiding = v) } },
                )
            }
        }

        if (log.isNotEmpty()) {
            item {
                SectionHeader("Ride log") {
                    TextButton(onClick = { context.copyText("Ride log", log.joinToString("\n")) }) { Text("Copy") }
                }
            }
            item {
                CardColumn {
                    Text(
                        log.takeLast(40).joinToString("\n"),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
    }

    when (dialog) {
        "share" -> ShareLiveDialog(contacts, onDismiss = { dialog = null })
        "every" -> PickPeopleDialog(
            title = "Who can follow every ride?",
            confirm = "Save",
            contacts = contacts.filter { it.key != null },
            initial = s.liveWith,
            note = "They get a message when you start riding and can follow you on the 3D map until the ride ends.",
            onConfirm = { uids, _ ->
                dialog = null
                update { it.copy(liveEveryRide = uids.isNotEmpty(), liveWith = uids) }
            },
            onDismiss = { dialog = null },
        )
        "group" -> PickPeopleDialog(
            title = "Ride together",
            confirm = "Start",
            contacts = contacts,
            nameField = true,
            onConfirm = { uids, name ->
                dialog = null
                rooms.start(RoomView.KIND_RIDE, uids, name)
            },
            onDismiss = { dialog = null },
        )
        "helmet" -> HelmetDialog(
            current = s.helmetAddress,
            onPick = { device ->
                update { it.copy(helmetAddress = device?.address, helmetName = device?.name) }
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        "reply" -> TextDialog(
            title = "Auto-reply",
            initial = s.autoReplyText,
            singleLine = false,
            onSave = { text -> update { it.copy(autoReplyText = text) } },
            onDismiss = { dialog = null },
        )
        "numbers" -> TextDialog(
            title = "Phone numbers for text messages",
            initial = s.sosNumbers.joinToString("\n"),
            singleLine = false,
            hint = "One per line, with the country code, e.g. +91 98765 43210",
            onSave = { text ->
                val numbers = text.split('\n', ',', ';').map { n -> n.filter { it.isDigit() || it == '+' } }.filter { it.length >= 5 }
                update { it.copy(sosNumbers = numbers) }
            },
            onDismiss = { dialog = null },
        )
        "sos" -> PeopleDialog(
            title = "Who gets your help alerts",
            note = "They get a message with your location, with an alarm on their phone.",
            contacts = contacts,
            isChosen = { it.sos },
            onChange = { uid, on -> Graph.chats.setSosContact(uid, on) },
            onOpenContact = onOpenContact,
            onDismiss = { dialog = null },
        )
        "arrival" -> PeopleDialog(
            title = "Who's told when you arrive",
            note = "They get \"Reached Home safely\" (with the place's name, not where it is).",
            contacts = contacts,
            isChosen = { it.arrival },
            onChange = { uid, on -> Graph.chats.setArrivalContact(uid, on) },
            onOpenContact = onOpenContact,
            onDismiss = { dialog = null },
        )
        "place" -> TextDialog(
            title = "Name this place",
            initial = if (s.places.none { it.name.equals("Home", ignoreCase = true) }) "Home" else "",
            singleLine = true,
            hint = "Saved where you are now, within 250 m",
            onSave = { name ->
                scope.launch {
                    val fix = Locator.current(context)
                    if (fix == null) {
                        context.toast("Couldn't find where you are. Turn on location and try again outdoors.")
                    } else {
                        update { it.copy(places = it.places + Place(name.take(40), fix.lat, fix.lng)) }
                    }
                }
            },
            onDismiss = { dialog = null },
        )
    }
}

/** The permissions ride mode asks for when it starts (all optional: it does what it can without them). */
private fun ridePermissions(): List<String> = buildList {
    add(Manifest.permission.RECORD_AUDIO)
    add(Manifest.permission.ACCESS_FINE_LOCATION)
    add(Manifest.permission.ACCESS_COARSE_LOCATION)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(Manifest.permission.BLUETOOTH_CONNECT)
}

/**
 * The ride switch. Off, a glass card with the start button. On, it lights up in the palette's
 * gradient and glows, keeps time, and lists what's looking after you.
 */
@Composable
internal fun RideHero(
    ride: RideState,
    crashDetection: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    sharing: Sharing? = null,
    onMap: () -> Unit = {},
    onShare: () -> Unit = {},
) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(ride.active) {
        while (ride.active) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val colors = MaterialTheme.colorScheme
    val dark = LocalDarkTheme.current
    val hero = remember(colors.primary, colors.tertiary, colors.primaryContainer) { colors.heroColors() }
    val lit by animateFloatAsState(if (ride.active) 1f else 0f, Springs.gentle(), label = "rideLit")
    val ink by animateColorAsState(if (ride.active) Color.White else colors.onSurface, Springs.effect(), label = "rideInk")
    val inkSoft by animateColorAsState(
        if (ride.active) Color.White.copy(alpha = 0.85f) else colors.onSurfaceVariant,
        Springs.effect(),
        label = "rideInkSoft",
    )
    val shape = RoundedCornerShape(30.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .dropShadow(
                shape,
                Shadow(radius = 28.dp, color = hero.first(), offset = DpOffset(0.dp, 12.dp), alpha = (if (dark) 0.32f else 0.42f) * lit),
            )
            .glass(shape, GlassLevel.Card),
    ) {
        // The gradient fades in over the glass as the ride starts, lit from the top.
        Box(
            Modifier
                .matchParentSize()
                .graphicsLayer { alpha = lit }
                .background(Brush.linearGradient(hero))
                .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.16f), Color.Transparent))),
        )
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                PulseRings(Color.White, Modifier.size(64.dp), active = ride.active, reach = 0.3f) {
                    Box(
                        Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(Brush.linearGradient(hero))
                            .background(Color.White.copy(alpha = 0.22f * lit))
                            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.5f), Color.Transparent)), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(painterResource(R.drawable.ic_ride), contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(if (ride.active) "Ride mode on" else "Ride mode off", style = MaterialTheme.typography.titleLarge, color = ink)
                    Text(
                        if (ride.active) "Calls and messages are hands-free" else "Start it before you ride, or let your helmet start it.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = inkSoft,
                    )
                }
            }
            AnimatedContent(
                targetState = ride.active,
                transitionSpec = {
                    (fadeIn(tween(220, delayMillis = 80)) + scaleIn(Springs.spatial(), initialScale = 0.96f))
                        .togetherWith(fadeOut(tween(80)))
                        .using(SizeTransform(clip = false) { _, _ -> Springs.spatial() })
                },
                label = "rideBody",
            ) { active ->
                if (active) {
                    RidingBody(ride, crashDetection, elapsed = now - ride.startedAt, accent = hero.first(), sharing, onMap, onShare, onStop)
                } else {
                    HeroButton("Start ride", onClick = onStart, modifier = Modifier.fillMaxWidth(), icon = R.drawable.ic_play)
                }
            }
        }
    }
}

/** A ride under way: its clock, what's running, and the stop button. */
@Composable
private fun RidingBody(
    ride: RideState,
    crashDetection: Boolean,
    elapsed: Long,
    accent: Color,
    sharing: Sharing?,
    onMap: () -> Unit,
    onShare: () -> Unit,
    onStop: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Riding for", style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.8f))
                Text(rideClock(elapsed), style = MaterialTheme.typography.displayMedium.tabular(), color = Color.White, maxLines = 1)
            }
            // (An old position says nothing about now.)
            val speed = ride.lastFix?.takeIf { ride.gpsOn && it.ageNowMs < 10_000 }?.speedMps
            if (speed != null) {
                Column(horizontalAlignment = Alignment.End) {
                    Text("km/h", style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.8f))
                    Text("${RideText.kmh(speed.toDouble())}", style = MaterialTheme.typography.displayMedium.tabular(), color = Color.White, maxLines = 1)
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (ride.gpsOn && ride.distanceM >= 100) {
                RideChip(R.drawable.ic_navigation, RideText.distance(ride.distanceM))
            }
            if (ride.helmetConnected) RideChip(R.drawable.ic_headset, "Helmet connected")
            if (crashDetection) {
                RideChip(
                    if (ride.crashWatch) R.drawable.ic_shield else R.drawable.ic_warning,
                    when {
                        !ride.crashWatch -> "Crash detection isn't running (no motion sensor)"
                        ride.gpsOn -> "Crash detection on"
                        else -> "Crash detection on, without GPS"
                    },
                )
            }
            if (!ride.micReady) RideChip(R.drawable.ic_warning, "Calls can't be answered by themselves until you open the app once")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LitButton(R.drawable.ic_map, "3D map", onMap, Modifier.weight(1f))
            val watching = sharing?.watching?.size ?: 0
            LitButton(
                if (sharing == null) R.drawable.ic_share else R.drawable.ic_visibility,
                when {
                    sharing == null -> "Share live"
                    watching > 0 -> "$watching watching"
                    else -> "Live for ${sharing.followers.size}"
                },
                onShare,
                Modifier.weight(1f),
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 52.dp)
                .springClick(
                    pressed = 0.95f,
                    haptic = true,
                    surface = Modifier
                        .clip(CircleShape)
                        .background(Color.White),
                    onClick = onStop,
                ),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(R.drawable.ic_stop), contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
            Text("Stop ride", style = MaterialTheme.typography.titleMedium, color = accent)
        }
    }
}

/** A see-through button on the lit card. */
@Composable
private fun LitButton(@DrawableRes icon: Int, text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .defaultMinSize(minHeight = 52.dp)
            .springClick(
                pressed = 0.95f,
                surface = Modifier
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.18f))
                    .border(1.dp, Color.White.copy(alpha = 0.30f), CircleShape),
                onClick = onClick,
            )
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
        Text(text, style = MaterialTheme.typography.titleSmall, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** One thing ride mode is doing, on the lit card. */
@Composable
private fun RideChip(@DrawableRes icon: Int, text: String) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .clip(shape)
            .background(Color.White.copy(alpha = 0.18f))
            .border(1.dp, Color.White.copy(alpha = 0.24f), shape)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = Color.White)
    }
}

private const val MAP = "map"

/** 12:34, or 1:02:03 past an hour. */
private fun rideClock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s < 3600) {
        String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
    } else {
        String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    }
}

/** A setting with a few choices, as a segmented row under its title. */
@Composable
internal fun <T> ChoiceRow(
    icon: Int,
    title: String,
    subtitle: String?,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            IconBubble(icon)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                AnimatedContent(
                    targetState = subtitle,
                    transitionSpec = {
                        fadeIn(tween(200, delayMillis = 60)).togetherWith(fadeOut(tween(60)))
                            .using(SizeTransform(clip = false) { _, _ -> Springs.spatial() })
                    },
                    label = "choiceLine",
                ) { line ->
                    if (line != null) {
                        Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        GlassSegmented(
            options = options.map { it.second },
            selected = options.indexOfFirst { it.first == selected },
            onSelect = { i -> onSelect(options[i].first) },
        )
    }
}

@Composable
internal fun StepperRow(title: String, value: Int, unit: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 72.dp, end = 16.dp, top = 2.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        GlassIconButton(R.drawable.ic_remove, "Less", size = 36.dp, level = GlassLevel.Card, onClick = onMinus)
        AnimatedContent(
            targetState = value,
            transitionSpec = {
                val up = if (targetState > initialState) 1 else -1
                (slideInVertically(Springs.spatial()) { it * up } + fadeIn(Springs.effect()))
                    .togetherWith(slideOutVertically(Springs.spatial()) { -it * up } + fadeOut(Springs.effect()))
            },
            contentAlignment = Alignment.Center,
            label = "stepper",
        ) { n ->
            Text(
                "$n $unit",
                style = MaterialTheme.typography.titleSmall.tabular(),
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(min = 52.dp),
            )
        }
        GlassIconButton(R.drawable.ic_add, "More", size = 36.dp, level = GlassLevel.Card, onClick = onPlus)
    }
}

@Composable
private fun PlaceRow(place: Place, onRemove: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        IconBubble(R.drawable.ic_place)
        Column(Modifier.weight(1f)) {
            Text(place.name, style = MaterialTheme.typography.bodyLarge)
            Text("Within ${place.radiusM} m", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = { confirm = true }) {
            Icon(painterResource(R.drawable.ic_delete), contentDescription = "Remove ${place.name}")
        }
    }
    if (confirm) {
        GlassDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Remove ${place.name}?") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    onRemove()
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Keep") } },
        )
    }
}

/** "Test the helmet's button": listens for a press and says what arrived. */
@Composable
private fun ButtonTestRow() {
    val helmet = Graph.helmet
    val testing by helmet.testing.collectAsStateWithLifecycle()
    val last by helmet.last.collectAsStateWithLifecycle()
    DisposableEffect(Unit) { onDispose { helmet.stopTest() } }
    val seen = last
    ActionRow(
        icon = R.drawable.ic_headset,
        title = if (testing) "Press your helmet's button now…" else "Test the helmet's button",
        subtitle = when {
            seen != null -> "Got it: ${seen.key}" + when (seen.press) {
                HelmetButton.Press.SINGLE -> ""
                HelmetButton.Press.DOUBLE -> ", pressed twice"
                HelmetButton.Press.LONG -> ", held"
            } + ". It answers ringing calls (twice: decline) and replies to messages read out on a ride."
            testing -> "Waiting for a press. Music apps hand the button over while this listens."
            helmet.works -> "It has worked before: it answers ringing calls and replies to messages read out on a ride."
            else -> "See whether its button reaches the app: then it can answer calls and reply to messages."
        },
        onClick = { if (testing) helmet.stopTest() else helmet.test() },
    )
}

@Composable
private fun HelmetDialog(current: String?, onPick: (Helmets.Device?) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val devices = remember { Helmets.paired(context) }
    GlassDialog(
        onDismissRequest = onDismiss,
        title = { Text("Which is your helmet?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PickRow("Any Bluetooth headset", "Every headset with a mic counts", current == null) { onPick(null) }
                devices.forEach { d ->
                    PickRow(
                        d.name,
                        listOfNotNull(if (d.connected) "Connected" else null, if (d.audio) "Headset" else null).joinToString(" · ").ifEmpty { null },
                        d.address.equals(current, ignoreCase = true),
                    ) { onPick(d) }
                }
                if (devices.isEmpty()) {
                    Footnote("No paired Bluetooth devices. Pair the helmet in the phone's Bluetooth settings first.")
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun PickRow(title: String, subtitle: String?, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ChoiceMark(selected, size = 24.dp)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PeopleDialog(
    title: String,
    note: String,
    contacts: List<Contact>,
    isChosen: (Contact) -> Boolean,
    onChange: (String, Boolean) -> Unit,
    onOpenContact: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    GlassDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(note, style = MaterialTheme.typography.bodyMedium)
                if (contacts.isEmpty()) {
                    Footnote("Add people first, on the People tab.", Modifier.padding(top = 12.dp))
                }
                contacts.sortedBy { it.name.lowercase() }.forEach { c ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onChange(c.uid, !isChosen(c)) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = isChosen(c), onCheckedChange = { onChange(c.uid, it) })
                        Avatar(c.name, size = 32.dp)
                        Text(c.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f).padding(start = 12.dp))
                        TextButton(onClick = {
                            onDismiss()
                            onOpenContact(c.uid)
                        }) { Text("Open") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

@Composable
internal fun TextDialog(
    title: String,
    initial: String,
    singleLine: Boolean,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
    hint: String? = null,
) {
    // A name is replaced by typing a new one; a longer text is gone on with.
    var field by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initial, TextRange(if (singleLine) 0 else initial.length, initial.length)))
    }
    val text = field.text
    val focus = remember { FocusRequester() }
    GlassDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = field,
                    onValueChange = { if (it.text.length <= 600 || it.text.length < text.length) field = it },
                    singleLine = singleLine,
                    minLines = if (singleLine) 1 else 3,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    shape = MaterialTheme.shapes.medium,
                    colors = glassFieldColors(),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
                if (hint != null) Footnote(hint)
            }
            LaunchedEffect(Unit) { focus.requestFocus() }
        },
        confirmButton = {
            TextButton(
                enabled = text.isNotBlank() || !singleLine,
                onClick = {
                    onSave(text.trim())
                    onDismiss()
                },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
