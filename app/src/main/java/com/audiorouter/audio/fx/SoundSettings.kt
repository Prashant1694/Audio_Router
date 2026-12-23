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
    /** Take steady engine, road and wind noise out of your mic (learned per mic, see NoiseProfiles). */
    val noiseReduction: Boolean = false,
    /** Calls use about a quarter of the data (Opus at 16 kbps instead of 64): for slow or costly mobile data. */
    val lowData: Boolean = false,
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

/** Which set of sound tweaks calls use. */
enum class SoundProfile {
    /** When you're not riding. */
    EVERYDAY,

    /** While ride mode or a group ride is on: louder and clearer over the wind and the engine. */
    RIDING,
}

/**
 * Saved sound tweaks, one set for everyday and one for riding ([SoundProfile]); calls use the
 * riding set while ride mode or a group ride is on ([setRiding]). The data saver is shared by
 * both. The audio threads read [current] (a volatile snapshot of the set in use), so slider moves
 * and switches take effect within 10 ms without any locking.
 */
class SoundSettings(context: Context) {
    private val prefs = context.getSharedPreferences("sound", Context.MODE_PRIVATE)

    private val saved = SoundProfile.entries.associateWith { MutableStateFlow(load(it)) }
    private val views = saved.mapValues { it.value.asStateFlow() }

    private val _profile = MutableStateFlow(SoundProfile.EVERYDAY)
    /** The set calls use now. */
    val profile: StateFlow<SoundProfile> = _profile.asStateFlow()

    private val _params = MutableStateFlow(saved.getValue(SoundProfile.EVERYDAY).value)
    /** The tweaks of the set in use. */
    val params: StateFlow<SoundParams> = _params.asStateFlow()

    @Volatile
    var current: SoundParams = _params.value
        private set

    /** One set's tweaks (to change it while the other is in use). */
    fun paramsOf(which: SoundProfile): StateFlow<SoundParams> = views.getValue(which)

    /** Changes the set in use, or [which]. */
    @Synchronized
    fun update(which: SoundProfile = _profile.value, transform: (SoundParams) -> SoundParams) {
        val flow = saved.getValue(which)
        val next = transform(flow.value).clamped()
        flow.value = next
        save(which, next)
        // The data saver isn't a sound tweak: it's the same for both.
        for ((other, otherFlow) in saved) {
            if (other != which && otherFlow.value.lowData != next.lowData) otherFlow.value = otherFlow.value.copy(lowData = next.lowData)
        }
        publish()
    }

    /** Back to the set's default sound (the data saver stays as it is). */
    fun reset(which: SoundProfile = _profile.value) = update(which) { defaults(which).copy(lowData = it.lowData) }

    /** Ride mode or a group ride started (true) or ended. */
    @Synchronized
    fun setRiding(riding: Boolean) {
        _profile.value = if (riding) SoundProfile.RIDING else SoundProfile.EVERYDAY
        publish()
    }

    private fun publish() {
        val p = saved.getValue(_profile.value).value
        current = p
        _params.value = p
    }

    private fun defaults(which: SoundProfile) = when (which) {
        SoundProfile.EVERYDAY -> SoundParams()
        SoundProfile.RIDING -> RIDING_DEFAULTS
    }

    /** The everyday set keeps the names it always had. */
    private fun key(which: SoundProfile, name: String) = if (which == SoundProfile.EVERYDAY) name else "ride.$name"

    private fun load(which: SoundProfile): SoundParams {
        val d = defaults(which)
        return SoundParams(
            boostDb = prefs.getFloat(key(which, "boost"), d.boostDb),
            bassDb = prefs.getFloat(key(which, "bass"), d.bassDb),
            clarityDb = prefs.getFloat(key(which, "clarity"), d.clarityDb),
            trebleDb = prefs.getFloat(key(which, "treble"), d.trebleDb),
            evenOut = prefs.getBoolean(key(which, "evenOut"), d.evenOut),
            windFilter = prefs.getBoolean(key(which, "wind"), d.windFilter),
            micBoostDb = prefs.getFloat(key(which, "micBoost"), d.micBoostDb),
            noiseReduction = prefs.getBoolean(key(which, "noiseReduction"), d.noiseReduction),
            lowData = prefs.getBoolean("lowData", false),
        ).clamped()
    }

    private fun save(which: SoundProfile, p: SoundParams) {
        prefs.edit()
            .putFloat(key(which, "boost"), p.boostDb)
            .putFloat(key(which, "bass"), p.bassDb)
            .putFloat(key(which, "clarity"), p.clarityDb)
            .putFloat(key(which, "treble"), p.trebleDb)
            .putBoolean(key(which, "evenOut"), p.evenOut)
            .putBoolean(key(which, "wind"), p.windFilter)
            .putFloat(key(which, "micBoost"), p.micBoostDb)
            .putBoolean(key(which, "noiseReduction"), p.noiseReduction)
            .putBoolean("lowData", p.lowData)
            .apply()
    }

    companion object {
        /** Riding: their voice louder and clearer, levels evened out, and the steady noise taken out of your mic. */
        val RIDING_DEFAULTS = SoundParams(boostDb = 6f, clarityDb = 3f, evenOut = true, windFilter = true, noiseReduction = true)
    }
}
