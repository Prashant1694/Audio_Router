package com.audiorouter.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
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
        changeSound = { Graph.sound.update(it) },
        resetSound = { Graph.sound.reset() },
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        showOverLockScreen()
        volumeControlStream = AudioManager.STREAM_VOICE_CALL
        if (savedInstanceState == null) answerOnResume = intent.getBooleanExtra(EXTRA_ANSWER, false)

        setContent {
            AudioRouterTheme {
                val state by Graph.calls.state.collectAsStateWithLifecycle()
                val route by Graph.calls.route.collectAsStateWithLifecycle()
                val sound by Graph.sound.params.collectAsStateWithLifecycle()
                val current = state
                if (current != null) {
                    val preview = remember(current.callId) { Graph.calls.routePreview() }
                    CallScreen(current, route, preview, sound, actions)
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

    override fun onResume() {
        super.onResume()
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
        private const val EXTRA_ANSWER = "answer"
        private const val MAX_CALL_MS = 4 * 60 * 60 * 1000L
        private val LIVE_PHASES = setOf(CallPhase.CONNECTING, CallPhase.ACTIVE, CallPhase.RECONNECTING)

        fun intent(context: Context, answer: Boolean = false): Intent =
            Intent(context, CallActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_ANSWER, answer)
    }
}
