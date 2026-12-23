package com.audiorouter.ui

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.audiorouter.Graph
import com.audiorouter.R
import com.audiorouter.ride.HelpAlert
import com.audiorouter.ride.Sms
import com.audiorouter.ui.design.PulseRings
import com.audiorouter.ui.design.Springs
import com.audiorouter.ui.design.springClick
import com.audiorouter.ui.theme.CallTheme
import com.audiorouter.ui.theme.LocalEffects
import com.audiorouter.ui.theme.tabular
import kotlin.math.ceil
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The help alert, full screen and over the lock screen: a countdown with a big "I'm OK", then
 * who it went to. Opened by the alert's notification, or by "I need help".
 */
class CrashAlertActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (savedInstanceState == null) handle(intent)

        setContent {
            val appearance by Graph.appearance.state.collectAsStateWithLifecycle()
            CallTheme(appearance = appearance) {
                val alert by Graph.ride.alert.collectAsStateWithLifecycle()
                val current = alert
                if (current != null) {
                    HelpAlertScreen(
                        alert = current,
                        onOk = { Graph.ride.cancelAlert() },
                        onSendNow = { Graph.ride.sendAlertNow() },
                        onTellOk = { tellOk() },
                        onText = { textHelp() },
                        onEmergencyCall = {
                            runCatching { startActivity(Intent(Intent.ACTION_DIAL, "tel:112".toUri())) }
                        },
                    )
                }
            }
        }
        lifecycleScope.launch {
            Graph.ride.alert.collect { if (it == null) finish() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        when {
            intent.getBooleanExtra(EXTRA_HELP, false) -> {
                intent.removeExtra(EXTRA_HELP)
                Graph.ride.requestHelp()
            }
            intent.getBooleanExtra(EXTRA_SEND_TEXT, false) -> {
                intent.removeExtra(EXTRA_SEND_TEXT)
                textHelp()
            }
            intent.getBooleanExtra(EXTRA_TELL_OK, false) -> {
                intent.removeExtra(EXTRA_TELL_OK)
                tellOk()
            }
        }
    }

    /** The help text, written out in the messaging app for numbers without the app. */
    private fun textHelp() {
        val (numbers, text) = Graph.ride.helpText() ?: return
        openTexts(numbers, text) { opened -> if (opened) Graph.ride.markTexted() }
    }

    /** "I'm OK" to everyone the alert told: contacts by message, texted numbers from the messaging app. */
    private fun tellOk() {
        val ok = Graph.ride.okText()
        if (ok == null) {
            Graph.ride.tellOk()
        } else {
            openTexts(ok.first, ok.second) { Graph.ride.tellOk() }
        }
    }

    /** The messaging app with [text] to [numbers]; on a locked phone, once it's unlocked. */
    private fun openTexts(numbers: List<String>, text: String, then: (opened: Boolean) -> Unit) {
        fun open() {
            val opened = runCatching { startActivity(Sms.compose(numbers, text)) }.isSuccess
            if (!opened) Toast.makeText(this, "No messaging app found", Toast.LENGTH_LONG).show()
            then(opened)
        }
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard?.isKeyguardLocked == true) {
            keyguard.requestDismissKeyguard(
                this,
                object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() = open()

                    override fun onDismissCancelled() = then(false)

                    override fun onDismissError() = then(false)
                },
            )
        } else {
            open()
        }
    }

    companion object {
        private const val EXTRA_HELP = "help"
        private const val EXTRA_SEND_TEXT = "send_text"
        private const val EXTRA_TELL_OK = "tell_ok"

        /** Shows the alert in progress. */
        fun intent(context: Context): Intent =
            Intent(context, CrashAlertActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        /** "I need help": starts a short countdown and shows it. */
        fun helpIntent(context: Context): Intent = intent(context).putExtra(EXTRA_HELP, true).setAction("help")

        /** "Text them": the help text in the messaging app (after unlocking). */
        fun sendTextIntent(context: Context): Intent = intent(context).putExtra(EXTRA_SEND_TEXT, true).setAction("send_text")

        /** "Tell them I'm OK", by text as well when the help text went out that way. */
        fun tellOkIntent(context: Context): Intent = intent(context).putExtra(EXTRA_TELL_OK, true).setAction("tell_ok")
    }
}

private val AlertRed = Color(0xFFC62828)
private val AlertDeep = Color(0xFF5A0D10)
private val SentGreen = Color(0xFF1F7A45)
private val SentDeep = Color(0xFF0A3A1F)

