package com.audiorouter.data

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.core.content.edit
import com.audiorouter.APP_NAME
import com.audiorouter.Graph
import com.google.firebase.messaging.FirebaseMessaging
import java.io.IOException
import java.security.PrivateKey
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
 * The install also has its own key pair for end-to-end encrypted messages (see [E2e]); the
 * private key never leaves the phone, except inside a "move to a new phone" code you show yourself.
 */
class Account(context: Context) {
    private val prefs = context.getSharedPreferences("account", Context.MODE_PRIVATE)
    private val renewLock = Mutex()
    private var lastRenewAt = 0L

    @Volatile private var uidValue: String? = prefs.getString(KEY_UID, null)
    @Volatile private var secretValue: String? = prefs.getString(KEY_SECRET, null)

    private val _name = MutableStateFlow(prefs.getString(KEY_NAME, null))
    val name: StateFlow<String?> = _name.asStateFlow()

    private val _code = MutableStateFlow(prefs.getString(KEY_CODE, null))
    /** Your friend code ("add me" code), once the server has given one. */
    val code: StateFlow<String?> = _code.asStateFlow()

    @Volatile private var keys: Pair<PrivateKey, String>? = null

    private val _signedIn = MutableStateFlow(computeSignedIn())
    /** Registered with the server and has a name. */
    val signedIn: StateFlow<Boolean> = _signedIn.asStateFlow()

    private val _pushProblem = MutableStateFlow<String?>(null)
    /** Why this phone can't be rung for calls, or null if it can. */
    val pushProblem: StateFlow<String?> = _pushProblem.asStateFlow()

    val uid: String? get() = uidValue

    val isSignedIn: Boolean get() = _signedIn.value

    /** This install's private key and published public key, created on first use. */
    @Synchronized
    fun e2eKeys(): Pair<PrivateKey, String> {
        keys?.let { return it }
        val storedPrivate = prefs.getString(KEY_E2E_PRIVATE, null)
        val storedPublic = prefs.getString(KEY_E2E_PUBLIC, null)
        val loaded = if (storedPrivate != null && storedPublic != null) {
            runCatching { E2e.parsePrivate(E2e.unb64(storedPrivate)) to storedPublic }.getOrNull()
        } else {
            null
        }
        val pair = loaded ?: E2e.generate().let { generated ->
            val publicText = E2e.publicText(generated.public)
            prefs.edit {
                putString(KEY_E2E_PRIVATE, E2e.b64(E2e.privateBytes(generated.private)))
                putString(KEY_E2E_PUBLIC, publicText)
            }
            generated.private to publicText
        }
        keys = pair
        return pair
    }

    val publicKey: String get() = e2eKeys().second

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
                        Graph.server.updateMe(clean, token, publicKey).also(::saveCode).name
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
            saveName(Graph.server.updateMe(cleanName(name), null).also(::saveCode).name)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IllegalStateException(friendlyError(e), e)
        }
    }

    /**
     * Tells the server where to ring this phone (it can change, and the server forgets an address
     * that didn't work), this install's public key, and that we're still around. [gapMs]: only if
     * the last time is longer ago. Main thread.
     */
    suspend fun refreshDevice(gapMs: Long = 0) {
        if (!isSignedIn) return
        val now = SystemClock.elapsedRealtime()
        if (refreshedAt != 0L && now - refreshedAt < gapMs) return
        refreshedAt = now
        try {
            withPushToken { Graph.server.updateMe(null, it, publicKey).also(::saveCode) }
        } catch (e: Exception) {
            refreshedAt = 0 // the next time the app is opened
            throw e
        }
    }

    private var refreshedAt = 0L

    /** Shows (or stops showing) "riding" to your contacts. */
    suspend fun setStatus(riding: Boolean) {
        if (!isSignedIn) return
        Graph.server.updateMe(null, null, status = if (riding) Person.STATUS_RIDING else "").also(::saveCode)
    }

    /** A new friend code: people who have the old one can no longer add you. */
    suspend fun newCode(): String = Graph.server.newCode().also { code ->
        prefs.edit { putString(KEY_CODE, code) }
        _code.value = code
    }

    fun saveCode(code: String?) {
        if (code == null || code == _code.value) return
        prefs.edit { putString(KEY_CODE, code) }
        _code.value = code
    }

    private fun saveCode(me: ServerApi.Me) = saveCode(me.code)

    // ---------------------------------------------------------------- moving to a new phone

    /**
     * Everything another phone needs to become you: server id and secret, name, and the
     * encryption keys. Shown as a QR code on this phone, scanned by the new one. Contacts live on
     * the server, so they come along; chat history stays on this phone.
     */
    fun exportTransfer(): String? {
        val uid = uidValue ?: return null
        val secret = secretValue ?: return null
        val (_, publicText) = e2eKeys()
        val privateText = prefs.getString(KEY_E2E_PRIVATE, null) ?: return null
        return org.json.JSONObject()
            .put("v", 1)
            .put("u", uid)
            .put("s", secret)
            .put("n", _name.value.orEmpty())
            .put("k", privateText)
            .put("p", publicText)
            .toString()
    }

    /** Becomes the account in a transfer code from another phone. Throws with a friendly message. */
    suspend fun importTransfer(text: String) {
        val json = runCatching { org.json.JSONObject(text) }.getOrNull()
        require(json != null && json.optInt("v") == 1) { "That isn't a transfer code from $APP_NAME." }
        val uid = json.optString("u")
        val secret = json.optString("s")
        val privateText = json.optString("k")
        val publicText = json.optString("p")
        require(uid.length == 22 && secret.length == 43 && privateText.isNotEmpty() && publicText.isNotEmpty()) {
            "The transfer code is incomplete. Show it again on the old phone."
        }
        runCatching { E2e.parsePrivate(E2e.unb64(privateText)); E2e.parsePublic(publicText) }
            .getOrElse { throw IllegalArgumentException("The transfer code's keys are damaged.") }
        prefs.edit {
            putString(KEY_UID, uid)
            putString(KEY_SECRET, secret)
            putString(KEY_E2E_PRIVATE, privateText)
            putString(KEY_E2E_PUBLIC, publicText)
            remove(KEY_CODE)
        }
        uidValue = uid
        secretValue = secret
        keys = null
        _code.value = null
        val name = json.optString("n").ifBlank { "Me" }
        try {
            // The server now rings this phone instead of the old one.
            val me = withPushToken { Graph.server.updateMe(name, it, publicKey) }
            saveCode(me)
            saveName(me.name)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            prefs.edit {
                remove(KEY_UID)
                remove(KEY_SECRET)
            }
            uidValue = null
            secretValue = null
            _signedIn.value = computeSignedIn()
            throw IllegalStateException(friendlyError(e), e)
        }
    }

    /** Forgets this phone's account (after moving it to a new phone). */
    fun signOut() {
        prefs.edit { clear() }
        uidValue = null
        secretValue = null
        keys = null
        _code.value = null
        _name.value = null
        _signedIn.value = false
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
        val registration = Graph.server.register(name, token, publicKey)
        prefs.edit {
            putString(KEY_UID, registration.uid)
            putString(KEY_SECRET, registration.secret)
        }
        saveCode(registration.code)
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
                "There's no $APP_NAME server at the address this app was built with (audioRouter.serverUrl). " +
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
        private const val KEY_CODE = "code"
        private const val KEY_E2E_PRIVATE = "e2ePrivate"
        private const val KEY_E2E_PUBLIC = "e2ePublic"
        private const val RENEW_GAP_MS = 10 * 60 * 1000L
    }
}
