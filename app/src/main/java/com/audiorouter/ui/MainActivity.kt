package com.audiorouter.ui

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.audiorouter.data.Person
import com.audiorouter.ui.theme.AudioRouterTheme

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        volumeControlStream = AudioManager.STREAM_VOICE_CALL
        setContent {
            AudioRouterTheme {
                AppRoot(vm, openCall = { startActivity(CallActivity.intent(this)) })
            }
        }
        if (savedInstanceState == null) handleCallBack(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleCallBack(intent)
    }

    /** "Call back" from a missed-call notification: ask to confirm on the home screen. */
    private fun handleCallBack(intent: Intent?) {
        val uid = intent?.getStringExtra(EXTRA_CALL_UID) ?: return
        val name = intent.getStringExtra(EXTRA_CALL_NAME) ?: "Someone"
        intent.removeExtra(EXTRA_CALL_UID)
        vm.requestCall(Person(uid, name, null))
    }

    companion object {
        private const val EXTRA_CALL_UID = "callUid"
        private const val EXTRA_CALL_NAME = "callName"

        fun intent(context: Context): Intent =
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        fun callBackIntent(context: Context, uid: String, name: String): Intent =
            intent(context).putExtra(EXTRA_CALL_UID, uid).putExtra(EXTRA_CALL_NAME, name)
    }
}

private enum class Screen { HOME, SETTINGS, LAB }

@Composable
private fun AppRoot(vm: AppViewModel, openCall: () -> Unit) {
    val signedIn by vm.signedIn.collectAsStateWithLifecycle()
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    BackHandler(enabled = screen != Screen.HOME) {
        screen = if (screen == Screen.LAB) Screen.SETTINGS else Screen.HOME
    }
    when {
        screen == Screen.LAB -> LabScreen(onBack = { screen = Screen.SETTINGS })
        screen == Screen.SETTINGS -> SettingsScreen(vm, onBack = { screen = Screen.HOME }, onOpenLab = { screen = Screen.LAB })
        !vm.callingReady -> SetupScreen(
            pushReady = vm.pushReady,
            serverReady = vm.serverReady,
            onOpenSettings = { screen = Screen.SETTINGS },
            onOpenLab = { screen = Screen.LAB },
        )
        !signedIn -> WelcomeScreen(vm)
        else -> HomeScreen(vm, openCall, onOpenSettings = { screen = Screen.SETTINGS })
    }
}
