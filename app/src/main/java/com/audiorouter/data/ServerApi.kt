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
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.Buffer
import okio.BufferedSink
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
    data class Registration(val uid: String, val secret: String, val name: String, val code: String?)

    data class Me(val name: String, val code: String?)

    data class Health(val version: Int, val push: Boolean, val turn: Boolean)

    data class PeopleList(val people: List<Person>, val code: String?)

    data class Sent(val seq: Long, val ts: Long, val pushed: Boolean)

    /** One waiting message or receipt from your inbox; [body] is sealed end to end. */
    data class InboxMessage(val seq: Long, val id: String, val from: String, val kind: String, val body: String, val blob: String?, val ts: Long)

    data class InboxPage(val messages: List<InboxMessage>, val more: Boolean)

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

    // Files take longer on a slow mobile connection.
    private val files: OkHttpClient = http.newBuilder()
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    @Volatile private var cachedIce: List<PeerConnection.IceServer>? = null
    @Volatile private var cachedIceUntil = 0L

    // ------------------------------------------------------------------ you

    /** What the server can do (GET /, no sign-in). [Health.version] 3+ has contacts, messages and rooms. */
    suspend fun health(): Health {
        val json = call("GET", "/", auth = false)
        return Health(json.optInt("version", 2), json.optBoolean("push"), json.optBoolean("turn"))
    }

    suspend fun register(name: String, pushToken: String?, key: String?): Registration {
        val body = JSONObject().put("name", name)
        if (pushToken != null) body.put("pushToken", pushToken)
        if (key != null) body.put("key", key)
        val json = call("POST", "/v1/register", body, auth = false)
        return Registration(json.getString("uid"), json.getString("secret"), json.getString("name"), json.str("code"))
    }

    /**
     * Updates your name, push token, public key and/or status (null = unchanged; status "" clears it).
     * Returns your name and friend code as the server has them.
     */
    suspend fun updateMe(name: String?, pushToken: String?, key: String? = null, status: String? = null): Me {
        val body = JSONObject()
        if (name != null) body.put("name", name)
        if (pushToken != null) body.put("pushToken", pushToken)
        if (key != null) body.put("key", key)
        if (status != null) body.put("status", status)
        val json = call("POST", "/v1/me", body)
        return Me(json.getString("name"), json.str("code"))
    }

    /** A new friend code; the old one stops working. */
    suspend fun newCode(): String = call("POST", "/v1/me/code", JSONObject()).getString("code")

    /** Your contacts, sorted by name, and your friend code. */
    suspend fun people(): PeopleList {
        val json = call("GET", "/v1/people")
        val list = json.getJSONArray("people")
        val people = (0 until list.length()).mapNotNull { i -> list.optJSONObject(i)?.let(::parsePerson) }
        return PeopleList(people, json.str("code"))
    }

    /** Adds the owner of [code] (and you to them). Returns them, and false if you already were contacts. */
    suspend fun addContact(code: String): Pair<Person, Boolean> {
        val json = call("POST", "/v1/contacts", JSONObject().put("code", code))
        val person = parsePerson(json.getJSONObject("person")) ?: throw ServerError(500, "bad_reply", json)
        return person to json.optBoolean("added", true)
    }

    suspend fun removeContact(uid: String) {
        call("POST", "/v1/contacts/remove", JSONObject().put("uid", uid))
    }

    private fun parsePerson(entry: JSONObject): Person? = Person(
        uid = entry.str("uid") ?: return null,
        name = entry.str("name") ?: return null,
        lastSeenMs = entry.optLong("seenAt", 0L).takeIf { it > 0 },
        key = entry.str("key"),
        status = entry.str("status"),
        statusAt = entry.optLong("statusAt", 0L).takeIf { it > 0 },
    )

    // ------------------------------------------------------------------ messages and files

    /** Stores a sealed message (or receipt) in [to]'s inbox and wakes their phone. Safe to repeat with the same [id]. */
    suspend fun sendMessage(to: String, id: String, kind: String, body: String, blob: String?): Sent {
        val json = JSONObject().put("to", to).put("id", id).put("kind", kind).put("body", body)
        if (blob != null) json.put("blob", blob)
        val reply = call("POST", "/v1/messages", json)
        return Sent(reply.optLong("seq"), reply.optLong("ts"), reply.optBoolean("pushed"))
    }

    /** The oldest messages waiting for this phone (at most 100). */
    suspend fun inbox(): InboxPage {
        val json = call("GET", "/v1/inbox")
        val list = json.getJSONArray("messages")
        val messages = (0 until list.length()).mapNotNull { i ->
            val m = list.optJSONObject(i) ?: return@mapNotNull null
            InboxMessage(
                seq = m.optLong("seq"),
                id = m.str("id") ?: return@mapNotNull null,
                from = m.str("from") ?: return@mapNotNull null,
                kind = m.str("kind") ?: return@mapNotNull null,
                body = m.str("body") ?: return@mapNotNull null,
                blob = m.str("blob"),
                ts = m.optLong("ts"),
            )
        }
        return InboxPage(messages, json.optBoolean("more"))
    }

    /**
     * Deletes saved messages from the inbox: all up to [upTo], those with [ids], and the files
     * [blobs]. True if other messages are still waiting there (servers before version 4 don't say).
     */
    suspend fun ackInbox(upTo: Long?, ids: List<String>, blobs: List<String>): Boolean {
        val body = JSONObject()
        if (upTo != null && upTo > 0) body.put("upTo", upTo)
        if (ids.isNotEmpty()) body.put("ids", JSONArray(ids))
        if (blobs.isNotEmpty()) body.put("blobs", JSONArray(blobs))
        return call("POST", "/v1/inbox/ack", body).optBoolean("more")
    }

    /** Uploads a sealed file for [to]. Returns its id. [onProgress] gets the bytes sent so far (any thread). */
    suspend fun uploadBlob(to: String, bytes: ByteArray, onProgress: ((Int) -> Unit)? = null): String {
        val body = if (onProgress == null) bytes.toRequestBody(OCTETS) else CountedBody(bytes, onProgress)
        val json = callRaw("POST", "/v1/blobs?to=$to", body).let(::checkedJson)
        return json.getString("id")
    }

    /** A sealed file sent to you, or null if the server no longer has it. [onProgress] gets the bytes here so far. */
    suspend fun downloadBlob(id: String, onProgress: ((Int) -> Unit)? = null): ByteArray? {
        val (status, bytes) = callRaw("GET", "/v1/blobs/$id", null, onProgress)
        if (status == 404) return null
        if (status !in 200..299) throw ServerError(status, runCatching { JSONObject(String(bytes)).str("error") }.getOrNull() ?: "http_$status", null)
        return bytes
    }

    // ------------------------------------------------------------------ group calls and rides

    suspend fun createRoom(roomId: String, kind: String, name: String?, invite: List<String>): RoomView {
        val body = JSONObject().put("roomId", roomId).put("kind", kind).put("invite", JSONArray(invite))
        if (!name.isNullOrBlank()) body.put("name", name)
        return RoomView.parse(call("POST", "/v1/rooms", body).getJSONObject("room"))
    }

    /** The room, or null if it's over or you aren't in it. */
    suspend fun getRoom(roomId: String): RoomView? = try {
        RoomView.parse(call("GET", "/v1/rooms/$roomId").getJSONObject("room"))
    } catch (e: ServerError) {
        if (e.status == 404 || e.status == 403) null else throw e
    }

    suspend fun inviteToRoom(roomId: String, uids: List<String>): RoomView =
        RoomView.parse(call("POST", "/v1/rooms/$roomId", JSONObject().put("type", "invite").put("invite", JSONArray(uids))).getJSONObject("room"))

    fun openRoomSocket(roomId: String, listener: WebSocketListener): WebSocket? {
        val auth = token() ?: return null
        val request = Request.Builder()
            .url("$base/v1/rooms/$roomId/ws")
            .header("Authorization", "Bearer $auth")
            .build()
        return sockets.newWebSocket(request, listener)
    }

    // ------------------------------------------------------------------ rides shared live

    /** Lets [to] follow a ride of yours. Safe to repeat with the same [liveId]; that adds people. */
    suspend fun createLive(liveId: String, to: List<String>): LiveView =
        LiveView.parse(call("POST", "/v1/live", JSONObject().put("liveId", liveId).put("to", JSONArray(to))).getJSONObject("live"))

    suspend fun addToLive(liveId: String, to: List<String>): LiveView =
        LiveView.parse(call("POST", "/v1/live/$liveId", JSONObject().put("type", "add").put("to", JSONArray(to))).getJSONObject("live"))

    suspend fun removeFromLive(liveId: String, uid: String): LiveView =
        LiveView.parse(call("POST", "/v1/live/$liveId", JSONObject().put("type", "remove").put("uid", uid)).getJSONObject("live"))

    /** The ride is over: the server forgets it at once. (Fine if it already has.) */
    suspend fun endLive(liveId: String) {
        try {
            call("POST", "/v1/live/$liveId", JSONObject().put("type", "end"))
        } catch (e: ServerError) {
            if (e.status != 404) throw e
        }
    }

    /** A live ride's messages, for its rider and followers. [from]: the first piece of its line that's wanted. */
    fun openLiveSocket(liveId: String, from: Int, listener: WebSocketListener): WebSocket? {
        val auth = token() ?: return null
        val request = Request.Builder()
            .url("$base/v1/live/$liveId/ws?from=$from")
            .header("Authorization", "Bearer $auth")
            .build()
        return sockets.newWebSocket(request, listener)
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

    /** Like [call] but with raw bytes in and out (files). */
    private suspend fun callRaw(
        method: String,
        path: String,
        body: RequestBody?,
        onProgress: ((Int) -> Unit)? = null,
    ): Pair<Int, ByteArray> {
        if (!base.startsWith("https://")) throw IOException("The server address isn't set in this build")
        val used = token() ?: throw ServerError(401, "not_signed_in", null)
        val first = executeRaw(method, path, body, used, onProgress)
        if (first.first == 401 && renew(used)) {
            val again = token() ?: throw ServerError(401, "not_signed_in", null)
            return executeRaw(method, path, body, again, onProgress)
        }
        return first
    }

    private fun checkedJson(result: Pair<Int, ByteArray>): JSONObject =
        checked(result.first to runCatching { JSONObject(String(result.second)) }.getOrNull())

    private suspend fun executeRaw(
        method: String,
        path: String,
        body: RequestBody?,
        auth: String,
        onProgress: ((Int) -> Unit)?,
    ): Pair<Int, ByteArray> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(base + path)
                .header("Authorization", "Bearer $auth")
                .method(method, body)
                .build()
            files.newCall(request).await().use { response -> response.code to read(response.body, onProgress) }
        }

    private fun read(body: ResponseBody, onProgress: ((Int) -> Unit)?): ByteArray {
        if (onProgress == null) return body.bytes()
        val all = Buffer()
        val source = body.source()
        while (source.read(all, STEP) != -1L) onProgress(all.size.toInt())
        return all.readByteArray()
    }

    /** Sends [bytes] a little at a time and says how far it is. */
    private class CountedBody(private val bytes: ByteArray, private val onProgress: (Int) -> Unit) : RequestBody() {
        override fun contentType() = OCTETS

        override fun contentLength() = bytes.size.toLong()

        override fun writeTo(sink: BufferedSink) {
            var sent = 0
            while (sent < bytes.size) {
                val n = minOf(STEP.toInt(), bytes.size - sent)
                sink.write(bytes, sent, n)
                sent += n
                onProgress(sent)
            }
        }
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
        val OCTETS = "application/octet-stream".toMediaType()
        const val STEP = 32 * 1024L
        const val ICE_CACHE_MS = 60 * 60 * 1000L
        const val NO_RELAY_CACHE_MS = 2 * 60 * 1000L
        val FALLBACK_ICE = listOf("stun:stun.cloudflare.com:3478", "stun:stun.l.google.com:19302")
    }
}

/** A string field, or null when it's missing or JSON null (Android's optString would say "null"). */
internal fun JSONObject.str(name: String): String? = if (isNull(name)) null else optString(name)
