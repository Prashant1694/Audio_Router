package com.audiorouter.ride

import android.content.Context
import androidx.core.content.edit
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** What happens when the helmet connects. */
enum class HelmetStart { OFF, ASK, AUTO }

/** Calls from people who aren't favourites, while you ride. */
enum class OthersCalling {
    /** Rings as usual (and says who it is, if announcing is on). */
    RING,
    /** Not answered: they get "I'm riding" as a message, you get a missed call. */
    DECLINE_WITH_TEXT,
}

/** A place you often ride to. Ending a ride within [radiusM] of it can tell your arrival contacts. */
data class Place(val name: String, val lat: Double, val lng: Double, val radiusM: Int = 250) {
    fun distanceM(lat2: Double, lng2: Double): Double = distanceM(lat, lng, lat2, lng2)

    companion object {
        /** Great-circle distance (haversine), metres. */
        fun distanceM(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
            val r = 6_371_000.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLng = Math.toRadians(lng2 - lng1)
            val a = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2) * sin(dLng / 2)
            return 2 * r * atan2(sqrt(a), sqrt(1 - a))
        }
    }
}

data class RideSettings(
    val helmetStart: HelmetStart = HelmetStart.ASK,
    /** Only this Bluetooth device counts as the helmet (its address); null: any headset. */
    val helmetAddress: String? = null,
    val helmetName: String? = null,
    /** End ride mode when the helmet disconnects. */
    val stopWithHelmet: Boolean = true,
    /** Show "riding" next to your name on your contacts' phones. */
    val shareRiding: Boolean = true,
    /** Answer favourites' calls by themselves after a short countdown. */
    val autoAnswerFavourites: Boolean = true,
    val autoAnswerDelaySec: Int = 4,
    val othersCalling: OthersCalling = OthersCalling.RING,
    /** Say who's calling in your earphones. */
    val announceCallers: Boolean = true,
    /** Read messages aloud in your earphones. */
    val readMessages: Boolean = true,
    /** Play voice messages by themselves after saying who they're from. */
    val playVoiceNotes: Boolean = true,
    /** After a message is read aloud: a tone, then what you say goes back as a voice message. */
    val voiceReplies: Boolean = false,
    /** Group rides: show the others where you are (on their radar). */
    val shareInGroup: Boolean = true,
    /** Answer messages with [autoReplyText] (once per person per ride). */
    val autoReply: Boolean = false,
    val autoReplyText: String = DEFAULT_REPLY,
    val crashDetection: Boolean = true,
    val crashLevel: CrashSensitivity = CrashSensitivity.MEDIUM,
    /** Seconds to cancel a crash alert before your SOS contacts get it. */
    val sosCountdownSec: Int = 30,
    /** Also send a text message (SMS) to these numbers. Uses your phone plan. */
    val sosSms: Boolean = false,
    val sosNumbers: List<String> = emptyList(),
    /** Tell your arrival contacts when a ride ends at a saved place. */
    val arrivalAlerts: Boolean = true,
    val places: List<Place> = emptyList(),
    /** Keep the way you rode, for the ride's report (on this phone only). */
    val recordRides: Boolean = true,
    /** Every ride is shown live to [liveWith], from its start. */
    val liveEveryRide: Boolean = false,
    /** The people you last shared a ride with (uids). */
    val liveWith: List<String> = emptyList(),
) {
    fun clamped() = copy(
        autoAnswerDelaySec = autoAnswerDelaySec.coerceIn(0, 15),
        sosCountdownSec = sosCountdownSec.coerceIn(10, 120),
        autoReplyText = autoReplyText.trim().take(300).ifEmpty { DEFAULT_REPLY },
        sosNumbers = sosNumbers.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(5),
        places = places.take(20),
        liveWith = liveWith.distinct().take(20),
    )

    companion object {
        const val DEFAULT_REPLY = "I'm riding right now. I'll get back to you when I stop."
        const val DECLINE_TEXT = "I'm riding and can't take calls right now. I'll call you back when I stop."
    }
}

