package com.audiorouter.ride

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.audiorouter.Graph
import com.audiorouter.R
import com.audiorouter.ride.track.RideRecord
import com.audiorouter.ride.track.RideText
import com.audiorouter.ui.CrashAlertActivity
import com.audiorouter.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Ride mode's notifications: the ongoing ride, "start ride mode?" and your help alert. */
object RideNotifications {
    const val CHANNEL_RIDE = "ride"
    const val CHANNEL_ASK = "ride_start"
    const val CHANNEL_ALERT = "help_countdown"
    const val CHANNEL_ALERT_STATUS = "help_status"
    const val CHANNEL_REPORT = "ride_report"
    const val RIDE_ID = 30
    private const val ASK_ID = 31
    private const val ALERT_ID = 32
    private const val ALERT_DONE_ID = 33
    private const val REPORT_ID = 34
    private const val ASK_TIMEOUT_MS = 20 * 60_000L
    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    fun createChannels(context: Context) {
        val ride = NotificationChannel(CHANNEL_RIDE, "Ride mode", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shown while ride mode is on, with Stop and I need help"
            setShowBadge(false)
        }
        val ask = NotificationChannel(CHANNEL_ASK, "Helmet connected", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Asks whether to start ride mode when your helmet connects"
            setShowBadge(false)
        }
        val alarm = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: Settings.System.DEFAULT_ALARM_ALERT_URI
        val alert = NotificationChannel(CHANNEL_ALERT, "Your help alert countdown", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "The alarm before your help alert goes out (after a crash, or when you ask for help)"
            setSound(
                alarm,
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 700, 400, 700, 400)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val status = NotificationChannel(CHANNEL_ALERT_STATUS, "Your help alert sent", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Who your help alert went to"
            setSound(null, null)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val report = NotificationChannel(CHANNEL_REPORT, "Ride reports", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "When a ride has ended and its report is ready"
            setShowBadge(false)
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(ride, ask, alert, status, report))
    }

    fun ongoing(context: Context, ride: RideState, s: RideSettings): Notification {
        val open = PendingIntent.getActivity(context, 30, MainActivity.rideIntent(context), FLAGS)
        val help = PendingIntent.getActivity(context, 31, CrashAlertActivity.helpIntent(context), FLAGS)
        val stop = PendingIntent.getBroadcast(context, 32, RideActionReceiver.intent(context, RideActionReceiver.ACTION_STOP), FLAGS)
        val needsTap = ride.active && (!ride.micReady || (!ride.locationReady && Locator.hasPermission(context)))
        val live = Graph.live.sharing.value?.takeIf { it.followers.isNotEmpty() }
        val text = when {
            !ride.active -> "Starting…"
            needsTap -> "Tap here once so calls can be answered hands-free and alerts know where you are"
            s.crashDetection && ride.crashWatch -> if (ride.gpsOn) "Crash detection on" else "Crash detection on, without GPS"
            s.readMessages -> "Messages are read aloud"
            else -> "Riding"
        } + if (live == null || !ride.active) "" else {
            val watching = live.watching.map { it.name }
            ". Shown live to ${live.followers.joinToString { it.name }}" +
                if (watching.isEmpty()) "" else " (watching now: ${watching.joinToString()})"
        }
        val builder = NotificationCompat.Builder(context, CHANNEL_RIDE)
            .setSmallIcon(R.drawable.ic_stat_ride)
            .setContentTitle("Ride mode on")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(R.drawable.ic_stat_sos, "I need help", help)
            .addAction(R.drawable.ic_stop, "Stop ride", stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (ride.active) builder.setUsesChronometer(true).setShowWhen(true).setWhen(ride.startedAt)
        return builder.build()
    }

    /** "Helmet connected: start ride mode?" Its button starts the ride with the mic and location allowed. */
    @SuppressLint("MissingPermission") // checked via areNotificationsEnabled()
    fun showAsk(context: Context, helmetName: String?) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        val start = PendingIntent.getForegroundService(context, 33, RideService.startIntent(context, StartedBy.NOTIFICATION), FLAGS)
        val open = PendingIntent.getActivity(context, 34, MainActivity.rideIntent(context), FLAGS)
        val dismiss = PendingIntent.getBroadcast(context, 35, RideActionReceiver.intent(context, RideActionReceiver.ACTION_DISMISS_ASK), FLAGS)
        val notification = NotificationCompat.Builder(context, CHANNEL_ASK)
            .setSmallIcon(R.drawable.ic_stat_ride)
            .setContentTitle(if (helmetName.isNullOrBlank()) "Helmet connected" else "$helmetName connected")
            .setContentText("Start ride mode?")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setTimeoutAfter(ASK_TIMEOUT_MS)
            .setContentIntent(open)
            .addAction(R.drawable.ic_ride, "Start ride", start)
            .addAction(R.drawable.ic_close, "Not now", dismiss)
            .build()
        manager.notify(ASK_ID, notification)
    }

    fun cancelAsk(context: Context) = NotificationManagerCompat.from(context).cancel(ASK_ID)

    /** A ride ended while the app wasn't open: its report. */
    @SuppressLint("MissingPermission") // checked via areNotificationsEnabled()
    fun showReport(context: Context, ride: RideRecord) {
        val manager = NotificationManagerCompat.from(context)
        val s = ride.summary ?: return
        if (!manager.areNotificationsEnabled()) return
        val open = PendingIntent.getActivity(context, 43, MainActivity.reportIntent(context, ride.id), FLAGS)
        val text = "${RideText.distance(s.distanceM)} in ${RideText.duration(s.totalMs)}, " +
            "top speed ${RideText.speed(s.topMps)}"
        val notification = NotificationCompat.Builder(context, CHANNEL_REPORT)
            .setSmallIcon(R.drawable.ic_stat_ride)
            .setContentTitle("Your ride report is ready")
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(R.drawable.ic_ride, "See the report", open)
            .build()
        manager.notify(REPORT_ID, notification)
    }

    fun cancelReport(context: Context) = NotificationManagerCompat.from(context).cancel(REPORT_ID)

    /** The help alert: an insistent alarm with a full-screen countdown, then (quietly) who it went to. */
    @SuppressLint("MissingPermission") // checked via areNotificationsEnabled()
    fun showAlert(context: Context, alert: HelpAlert) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        val screen = PendingIntent.getActivity(context, 36, CrashAlertActivity.intent(context), FLAGS)
        fun action(code: Int, action: String) = PendingIntent.getBroadcast(context, code, RideActionReceiver.intent(context, action), FLAGS)
        val title = when (alert.kind) {
            HelpAlert.Kind.CRASH -> "Crash detected"
            HelpAlert.Kind.MANUAL -> "Sending a help alert"
            HelpAlert.Kind.TEST -> "Test help alert"
        }
        if (alert.phase == HelpAlert.Phase.COUNTDOWN) {
            val left = (alert.sendAt - SystemClock.elapsedRealtime()).coerceAtLeast(0)
            val notification = NotificationCompat.Builder(context, CHANNEL_ALERT)
                .setSmallIcon(R.drawable.ic_stat_sos)
                .setContentTitle(title)
                .setContentText(if (alert.kind == HelpAlert.Kind.TEST) "Nothing will be sent." else "Your help alert goes out unless you tap I'm OK.")
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setContentIntent(screen)
                .setFullScreenIntent(screen, true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setShowWhen(true)
                .setWhen(System.currentTimeMillis() + left)
                .addAction(R.drawable.ic_check, "I'm OK", action(37, RideActionReceiver.ACTION_IM_OK))
                .addAction(R.drawable.ic_send, "Send now", action(38, RideActionReceiver.ACTION_SEND_NOW))
                .build()
            notification.flags = notification.flags or Notification.FLAG_INSISTENT
            manager.notify(ALERT_ID, notification)
            return
        }
        // Stops the alarm: an update would keep the insistent sound going.
        manager.cancel(ALERT_ID)
        val sent = alert.phase == HelpAlert.Phase.SENT
        val told = alert.sentTo.joinToString(", ")
        // Numbers without the app: their text waits in the messaging app for a tap on Send.
        val texts = if (alert.smsText != null) alert.smsTo else emptyList()
        val text = when {
            !sent -> "Getting your location…"
            alert.kind == HelpAlert.Kind.TEST -> "Test finished: nothing was sent." +
                (if (told.isNotEmpty()) " It would go to $told." else "") +
                (if (alert.smsTo.isNotEmpty()) " A text for ${alert.smsTo.joinToString(", ")} would be ready to send." else "")
            told.isEmpty() && texts.isNotEmpty() ->
                if (alert.smsOpened) "Your help text was opened in your messaging app. Check that it was sent." else "Your help text is ready: tap Text them, then Send."
            told.isEmpty() -> alert.problem ?: "No one could be told. Call for help."
            else -> "Sent to $told" + (if (alert.withLocation) ", with your location." else ", without a location.") +
                (if (texts.isNotEmpty() && !alert.smsOpened) " Your text for your emergency numbers is ready to send." else "")
        }
        val builder = NotificationCompat.Builder(context, CHANNEL_ALERT_STATUS)
            .setSmallIcon(R.drawable.ic_stat_sos)
            .setContentTitle(
                when {
                    !sent -> "Sending your help alert…"
                    alert.kind == HelpAlert.Kind.TEST -> "Test finished"
                    told.isEmpty() && texts.isNotEmpty() -> "Send your help text"
                    else -> "Help alert sent"
                },
            )
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(!sent)
            .setContentIntent(screen)
        if (sent) {
            if (alert.kind != HelpAlert.Kind.TEST && texts.isNotEmpty()) {
                // The messaging app opens from the alert screen (it unlocks the phone first).
                val compose = PendingIntent.getActivity(context, 42, CrashAlertActivity.sendTextIntent(context), FLAGS)
                builder.addAction(R.drawable.ic_chat, if (alert.smsOpened) "Text again" else "Text them", compose)
            }
            if (alert.kind != HelpAlert.Kind.TEST && (told.isNotEmpty() || alert.smsOpened)) {
                // Texted numbers are told from the messaging app too, so then it goes by the screen.
                val ok = if (alert.smsOpened) {
                    PendingIntent.getActivity(context, 41, CrashAlertActivity.tellOkIntent(context), FLAGS)
                } else {
                    action(39, RideActionReceiver.ACTION_TELL_OK)
                }
                builder.addAction(R.drawable.ic_check, "Tell them I'm OK", ok)
            }
            builder.addAction(R.drawable.ic_close, "Close", action(40, RideActionReceiver.ACTION_IM_OK))
        }
        manager.notify(ALERT_DONE_ID, builder.build())
    }

    fun cancelAlert(context: Context) {
        val manager = NotificationManagerCompat.from(context)
        manager.cancel(ALERT_ID)
        manager.cancel(ALERT_DONE_ID)
    }
}

/** The buttons in ride mode's notifications. */
class RideActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val ride = Graph.ride
        when (intent.action) {
            ACTION_STOP -> ride.stop()
            ACTION_DISMISS_ASK -> RideNotifications.cancelAsk(context)
            ACTION_IM_OK -> ride.cancelAlert()
            ACTION_SEND_NOW -> ride.sendAlertNow()
            ACTION_TELL_OK -> ride.tellOk()
            else -> return
        }
        // Give the messages a moment to leave before Android may pause the app.
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main.immediate).launch {
            withTimeoutOrNull(8_000) { Graph.chats.syncNow() }
            pending.finish()
        }
    }

    companion object {
        const val ACTION_STOP = "com.audiorouter.ride.STOP"
        const val ACTION_DISMISS_ASK = "com.audiorouter.ride.DISMISS_ASK"
        const val ACTION_IM_OK = "com.audiorouter.ride.IM_OK"
        const val ACTION_SEND_NOW = "com.audiorouter.ride.SEND_NOW"
        const val ACTION_TELL_OK = "com.audiorouter.ride.TELL_OK"

        fun intent(context: Context, action: String): Intent =
            Intent(context, RideActionReceiver::class.java).setAction(action)
    }
}