@Composable
internal fun HelpAlertScreen(
    alert: HelpAlert,
    onOk: () -> Unit,
    onSendNow: () -> Unit,
    onTellOk: () -> Unit,
    onText: () -> Unit,
    onEmergencyCall: () -> Unit,
) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(alert.id, alert.phase) {
        while (alert.phase == HelpAlert.Phase.COUNTDOWN) {
            now = SystemClock.elapsedRealtime()
            delay(200)
        }
    }
    // How long the countdown is, to draw the ring running down.
    val opened = remember(alert.id) { (alert.sendAt - SystemClock.elapsedRealtime()).coerceAtLeast(1L) }
    val total = alert.countdownMs.takeIf { it > 0L } ?: opened
    // Who it will go to, for the countdown text.
    var recipients by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(alert.id) {
        recipients = runCatching { Graph.chats.contactsNow().filter { it.sos && !it.removed }.map { it.name } }.getOrNull()
    }
    val settings by Graph.ride.settings.collectAsStateWithLifecycle()
    val sms = if (settings.sosSms) settings.sosNumbers else emptyList()
    val sent = alert.phase == HelpAlert.Phase.SENT
    val good = sent && alert.kind != HelpAlert.Kind.TEST && alert.problem == null
    val top by animateColorAsState(if (good) SentGreen else AlertRed, tween(700), label = "alertTop")
    val deep by animateColorAsState(if (good) SentDeep else AlertDeep, tween(700), label = "alertDeep")
    // A slow heartbeat in the light while it counts down.
    val beat = if (alert.phase == HelpAlert.Phase.COUNTDOWN && LocalEffects.current.ambient) {
        rememberInfiniteTransition(label = "beat").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1000, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "beat",
        )
    } else {
        null
    }

    Box(
        Modifier
            .fillMaxSize()
            .drawBehind {
                val b = beat?.value ?: 0.5f
                drawRect(Brush.verticalGradient(listOf(top, deep)))
                val c = Offset(size.width / 2f, size.height * 0.3f)
                val r = size.width * (0.8f + 0.12f * b)
                drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.12f + 0.08f * b), Color.Transparent), center = c, radius = r), radius = r, center = c)
            },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Spacer(Modifier.height(12.dp))
            Box(
                Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.16f))
                    .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(R.drawable.ic_stat_sos), contentDescription = null, tint = Color.White, modifier = Modifier.size(34.dp))
            }
            when (alert.phase) {
                HelpAlert.Phase.COUNTDOWN -> {
                    val leftMs = (alert.sendAt - now).coerceAtLeast(0L)
                    val left = ceil(leftMs / 1000.0).toInt()
                    Title(
                        when (alert.kind) {
                            HelpAlert.Kind.CRASH -> "Crash detected"
                            HelpAlert.Kind.MANUAL -> "Sending a help alert"
                            HelpAlert.Kind.TEST -> "Test alert"
                        },
                    )
                    CountdownDial(left, fraction = leftMs.toFloat() / total)
                    Body(countdownText(alert.kind, recipients, sms))
                    Spacer(Modifier.weight(1f))
                    BigWhiteButton(
                        if (alert.kind == HelpAlert.Kind.CRASH) "I'm OK" else "Cancel",
                        ink = top,
                        height = 96.dp,
                        fontSize = 32.sp,
                        onClick = onOk,
                    )
                    TextButton(onClick = onSendNow) {
                        Text(if (alert.kind == HelpAlert.Kind.TEST) "Finish the test now" else "Send it now", color = Color.White)
                    }
                }
                HelpAlert.Phase.SENDING -> {
                    Title("Sending your help alert…")
                    CircularProgressIndicator(color = Color.White)
                    Body("Finding where you are.")
                    Spacer(Modifier.weight(1f))
                }
                HelpAlert.Phase.SENT -> {
                    val told = alert.sentTo
                    // Numbers without the app: their text waits in the messaging app for a tap on Send.
                    val texts = if (alert.smsText != null) alert.smsTo else emptyList()
                    if (alert.kind == HelpAlert.Kind.TEST) {
                        Title("Test finished")
                        Body(testText(alert))
                    } else {
                        Title(
                            when {
                                told.isNotEmpty() -> "Help alert sent"
                                texts.isNotEmpty() -> "Send your help text"
                                else -> "No one could be told"
                            },
                        )
                        Body(
                            when {
                                told.isNotEmpty() -> "Sent to ${told.joinToString(", ")}" + if (alert.withLocation) ", with your location." else ", without your location."
                                texts.isNotEmpty() -> "No one with the app gets your alerts, so nothing has gone out by itself."
                                else -> alert.problem ?: "Call for help."
                            },
                        )
                        if (texts.isNotEmpty()) {
                            Body(
                                if (alert.smsOpened) {
                                    "Your text to ${texts.joinToString(", ")} was opened in your messaging app. Check that it was sent."
                                } else {
                                    "A text with where you are is ready for ${texts.joinToString(", ")}: tap Text emergency numbers, then Send."
                                },
                            )
                        }
                        if (told.isNotEmpty()) Body("Calls from them will be answered by themselves.")
                    }
                    Spacer(Modifier.weight(1f))
                    if (alert.kind != HelpAlert.Kind.TEST) {
                        // With no one told by the app, the text is the main thing left to do.
                        val textFirst = told.isEmpty() && texts.isNotEmpty() && !alert.smsOpened
                        if (textFirst) {
                            BigWhiteButton("Text emergency numbers", ink = top, height = 64.dp, fontSize = 20.sp, onClick = onText)
                        }
                        if (told.isNotEmpty() || alert.smsOpened) {
                            BigWhiteButton("I'm OK: tell them", ink = top, height = 64.dp, fontSize = 20.sp, onClick = onTellOk)
                        }
                        if (texts.isNotEmpty() && !textFirst) {
                            AlertPill(R.drawable.ic_chat, if (alert.smsOpened) "Text them again" else "Text emergency numbers", onText)
                        }
                        AlertPill(R.drawable.ic_call, "Emergency call (112)", onEmergencyCall)
                    }
                    TextButton(onClick = onOk) { Text("Close", color = Color.White) }
                }
            }
        }
    }
}

