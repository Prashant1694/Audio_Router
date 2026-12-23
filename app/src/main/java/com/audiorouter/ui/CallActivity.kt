package com.audiorouter.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.audiorouter.Graph
import com.audiorouter.call.CallPhase
import com.audiorouter.ui.theme.AudioRouterTheme
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** The call screen. Shows over the lock screen and turns the screen on for incoming calls. */
class CallActivity : ComponentActivity() {
    private var answerOnResume = false
    private var proximityLock: PowerManager.WakeLock? = null

    // Lint flags this because a Google library brings in an old Fragment version, which only breaks
    // FragmentActivity. This is a plain ComponentActivity.
    @SuppressLint("InvalidFragmentVersionForActivityResult")
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) Graph.calls.accept() else toast("Audio Router needs the microphone to answer calls.")
    }

    private val actions = CallActions(
        answer = ::answer,
        decline = { Graph.calls.decline() },
        hangUp = { Graph.calls.hangUp() },
        setMuted = { Graph.calls.setMuted(it) },
        chooseInput = { Graph.calls.chooseInput(it) },
        chooseOutput = { Graph.calls.chooseOutput(it) },
        changeSound = { Graph.sound.update(transform = it) },
        resetSound = { Graph.sound.reset() },
        cancelAutoAnswer = { Graph.calls.cancelAutoAnswer() },
        requestRecording = { Graph.calls.requestRecording() },
        answerRecording = { Graph.calls.answerRecording(it) },
        stopRecording = { Graph.calls.stopRecording() },
        learnNoise = { Graph.calls.learnNoise() },
        forgetNoise = { Graph.calls.forgetNoise() },
        leaveVoiceMessage = ::leaveVoiceMessage,
        close = { Graph.calls.dismissEnded() },
        openChat = ::openChat,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The call screen is always dark: keep the status and navigation bar icons light.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        showOverLockScreen()
        volumeControlStream = AudioManager.STREAM_VOICE_CALL
        if (savedInstanceState == null) answerOnResume = intent.getBooleanExtra(EXTRA_ANSWER, false)

        setContent {
            val appearance by Graph.appearance.state.collectAsStateWithLifecycle()
            AudioRouterTheme(appearance) {
                val state by Graph.calls.state.collectAsStateWithLifecycle()
                val route by Graph.calls.route.collectAsStateWithLifecycle()
                val sound by Graph.sound.params.collectAsStateWithLifecycle()
                val profile by Graph.sound.profile.collectAsStateWithLifecycle()
                val current = state
                if (current != null) {
                    val preview = remember(current.callId) { Graph.calls.routePreview() }
                    CallScreen(current, route, preview, sound, actions, profile, appearance)
                }
            }
        }

        // Close when the call is over.
        lifecycleScope.launch {
            Graph.calls.state.collect { if (it == null) finish() }
        }
        // On the phone's earpiece, blank the screen when it's held to the ear.
        lifecycleScope.launch {
            combine(Graph.calls.state, Graph.calls.route) { call, route ->
                call != null && call.phase in LIVE_PHASES && route.output?.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            }.distinctUntilChanged().collect { setProximity(it) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_ANSWER, false)) answerOnResume = true
    }

    override fun onPause() {
        showing = false
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        showing = true
        if (answerOnResume) {
            answerOnResume = false
            answer()
        }
    }

    override fun onDestroy() {
        setProximity(false)
        super.onDestroy()
    }

    private fun answer() {
        if (isGranted(Manifest.permission.RECORD_AUDIO)) {
            Graph.calls.accept()
        } else {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    /** Not answered: opens the chat with them, already recording a voice message. */
    private fun leaveVoiceMessage() {
        val peer = Graph.calls.state.value?.peerId ?: return
        startActivity(MainActivity.chatIntent(this, peer, record = true))
        Graph.calls.dismissEnded()
    }

    /** The chat with them; the call carries on, and the chat has a bar to come back to it. */
    private fun openChat() {
        val peer = Graph.calls.state.value?.peerId ?: return
        val open = {
            startActivity(MainActivity.chatIntent(this, peer))
            finish()
        }
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard != null && keyguard.isKeyguardLocked) {
            // The chat doesn't show over the lock screen: unlock first.
            keyguard.requestDismissKeyguard(
                this,
                object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() = open()
                },
            )
        } else {
            open()
        }
    }

    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
    }

    private fun setProximity(on: Boolean) {
        if (on) {
            if (proximityLock != null) return
            val power = getSystemService(PowerManager::class.java)
            if (!power.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) return
            proximityLock = power.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "AudioRouter:proximity").apply {
                setReferenceCounted(false)
                acquire(MAX_CALL_MS)
            }
        } else {
            proximityLock?.let { if (it.isHeld) it.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY) }
            proximityLock = null
        }
    }

    companion object {
        /** The call screen is in front (resumed): answering from here can use the mic. */
        @Volatile var showing = false
            private set

        private const val EXTRA_ANSWER = "answer"
        private const val MAX_CALL_MS = 4 * 60 * 60 * 1000L
        private val LIVE_PHASES = setOf(CallPhase.CONNECTING, CallPhase.ACTIVE, CallPhase.RECONNECTING)

        fun intent(context: Context, answer: Boolean = false): Intent =
            Intent(context, CallActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_ANSWER, answer)
    }
}
