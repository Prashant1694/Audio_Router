package com.audiorouter.ride

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** Where the phone is, from Android's own location service (GPS and network; no Google account needed). */
object Locator {
    data class Fix(
        val lat: Double,
        val lng: Double,
        /** Metres (68 % confidence), when known. */
        val accuracyM: Float?,
        /** Metres per second, when the GPS knows it. */
        val speedMps: Float?,
        val bearing: Float?,
        /** System.currentTimeMillis() of the fix. */
        val atMs: Long,
        val ageMs: Long,
        /** SystemClock.elapsedRealtime() of the fix (for how old it is now). */
        val elapsedAtMs: Long,
        /** Metres, when known. Above sea level if [seaLevel]; else above the GPS's idea of the earth (up to 100 m off). */
        val altM: Float? = null,
        val seaLevel: Boolean = false,
    ) {
        /** How old the fix is now, in ms. */
        val ageNowMs: Long get() = (SystemClock.elapsedRealtime() - elapsedAtMs).coerceAtLeast(0)
    }

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun isEnabled(context: Context): Boolean {
        val manager = context.getSystemService(LocationManager::class.java) ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) manager.isLocationEnabled else
            providers(manager).isNotEmpty()
    }

    /** The newest fix Android already has, if any. */
    @SuppressLint("MissingPermission")
    fun lastKnown(context: Context): Fix? {
        if (!hasPermission(context)) return null
        val manager = context.getSystemService(LocationManager::class.java) ?: return null
        return providers(manager)
            .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.elapsedRealtimeNanos }
            ?.let(::toFix)
    }

    /**
     * A fresh fix: the first good one within [timeoutMs], else the last known one if it's no
     * older than [maxAgeMs]. Null without permission or with location turned off.
     */
    @SuppressLint("MissingPermission")
    suspend fun current(context: Context, timeoutMs: Long = 20_000, maxAgeMs: Long = 2 * 60_000): Fix? {
        if (!hasPermission(context)) return null
        val manager = context.getSystemService(LocationManager::class.java) ?: return null
        val recent = lastKnown(context)?.takeIf { it.ageMs <= 15_000 && (it.accuracyM ?: 999f) <= 50f }
        if (recent != null) return recent
        val providers = providers(manager)
        if (providers.isEmpty()) return null
        val fresh = withTimeoutOrNull(timeoutMs) { firstFix(context, manager, providers) }
        return fresh ?: lastKnown(context)?.takeIf { it.ageMs <= maxAgeMs }
    }

    /** The first fix from any of [providers] (network usually answers first, GPS more precisely). */
    @SuppressLint("MissingPermission")
    private suspend fun firstFix(context: Context, manager: LocationManager, providers: List<String>): Fix =
        suspendCancellableCoroutine { continuation ->
            val signals = mutableListOf<CancellationSignal>()
            val listeners = mutableListOf<LocationListener>()
            var done = false
            fun deliver(location: Location?) {
                if (location == null || done) return
                done = true
                signals.forEach { it.cancel() }
                listeners.forEach { runCatching { manager.removeUpdates(it) } }
                if (continuation.isActive) continuation.resume(toFix(location))
            }
            for (provider in providers) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val signal = CancellationSignal()
                    signals += signal
                    runCatching {
                        manager.getCurrentLocation(provider, signal, ContextCompat.getMainExecutor(context)) { deliver(it) }
                    }
                } else {
                    val listener = LocationListener { deliver(it) }
                    listeners += listener
                    @Suppress("DEPRECATION")
                    runCatching { manager.requestSingleUpdate(provider, listener, Looper.getMainLooper()) }
                }
            }
            continuation.invokeOnCancellation {
                signals.forEach { it.cancel() }
                listeners.forEach { runCatching { manager.removeUpdates(it) } }
            }
        }

    private fun providers(manager: LocationManager): List<String> =
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }

    fun toFix(location: Location): Fix {
        val ageMs = (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000
        val seaLevel = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && location.hasMslAltitude()
        return Fix(
            lat = location.latitude,
            lng = location.longitude,
            accuracyM = if (location.hasAccuracy()) location.accuracy else null,
            speedMps = if (location.hasSpeed()) location.speed else null,
            bearing = if (location.hasBearing()) location.bearing else null,
            atMs = location.time,
            ageMs = ageMs.coerceAtLeast(0),
            elapsedAtMs = location.elapsedRealtimeNanos / 1_000_000,
            altM = if (seaLevel) location.mslAltitudeMeters.toFloat() else if (location.hasAltitude()) location.altitude.toFloat() else null,
            seaLevel = seaLevel,
        )
    }

    /** A link anyone can open (any map app or the browser). */
    fun mapLink(lat: Double, lng: Double): String = "https://maps.google.com/?q=%.6f,%.6f".format(java.util.Locale.US, lat, lng)
}
