package com.audiorouter.ui.theme

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Where the app's colours come from. */
enum class ColorChoice(val label: String, val seed: Color?) {
    /** Android 12+: the phone's wallpaper colours (Material You). */
    WALLPAPER("Wallpaper", null),
    OCEAN("Ocean", Color(0xFF3B63D6)),
    VIOLET("Violet", Color(0xFF7B5CF0)),
    ROSE("Rose", Color(0xFFE0457B)),
    SUNSET("Sunset", Color(0xFFF0703C)),
    FOREST("Forest", Color(0xFF2E9D6A)),
    LAGOON("Lagoon", Color(0xFF0E9BAE)),
    ;

    companion object {
        val wallpaperAvailable: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

        /** What to show: the wallpaper isn't an option before Android 12. */
        val choices: List<ColorChoice> get() = if (wallpaperAvailable) entries else entries - WALLPAPER

        val default: ColorChoice get() = if (wallpaperAvailable) WALLPAPER else OCEAN
    }
}

enum class DarkMode(val label: String) { SYSTEM("Automatic"), LIGHT("Light"), DARK("Dark") }

/** The app's look, as chosen on the Settings tab. */
@Immutable
data class Appearance(
    val colors: ColorChoice = ColorChoice.default,
    val dark: DarkMode = DarkMode.SYSTEM,
    /** No blur and no moving background: for older phones, or to save battery. */
    val lighterEffects: Boolean = false,
)

class AppearanceSettings(context: Context) {
    private val prefs = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(load())
    val state: StateFlow<Appearance> = _state.asStateFlow()

    fun update(transform: (Appearance) -> Appearance) {
        _state.update(transform)
        val a = _state.value
        prefs.edit()
            .putString("colors", a.colors.name)
            .putString("dark", a.dark.name)
            .putBoolean("lighter", a.lighterEffects)
            .apply()
    }

    private fun load(): Appearance {
        val colors = prefs.getString("colors", null)
            ?.let { runCatching { ColorChoice.valueOf(it) }.getOrNull() }
            ?.takeIf { it != ColorChoice.WALLPAPER || ColorChoice.wallpaperAvailable }
            ?: ColorChoice.default
        val dark = prefs.getString("dark", null)?.let { runCatching { DarkMode.valueOf(it) }.getOrNull() } ?: DarkMode.SYSTEM
        return Appearance(colors, dark, prefs.getBoolean("lighter", false))
    }
}

/** Which costly effects to draw right now. */
@Immutable
data class Effects(
    /** Real blur behind bars and sheets (Android 12+). Off: a more solid tint instead. */
    val blur: Boolean = true,
    /** Slow ambient motion (the background's drift, glows). Off in battery saver and with animations off. */
    val ambient: Boolean = true,
    /** Entrances and other decorative motion. Off with the system's "remove animations". */
    val motion: Boolean = true,
)

val LocalEffects = staticCompositionLocalOf { Effects() }

/** [Effects] for [appearance], following battery saver and the system's "remove animations". */
@Composable
internal fun rememberEffects(appearance: Appearance): Effects {
    val context = LocalContext.current
    var saver by remember { mutableStateOf(isPowerSave(context)) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                saver = isPowerSave(context)
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
    val animationsOn = remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }
    val light = appearance.lighterEffects
    return Effects(
        blur = !light && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
        ambient = !light && !saver && animationsOn,
        motion = animationsOn,
    )
}

private fun isPowerSave(context: Context): Boolean =
    context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
