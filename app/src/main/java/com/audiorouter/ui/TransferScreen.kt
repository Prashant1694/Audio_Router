package com.audiorouter.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.audiorouter.APP_NAME
import com.audiorouter.Graph
import com.audiorouter.R
import com.audiorouter.qr.Ecc
import com.audiorouter.ui.design.GlassButton
import com.audiorouter.ui.design.GlassDialog
import com.audiorouter.ui.design.GlassTopBar
import com.audiorouter.ui.design.HeroButton
import com.audiorouter.ui.design.ScreenScaffold
import com.audiorouter.ui.design.Springs
import kotlinx.coroutines.launch

/**
 * Moving to a new phone: this phone shows a QR code holding your account and encryption keys;
 * the new phone scans it on its welcome screen and becomes you (same contacts, same friend code).
 * Chat history stays here. Then this phone signs out.
 */
@Composable
fun TransferScreen(onBack: () -> Unit, onSignedOut: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showCode by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }

    // The code is as good as your password: keep it out of screenshots and the recent-apps view.
    DisposableEffect(showCode) {
        val window = (context as? android.app.Activity)?.window
        if (showCode) window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) }
    }

    val scroll = rememberScrollState()
    val scrolled by remember { derivedStateOf { scroll.value > 0 } }
    ScreenScaffold(
        topBar = { GlassTopBar("Move to a new phone", onBack = onBack, solid = scrolled) },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(
                    start = 16.dp,
                    end = 16.dp,
                    top = padding.calculateTopPadding() + 4.dp,
                    bottom = 24.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
                ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            CardColumn {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Step(1, "Install $APP_NAME on the new phone and open it.")
                    Step(2, "On its welcome screen, tap \"Moving from another phone? Scan its code\".")
                    Step(3, "Show the code below and let the new phone scan it.")
                    Step(4, "Then sign out here.")
                }
            }
            InfoBanner(
                title = "Only for your own new phone",
                text = "The code lets a phone become you: take your calls and read your new messages. Don't show it to anyone else. " +
                    "Your contacts and friend code move along; chats, rides and stickers stay on this phone.",
                tone = Tone.ATTENTION,
            )
            AnimatedVisibility(
                visible = showCode,
                modifier = Modifier.align(Alignment.CenterHorizontally),
                enter = fadeIn(Springs.effect()) + scaleIn(Springs.bouncy(), initialScale = 0.85f) + expandVertically(Springs.spatial()),
                exit = fadeOut(Springs.effect()) + scaleOut(Springs.effect(), targetScale = 0.9f) + shrinkVertically(Springs.spatial()),
            ) {
                val payload = remember { Graph.account.exportTransfer() }
                if (payload == null) {
                    Text("Sign in first.", color = MaterialTheme.colorScheme.error)
                } else {
                    // Dark on white for the camera, on a tile glowing in the palette.
                    val tile = RoundedCornerShape(24.dp)
                    QrImage(
                        payload,
                        ecc = Ecc.LOW,
                        modifier = Modifier
                            .fillMaxWidth(0.9f)
                            .dropShadow(tile, Shadow(radius = 28.dp, color = MaterialTheme.colorScheme.primary, offset = DpOffset(0.dp, 10.dp), alpha = 0.3f))
                            .clip(tile),
                        description = "Your account transfer code",
                    )
                }
            }
            if (showCode) {
                GlassButton("Hide the code", onClick = { showCode = false }, modifier = Modifier.fillMaxWidth(), icon = R.drawable.ic_close)
            } else {
                HeroButton("Show the code", onClick = { showCode = true }, modifier = Modifier.fillMaxWidth(), icon = R.drawable.ic_qr_code)
            }
            TextButton(onClick = { confirmSignOut = true }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text("The new phone is set up: sign out here", color = MaterialTheme.colorScheme.error)
            }
        }
    }

    if (confirmSignOut) {
        GlassDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Sign out of this phone?") },
            text = {
                Text(
                    "Do this only once the new phone works (it shows your contacts). This phone forgets your account " +
                        "and deletes its chats, rides and stickers.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmSignOut = false
                        scope.launch {
                            Graph.ride.wipe()
                            Graph.chats.wipe()
                            Graph.stickers.wipe()
                            AppShortcuts.clear(context.applicationContext)
                            Graph.account.signOut()
                            onSignedOut()
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Sign out") }
            },
            dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text("Cancel") } },
        )
    }
}
