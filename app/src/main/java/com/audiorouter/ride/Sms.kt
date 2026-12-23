package com.audiorouter.ride

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import android.util.Log
import androidx.core.content.ContextCompat

/** Text messages (SMS) for help alerts, to people who don't have the app. Uses the phone plan. */
object Sms {
    /** The phone can send text messages at all (has a mobile radio). */
    fun available(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)

    fun allowed(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    /** Sends [text] to each of [numbers]. Returns the numbers the phone accepted it for. */
    @SuppressLint("MissingPermission") // checked in allowed()
    fun send(context: Context, numbers: List<String>, text: String): List<String> {
        if (numbers.isEmpty() || !available(context) || !allowed(context)) return emptyList()
        val manager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        } ?: return emptyList()
        return numbers.filter { number ->
            runCatching {
                val parts = manager.divideMessage(text)
                if (parts.size <= 1) {
                    manager.sendTextMessage(number, null, text, null, null)
                } else {
                    manager.sendMultipartTextMessage(number, null, parts, null, null)
                }
            }.onFailure { Log.w(TAG, "Couldn't text a help alert", it) }.isSuccess
        }
    }

    private const val TAG = "AudioRouter"
}
