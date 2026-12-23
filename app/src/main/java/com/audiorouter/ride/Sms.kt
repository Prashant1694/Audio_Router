package com.audiorouter.ride

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.net.toUri

/**
 * Text messages (SMS) for help alerts, to people who don't have the app. The phone's own
 * messaging app sends them, after one tap on Send. The app doesn't ask for SEND_SMS to do it by
 * itself: Play Protect refused to install 0.5.0, which did, and that is the likely reason.
 */
object Sms {
    /** The phone can send text messages at all (has a mobile radio). */
    fun available(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)

    /** The messaging app, with [text] written out to [numbers], ready to send. */
    fun compose(numbers: List<String>, text: String): Intent {
        // Samsung's messaging app splits recipients at commas, the others at semicolons.
        val separator = if (Build.MANUFACTURER.equals("samsung", ignoreCase = true)) "," else ";"
        return Intent(Intent.ACTION_SENDTO, "smsto:${numbers.joinToString(separator)}".toUri())
            .putExtra("sms_body", text)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