/** Saved ride settings. */
class RidePrefs(context: Context) {
    private val prefs = context.getSharedPreferences("ride", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<RideSettings> = _settings.asStateFlow()

    val current: RideSettings get() = _settings.value

    fun update(transform: (RideSettings) -> RideSettings) {
        val next = transform(_settings.value).clamped()
        _settings.value = next
        prefs.edit { putString(KEY, toJson(next).toString()) }
    }

    /** When the ride in progress started (kept so a restart by Android can carry on with it). */
    val activeSince: Long?
        get() = prefs.getLong(KEY_ACTIVE, 0L).takeIf { it > 0 }

    fun setActive(since: Long?) = prefs.edit {
        if (since == null) remove(KEY_ACTIVE) else putLong(KEY_ACTIVE, since)
        remove(KEY_ALIVE)
    }

    /** The last moment the ride in progress was seen going on (0: never). */
    var aliveAt: Long
        get() = prefs.getLong(KEY_ALIVE, 0L)
        set(value) = prefs.edit { putLong(KEY_ALIVE, value) }

    /** When a ride that was cut off was last carried on with. */
    var pickedUpAt: Long
        get() = prefs.getLong(KEY_PICKED_UP, 0L)
        set(value) = prefs.edit { putLong(KEY_PICKED_UP, value) }

    private fun load(): RideSettings {
        val text = prefs.getString(KEY, null) ?: return RideSettings()
        return runCatching { fromJson(JSONObject(text)) }.getOrElse { RideSettings() }.clamped()
    }

    private fun toJson(s: RideSettings) = JSONObject()
        .put("helmetStart", s.helmetStart.name)
        .put("helmetAddress", s.helmetAddress)
        .put("helmetName", s.helmetName)
        .put("stopWithHelmet", s.stopWithHelmet)
        .put("shareRiding", s.shareRiding)
        .put("autoAnswerFavourites", s.autoAnswerFavourites)
        .put("autoAnswerDelaySec", s.autoAnswerDelaySec)
        .put("othersCalling", s.othersCalling.name)
        .put("announceCallers", s.announceCallers)
        .put("readMessages", s.readMessages)
        .put("playVoiceNotes", s.playVoiceNotes)
        .put("voiceReplies", s.voiceReplies)
        .put("shareInGroup", s.shareInGroup)
        .put("autoReply", s.autoReply)
        .put("autoReplyText", s.autoReplyText)
        .put("crashDetection", s.crashDetection)
        .put("crashLevel", s.crashLevel.name)
        .put("sosCountdownSec", s.sosCountdownSec)
        .put("sosSms", s.sosSms)
        .put("sosNumbers", JSONArray(s.sosNumbers))
        .put("arrivalAlerts", s.arrivalAlerts)
        .put("recordRides", s.recordRides)
        .put("liveEveryRide", s.liveEveryRide)
        .put("liveWith", JSONArray(s.liveWith))
        .put(
            "places",
            JSONArray(s.places.map { JSONObject().put("name", it.name).put("lat", it.lat).put("lng", it.lng).put("r", it.radiusM) }),
        )

    private fun fromJson(j: JSONObject): RideSettings {
        val d = RideSettings()
        fun str(name: String) = if (j.isNull(name)) null else j.optString(name)
        return RideSettings(
            helmetStart = enumOr(str("helmetStart"), d.helmetStart),
            helmetAddress = str("helmetAddress"),
            helmetName = str("helmetName"),
            stopWithHelmet = j.optBoolean("stopWithHelmet", d.stopWithHelmet),
            shareRiding = j.optBoolean("shareRiding", d.shareRiding),
            autoAnswerFavourites = j.optBoolean("autoAnswerFavourites", d.autoAnswerFavourites),
            autoAnswerDelaySec = j.optInt("autoAnswerDelaySec", d.autoAnswerDelaySec),
            othersCalling = enumOr(str("othersCalling"), d.othersCalling),
            announceCallers = j.optBoolean("announceCallers", d.announceCallers),
            readMessages = j.optBoolean("readMessages", d.readMessages),
            playVoiceNotes = j.optBoolean("playVoiceNotes", d.playVoiceNotes),
            voiceReplies = j.optBoolean("voiceReplies", d.voiceReplies),
            shareInGroup = j.optBoolean("shareInGroup", d.shareInGroup),
            autoReply = j.optBoolean("autoReply", d.autoReply),
            autoReplyText = str("autoReplyText") ?: d.autoReplyText,
            crashDetection = j.optBoolean("crashDetection", d.crashDetection),
            crashLevel = enumOr(str("crashLevel"), d.crashLevel),
            sosCountdownSec = j.optInt("sosCountdownSec", d.sosCountdownSec),
            sosSms = j.optBoolean("sosSms", d.sosSms),
            sosNumbers = j.optJSONArray("sosNumbers")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList(),
            arrivalAlerts = j.optBoolean("arrivalAlerts", d.arrivalAlerts),
            places = j.optJSONArray("places")?.let { a ->
                (0 until a.length()).mapNotNull { i ->
                    val p = a.optJSONObject(i) ?: return@mapNotNull null
                    Place(p.optString("name", "Place"), p.optDouble("lat"), p.optDouble("lng"), p.optInt("r", 250))
                }
            } ?: emptyList(),
            recordRides = j.optBoolean("recordRides", d.recordRides),
            liveEveryRide = j.optBoolean("liveEveryRide", d.liveEveryRide),
            liveWith = j.optJSONArray("liveWith")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList(),
        )
    }

    private inline fun <reified T : Enum<T>> enumOr(name: String?, default: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: default

    private companion object {
        const val KEY = "settings"
        const val KEY_ACTIVE = "activeSince"
        const val KEY_ALIVE = "aliveAt"
        const val KEY_PICKED_UP = "pickedUpAt"
    }
}
