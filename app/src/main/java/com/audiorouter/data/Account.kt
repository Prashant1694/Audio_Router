package com.audiorouter.data

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.core.content.edit
import com.audiorouter.Graph
import com.google.firebase.messaging.FirebaseMessaging
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await

/**
 * Who you are in the app. No account or phone number: you pick a display name, our server gives
 * this install a private id and secret, and keeps the address Firebase uses to ring this phone.
 */
class Account(context: Context) {
    private val prefs = context.getSharedPreferences("account", Context.MODE_PRIVATE)
    private val renewLock = Mutex()
    private var lastRenewAt = 0L

    @Volatile private var uidValue: String? = prefs.getString(KEY_UID, null)
    @Volatile private var secretValue: String? = prefs.getString(KEY_SECRET, null)

    private val _name = MutableStateFlow(prefs.getString(KEY_NAME, null))
    val name: StateFlow<String?> = _name.asStateFlow()

    private val _signedIn = MutableStateFlow(computeSignedIn())
    /** Registered with the server and has a name. */
    val signedIn: StateFlow<Boolean> = _signedIn.asStateFlow()

    private val _pushProblem = MutableStateFlow<String?>(null)
    /** Why this phone can't be rung for calls, or null if it can. */
    val pushProblem: StateFlow<String?> = _pushProblem.asStateFlow()

    val uid: String? get() = uidValue

    val isSignedIn: Boolean get() = _signedIn.value

    /** "uid.secret" for the server, or null before signing in. */
    fun authToken(): String? {
        val uid = uidValue ?: return null
        val secret = secretValue ?: return null
        return "$uid.$secret"
    }

    suspend fun signIn(name: String) {
        val clean = cleanName(name)
        try {
            val saved = withPushToken { token ->
                if (authToken() != null) {
                    // Signed up before (e.g. the name was cleared): keep the same id if the server still knows it.
                    try {
                        Graph.server.updateMe(clean, token)
                    } catch (e: ServerError) {
                        if (e.status != 401) throw e
                        register(clean, token)
                    }
                } else {
                    register(clean, token)
                }
            }
            saveName(saved)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IllegalStateException(friendlyError(e), e)
        }
    }

    suspend fun rename(name: String) {
        try {
            saveName(Graph.server.updateMe(cleanName(name), null))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IllegalStateException(friendlyError(e), e)
        }
    }

    /** At app start: tells the server where to ring this phone (it can change), and that we're still around. */
    suspend fun refreshDevice() {
        if (!isSignedIn) return
        withPushToken { Graph.server.updateMe(null, it) }
    }

    /**
     * Runs [block] with this phone's push address. If Firebase says that address is no good,
     * gets a fresh one and tries once more.
     */
    private suspend fun <T> withPushToken(block: suspend (token: String?) -> T): T {
        val token = pushToken()
        return try {
            block(token)
        } catch (e: ServerError) {
            if (e.code != "invalid_push_token" || token == null) throw e
            Log.w(TAG, "The push address was rejected; getting a new one")
            try {
                // Deprecated along with registration tokens (see pushToken); still how to get a fresh one.
                @Suppress("DEPRECATION")
                FirebaseMessaging.getInstance().deleteToken().await()
            } catch (c: CancellationException) {
                throw c
            } catch (other: Exception) {
                Log.w(TAG, "Couldn't reset the push address", other)
            }
            block(pushToken())
        }
    }

    /** Firebase gave this phone a new push address (any thread). */
    fun saveToken(token: String) {
        if (!isSignedIn) return
        Graph.appScope.launch {
            runCatching { Graph.server.updateMe(null, token) }
                .onFailure { Log.w(TAG, "Couldn't save the push token", it) }
        }
    }

    /**
     * The server rejected [failedToken] (e.g. its data was reset): sign up again under the same
     * name. True if there are new credentials to retry with.
     */
    suspend fun renew(failedToken: String): Boolean = renewLock.withLock {
        val current = authToken()
        if (current != failedToken) return@withLock current != null // someone else renewed already
        val name = _name.value ?: return@withLock false
        val now = SystemClock.elapsedRealtime()
        if (lastRenewAt != 0L && now - lastRenewAt < RENEW_GAP_MS) return@withLock false
        lastRenewAt = now
        Log.w(TAG, "The server didn't recognise this phone; signing up again")
        try {
            register(name, pushToken())
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Signing up again failed", e)
            false
        }
    }

    private suspend fun register(name: String, token: String?): String {
        val registration = Graph.server.register(name, token)
        prefs.edit {
            putString(KEY_UID, registration.uid)
            putString(KEY_SECRET, registration.secret)
        }
        uidValue = registration.uid
        secretValue = registration.secret
        _signedIn.value = computeSignedIn()
        return registration.name
    }

    /** This phone's Firebase push address, or null if it has none (then it can call but not be called). */
    private suspend fun pushToken(): String? = try {
        // Registration tokens are deprecated in favour of installation ids (FIDs), but still work, and
        // the server's FCM call accepts either. Switch both together when Firebase retires tokens.
        @Suppress("DEPRECATION")
        val token = FirebaseMessaging.getInstance().token.await()
        _pushProblem.value = null
        token
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "No push token", e)
        _pushProblem.value = "This phone couldn't register for incoming calls (${e.message ?: e.javaClass.simpleName}). " +
            "You can still call others. Incoming calls need Google Play services, installed and up to date."
        null
    }

    private fun saveName(name: String) {
        prefs.edit { putString(KEY_NAME, name) }
        _name.value = name
        _signedIn.value = computeSignedIn()
    }

    private fun computeSignedIn(): Boolean = authToken() != null && _name.value != null

    private fun cleanName(name: String): String {
        var clean = name.replace(Regex("\\p{Cntrl}"), "").trim().replace(Regex("\\s+"), " ")
        if (clean.codePointCount(0, clean.length) > MAX_NAME) {
            clean = clean.substring(0, clean.offsetByCodePoints(0, MAX_NAME)).trim()
        }
        require(clean.isNotEmpty()) { "Please enter a name." }
        return clean
    }

    private fun friendlyError(e: Exception): String = when (e) {
        is ServerError -> when {
            e.code == "server_not_configured" ->
                "The server isn't fully set up: its Firebase key (FIREBASE_SERVICE_ACCOUNT) is missing. See server/README.md."
            e.code == "push_sender_mismatch" ->
                "The server's Firebase key is from a different Firebase project than this app's google-services.json. " +
                    "Use files from the same project."
            e.code == "invalid_push_token" ->
                "Firebase rejected this phone's push address. Check that google-services.json and the server's " +
                    "Firebase key come from the same project, then try again."
            e.code == "directory_full" -> "The server's people list is full."
            e.code == "bad_name" -> "Please use a different name (1 to $MAX_NAME characters)."
            e.status == 404 ->
                "There's no Audio Router server at the address this app was built with (audioRouter.serverUrl). " +
                    "Check the address, or deploy the latest server."
            else -> "The server said: ${e.code} (HTTP ${e.status})."
        }
        is IOException -> "Couldn't reach the server. Check your internet connection. (${e.message ?: "no details"})"
        is IllegalArgumentException -> e.message ?: "Invalid name"
        else -> e.message ?: e.javaClass.simpleName
    }

    companion object {
        const val MAX_NAME = 40
        private const val TAG = "AudioRouter"
        private const val KEY_UID = "uid"
        private const val KEY_SECRET = "secret"
        private const val KEY_NAME = "name"
        private const val RENEW_GAP_MS = 10 * 60 * 1000L
    }
}
