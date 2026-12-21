package com.audiorouter.data

import android.os.SystemClock
import android.util.Log
import com.audiorouter.BuildConfig
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.PeerConnection

/** The server answered with an error. [code] is its error code, e.g. "unknown_user". */
class ServerError(val status: Int, val code: String, val body: JSONObject?) : Exception("server said $status $code") {
    /** Worth trying again later: the server or Cloudflare had a hiccup. */
    val retryable: Boolean get() = status >= 500 || status == 429

    /** The call's state, for errors about a call (e.g. "not_ringing"). */
    val state: String? get() = body?.str("state")
}

/**
 * Talks to our Cloudflare server (server/worker): sign-up, the people list, call setup, and relay
 * (TURN) credentials for networks that block direct calls. Ringing goes out from the server
 * through Firebase Cloud Messaging.
 *
 * Requests carry `Authorization: Bearer <uid>.<secret>` from [token]. If the server no longer
 * knows this phone (401), [renew] may register again, and the request is tried once more.
 */
class ServerApi(
    private val token: () -> String?,
    private val renew: suspend (failedToken: String) -> Boolean,
) {
    data class Registration(val uid: String, val secret: String, val name: String)

    sealed interface RingResult {
        /** Firebase accepted the ring for delivery. */
        data object Sent : RingResult
        /** The other person's phone can't be rung (no app installed any more, or never registered for pushes). */
        data object Unreachable : RingResult
        data class Failed(val reason: String) : RingResult
    }

    private val base = BuildConfig.SERVER_URL

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        // workers.dev's bot check can block unnamed library clients; say who we are.
        .addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("User-Agent", USER_AGENT).build())
        }
        .build()

    // Call updates arrive whenever they happen, so no read timeout; CallSignaling pings instead.
    private val sockets: OkHttpClient = http.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).build()

    @Volatile private var cachedIce: List<PeerConnection.IceServer>? = null
    @Volatile private var cachedIceUntil = 0L

    // ------------------------------------------------------------------ you

    suspend fun register(name: String, pushToken: String?): Registration {
        val body = JSONObject().put("name", name)
        if (pushToken != null) body.put("pushToken", pushToken)
        val json = call("POST", "/v1/register", body, auth = false)
        return Registration(json.getString("uid"), json.getString("secret"), json.getString("name"))
    }

    /** Updates your name and/or push token (null = unchanged). Returns your name as the server has it. */
    suspend fun updateMe(name: String?, pushToken: String?): String {
        val body = JSONObject()
        if (name != null) body.put("name", name)
        if (pushToken != null) body.put("pushToken", pushToken)
        return call("POST", "/v1/me", body).getString("name")
    }

    /** Everyone else who uses the app, sorted by name. */
    suspend fun people(): List<Person> {
        val list = call("GET", "/v1/people").getJSONArray("people")
        return (0 until list.length()).mapNotNull { i ->
            val entry = list.optJSONObject(i) ?: return@mapNotNull null
            Person(
                uid = entry.str("uid") ?: return@mapNotNull null,
                name = entry.str("name") ?: return@mapNotNull null,
                lastSeenMs = entry.optLong("seenAt", 0L).takeIf { it > 0 },
            )
        }
    }

    // ------------------------------------------------------------------ network helpers

    /** STUN/TURN servers for a call, cached as long as the server says they stay valid (at most an hour). */
    suspend fun iceServers(): List<PeerConnection.IceServer> {
        cachedIce?.let { if (SystemClock.elapsedRealtime() < cachedIceUntil) return it }
        return try {
            val json = call("GET", "/v1/ice")
            val servers = parseIce(json.getJSONArray("iceServers"))
            val hasRelay = servers.any { server -> server.urls.any { it.startsWith("turn") } }
            val ttlMs = json.optLong("ttl", 0L) * 1000
            // Without a relay (the server's TURN request failed) ask again soon: some networks need it.
            val keepMs = if (hasRelay) ttlMs.coerceIn(0L, ICE_CACHE_MS) else NO_RELAY_CACHE_MS
            cachedIce = servers
            cachedIceUntil = SystemClock.elapsedRealtime() + keepMs
            servers
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't fetch relay servers; direct connections only", e)
            FALLBACK_ICE.map { PeerConnection.IceServer.builder(it).createIceServer() }
        }
    }

    private fun parseIce(list: JSONArray): List<PeerConnection.IceServer> =
        (0 until list.length()).map { i ->
            val entry = list.getJSONObject(i)
            val urls = when (val raw = entry.get("urls")) {
                is JSONArray -> (0 until raw.length()).map { raw.getString(it) }
                else -> listOf(raw.toString())
            }
            PeerConnection.IceServer.builder(urls)
                .setUsername(entry.str("username").orEmpty())
                .setPassword(entry.str("credential").orEmpty())
                .createIceServer()
        }.ifEmpty { error("server returned no ICE servers") }

    // ------------------------------------------------------------------ calls

    /**
     * Creates the call on the server, which rings [to]'s phone. Safe to repeat with the same
     * [callId] (a retry after a lost reply doesn't ring twice).
     */
    suspend fun createCall(callId: String, to: String, offerSdp: String): RingResult {
        val body = JSONObject()
            .put("callId", callId)
            .put("to", to)
            .put("offer", JSONObject().put("sdp", offerSdp))
        val json = call("POST", "/v1/calls", body)
        return when (json.str("ring")) {
            "sent" -> RingResult.Sent
            "unreachable" -> RingResult.Unreachable
            else -> RingResult.Failed(json.str("reason") ?: "unknown")
        }
    }

    /** The call as the server has it, or null if it no longer exists. */
    suspend fun getCall(callId: String): CallView? = try {
        call("GET", "/v1/calls/$callId").optJSONObject("call")?.let(CallView::parse)
    } catch (e: ServerError) {
        if (e.status == 404) null else throw e
    }

    /** accept, decline, busy, cancel, missed, end, offer, answer or candidates (see server/README.md). */
    suspend fun callAction(callId: String, body: JSONObject): JSONObject = call("POST", "/v1/calls/$callId", body)

    /** Opens the stream of updates for a call, or returns null when not signed in. */
    fun openCallSocket(callId: String, afterSeq: Long, listener: WebSocketListener): WebSocket? {
        val auth = token() ?: return null
        val request = Request.Builder()
            .url("$base/v1/calls/$callId/ws?after=$afterSeq")
            .header("Authorization", "Bearer $auth")
            .build()
        return sockets.newWebSocket(request, listener)
    }

    /** After a network switch: old connections may be dead without knowing it yet. */
    fun dropConnections() {
        http.connectionPool.evictAll()
    }

    // ------------------------------------------------------------------ plumbing

    private suspend fun call(method: String, path: String, body: JSONObject? = null, auth: Boolean = true): JSONObject {
        if (!base.startsWith("https://")) throw IOException("The server address isn't set in this build")
        val used = if (auth) token() ?: throw ServerError(401, "not_signed_in", null) else null
        val (status, json) = execute(method, path, body, used)
        if (status == 401 && used != null && renew(used)) {
            val again = token() ?: throw ServerError(401, "not_signed_in", null)
            return checked(execute(method, path, body, again))
        }
        return checked(status to json)
    }

    private fun checked(result: Pair<Int, JSONObject?>): JSONObject {
        val (status, json) = result
        if (status in 200..299 && json != null) return json
        throw ServerError(status, json?.str("error") ?: "http_$status", json)
    }

    private suspend fun execute(method: String, path: String, body: JSONObject?, auth: String?): Pair<Int, JSONObject?> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(base + path)
                .header("Accept", "application/json")
                .apply { if (auth != null) header("Authorization", "Bearer $auth") }
                .method(method, body?.toString()?.toRequestBody(JSON))
                .build()
            http.newCall(request).await().use { response ->
                val text = response.body.string()
                response.code to runCatching { JSONObject(text) }.getOrNull()
            }
        }

    /** Runs the request without blocking a thread, and cancels it if the coroutine is cancelled. */
    private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
        enqueue(object : Callback {
            override fun onResponse(call: Call, response: Response) {
                continuation.resume(response) { _, value, _ -> value.close() }
            }

            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(e)
            }
        })
        continuation.invokeOnCancellation { runCatching { cancel() } }
    }

    private companion object {
        const val TAG = "AudioRouter"
        val USER_AGENT = "AudioRouter/${BuildConfig.VERSION_NAME} (Android)"
        val JSON = "application/json; charset=utf-8".toMediaType()
        const val ICE_CACHE_MS = 60 * 60 * 1000L
        const val NO_RELAY_CACHE_MS = 2 * 60 * 1000L
        val FALLBACK_ICE = listOf("stun:stun.cloudflare.com:3478", "stun:stun.l.google.com:19302")
    }
}

/** A string field, or null when it's missing or JSON null (Android's optString would say "null"). */
internal fun JSONObject.str(name: String): String? = if (isNull(name)) null else optString(name)
