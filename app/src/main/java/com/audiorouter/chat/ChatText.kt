package com.audiorouter.chat

/** How a message reads in one line: chat list, notifications, spoken aloud. */
object ChatText {
    fun preview(m: ChatMessage): String = when (m.type) {
        MsgType.TEXT -> m.text.orEmpty()
        MsgType.VOICE -> "🎤 Voice message (${length(m.durationMs)})"
        MsgType.PHOTO -> if (m.text.isNullOrBlank()) "📷 Photo" else "📷 ${m.text}"
        MsgType.VIDEO -> "🎥 Video (${length(m.durationMs)})"
        MsgType.AUTO -> "Auto-reply: ${m.text.orEmpty()}"
        MsgType.SOS -> "🆘 ${m.text ?: "Needs help"}"
        MsgType.ARRIVED -> "✅ ${m.text ?: "Arrived safely"}"
        MsgType.LOCATION -> "📍 Location"
        MsgType.CALL -> call(m)
        MsgType.SYSTEM -> m.text.orEmpty()
    }

    /** Spoken version (no emoji; says who it's from separately). */
    fun spoken(m: ChatMessage): String = when (m.type) {
        MsgType.TEXT, MsgType.AUTO, MsgType.SYSTEM -> m.text.orEmpty()
        MsgType.VOICE -> "a voice message"
        MsgType.PHOTO -> if (m.text.isNullOrBlank()) "a photo" else "a photo: ${m.text}"
        MsgType.VIDEO -> "a video"
        MsgType.SOS -> "an emergency alert. ${m.text.orEmpty()}"
        MsgType.ARRIVED -> m.text ?: "arrived safely"
        MsgType.LOCATION -> "their location"
        MsgType.CALL -> call(m)
    }

    fun call(m: ChatMessage): String {
        val outcome = m.data.optString("outcome")
        return when {
            outcome == "ended" -> (if (m.outgoing) "Outgoing call" else "Incoming call") + ", " + duration(m.durationMs)
            outcome == "missed" && !m.outgoing -> "Missed call"
            outcome == "declined" -> if (m.outgoing) "Call declined" else "Call you declined"
            outcome == "busy" -> "Call: they were on another call"
            outcome == "no_answer" -> "Call: no answer"
            outcome == "cancelled" -> if (m.outgoing) "Cancelled call" else "Missed call"
            else -> if (m.outgoing) "Call didn't go through" else "Missed call"
        }
    }

    /** 0:07, 1:23, 1:02:03. */
    fun duration(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    /** How long something is in all: like [duration], but never 0:00 for something very short. */
    fun length(ms: Long): String = duration(if (ms in 1..999) 1000 else ms)

    /** Why an outgoing message wasn't sent, from its error code. */
    fun failure(code: String?): String = when (code) {
        "no_key" -> "Not sent: their app is too old for messages. They need to update Audio Router."
        "not_contact", "unknown_user" -> "Not sent: you're no longer contacts."
        "inbox_full" -> "Not sent: too much is waiting for their phone. They need to open Audio Router and get it first."
        "too_large" -> "Not sent: the file is too big."
        "file_missing" -> "Not sent: the file is gone from this phone."
        "video_failed" -> "Not sent: this phone couldn't convert the video. Tap to try again."
        "no_space" -> "Not sent: this phone's storage is almost full. Make some room, then tap to try again."
        "gave_up" -> "Not sent after many tries. Tap to try again."
        else -> "Not sent. Tap to try again."
    }
}
