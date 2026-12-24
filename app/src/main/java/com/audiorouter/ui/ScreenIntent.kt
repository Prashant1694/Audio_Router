package com.audiorouter.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * An intent that really shows [screen], from anywhere: a notification, a tile, another screen.
 *
 * Asked for the screen the app was started with, Android only brings the app to the front the way
 * it is. After a call that came in with the app closed, that's the call screen: once you had gone
 * on to the chat, the next call couldn't be answered from its notification, and "Return" did
 * nothing. The last flag brings the screen itself to the front, or opens it again.
 */
internal fun screenIntent(context: Context, screen: Class<out Activity>): Intent {
    val showIt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
    } else {
        Intent.FLAG_ACTIVITY_CLEAR_TOP // (Ignores the other one here. This one also closes what's on top of the screen.)
    }
    return Intent(context, screen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or showIt)
}