/** The seconds left, big, inside a white ring that runs down, with rings pulsing out. */
@Composable
private fun CountdownDial(left: Int, fraction: Float) {
    val sweep by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(220, easing = LinearEasing), label = "dial")
    PulseRings(Color.White, Modifier.size(224.dp), rings = 3, periodMs = 1000, reach = 0.22f) {
        Canvas(Modifier.size(188.dp)) {
            val stroke = 10.dp.toPx()
            val inset = stroke / 2f
            drawCircle(Color.White.copy(alpha = 0.18f), radius = size.minDimension / 2f - inset, style = Stroke(stroke))
            drawArc(
                Color.White,
                startAngle = -90f,
                sweepAngle = 360f * sweep,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = Size(size.width - stroke, size.height - stroke),
                style = Stroke(stroke, cap = StrokeCap.Round),
            )
        }
        AnimatedContent(
            targetState = left,
            transitionSpec = {
                (scaleIn(Springs.bouncy(), initialScale = 1.35f) + fadeIn(tween(150)))
                    .togetherWith(scaleOut(tween(150), targetScale = 0.7f) + fadeOut(tween(150)))
            },
            label = "count",
        ) { n ->
            Text(
                n.toString(),
                color = Color.White,
                fontSize = 88.sp,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.displayLarge.tabular(),
            )
        }
    }
}

/** A big white button with the alert's colour for its text, glowing softly. */
@Composable
private fun BigWhiteButton(text: String, ink: Color, height: Dp, fontSize: TextUnit, onClick: () -> Unit) {
    val shape = RoundedCornerShape(height / 3)
    Box(
        Modifier
            .fillMaxWidth()
            .height(height)
            .springClick(
                pressed = 0.96f,
                haptic = true,
                surface = Modifier
                    .dropShadow(shape, Shadow(radius = 24.dp, color = Color.White, offset = DpOffset(0.dp, 4.dp), alpha = 0.3f))
                    .clip(shape)
                    .background(Color.White),
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = ink, fontSize = fontSize, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Title(text: String) {
    Text(text, color = Color.White, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center, fontWeight = FontWeight.Bold)
}

@Composable
private fun Body(text: String) {
    Text(text, color = Color.White, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
}

/** A quieter action on the alert: a white-rimmed glass pill. */
@Composable
private fun AlertPill(@DrawableRes icon: Int, text: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .springClick(
                pressed = 0.96f,
                surface = Modifier
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.16f))
                    .border(1.dp, Color.White.copy(alpha = 0.5f), CircleShape),
                onClick = onClick,
            ),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
        Text(text, color = Color.White, style = MaterialTheme.typography.titleMedium)
    }
}

/** What a real alert would have done, after a test. */
private fun testText(alert: HelpAlert): String {
    val told = alert.sentTo
    val texts = alert.smsTo
    if (told.isEmpty() && texts.isEmpty()) {
        return "Nothing was sent. No one would get a real alert yet: open a contact and turn on \"Tell them if I crash\"."
    }
    return buildString {
        append("Nothing was sent.")
        if (told.isNotEmpty()) append(" A real alert would go to ${told.joinToString(", ")}.")
        if (texts.isNotEmpty()) append(" A text for ${texts.joinToString(", ")} would be ready in your messaging app: one tap on Send.")
        append(if (alert.withLocation) " Your location was found." else " Your location wasn't found: allow location for ride mode.")
    }
}

private fun countdownText(kind: HelpAlert.Kind, recipients: List<String>?, sms: List<String>): String {
    val who = recipients.orEmpty().joinToString(", ")
    val numbers = sms.joinToString(", ")
    return when {
        kind == HelpAlert.Kind.TEST -> "This is only a test: nothing will be sent."
        recipients == null -> "Your help alert goes out unless you tap I'm OK."
        who.isEmpty() && numbers.isEmpty() -> "No one is set to get your help alerts. Open a contact and turn on \"Tell them if I crash\"."
        who.isEmpty() -> "Then a text with your location will be ready to send to $numbers."
        numbers.isEmpty() -> "Your help alert goes to $who, with your location."
        else -> "Your help alert goes to $who, with your location. A text for $numbers will be ready to send."
    }
}
