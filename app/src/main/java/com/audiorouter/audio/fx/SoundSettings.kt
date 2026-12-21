package com.audiorouter.audio.fx

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Sound tweaks for calls. Changes apply live, mid-call. */
data class SoundParams(
    /** Extra loudness for the other person's voice, on top of the phone's volume. 0..12 dB. */
    val boostDb: Float = 0f,
    /** Low shelf at 200 Hz. -6..+6 dB. */
    val bassDb: Float = 0f,
    /** Presence peak at 2.5 kHz, where speech consonants live. -6..+6 dB. */
    val clarityDb: Float = 0f,
    /** High shelf at 6 kHz. -6..+6 dB. */
    val trebleDb: Float = 0f,
    /** Compress the other person's voice so quiet and loud moments sound similar. */
    val evenOut: Boolean = false,
    /** Cut wind and engine rumble from your mic (below ~150 Hz) before it is sent. */
    val windFilter: Boolean = true,
    /** Extra loudness for your own voice. 0..12 dB. */
    val micBoostDb: Float = 0f,
) {
    val incomingFlat: Boolean
        get() = boostDb == 0f && bassDb == 0f && clarityDb == 0f && trebleDb == 0f && !evenOut

    fun clamped(): SoundParams = copy(
        boostDb = boostDb.coerceIn(0f, MAX_BOOST_DB),
        bassDb = bassDb.coerceIn(-MAX_EQ_DB, MAX_EQ_DB),
        clarityDb = clarityDb.coerceIn(-MAX_EQ_DB, MAX_EQ_DB),
        trebleDb = trebleDb.coerceIn(-MAX_EQ_DB, MAX_EQ_DB),
        micBoostDb = micBoostDb.coerceIn(0f, MAX_BOOST_DB),
    )

    companion object {
        const val MAX_BOOST_DB = 12f
        const val MAX_EQ_DB = 6f
    }
}

/**
 * Saved sound tweaks. The audio threads read [current] (a volatile snapshot), so slider moves
 * take effect within 10 ms without any locking.
 */
class SoundSettings(context: Context) {
    private val prefs = context.getSharedPreferences("sound", Context.MODE_PRIVATE)

    private val _params = MutableStateFlow(load())
    val params: StateFlow<SoundParams> = _params.asStateFlow()

    @Volatile
    var current: SoundParams = _params.value
        private set

    fun update(transform: (SoundParams) -> SoundParams) {
        val next = transform(_params.value).clamped()
        current = next
        _params.value = next
        save(next)
    }

    fun reset() = update { SoundParams() }

    private fun load() = SoundParams(
        boostDb = prefs.getFloat("boost", 0f),
        bassDb = prefs.getFloat("bass", 0f),
        clarityDb = prefs.getFloat("clarity", 0f),
        trebleDb = prefs.getFloat("treble", 0f),
        evenOut = prefs.getBoolean("evenOut", false),
        windFilter = prefs.getBoolean("wind", true),
        micBoostDb = prefs.getFloat("micBoost", 0f),
    ).clamped()

    private fun save(p: SoundParams) {
        prefs.edit()
            .putFloat("boost", p.boostDb)
            .putFloat("bass", p.bassDb)
            .putFloat("clarity", p.clarityDb)
            .putFloat("treble", p.trebleDb)
            .putBoolean("evenOut", p.evenOut)
            .putBoolean("wind", p.windFilter)
            .putFloat("micBoost", p.micBoostDb)
            .apply()
    }
}
