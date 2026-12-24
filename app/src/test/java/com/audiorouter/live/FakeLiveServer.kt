package com.audiorouter.live

import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject

/** The server's part of one live ride (server/worker/src/live.js), as far as the app sees it. */
internal class FakeLiveServer(private val rider: String = "asha") {
    /** What's kept: sealed pieces of the line, in order. */
    val pieces = ArrayList<String>()
    /** Everything that ever came in, as text. */
    val received = ArrayList<String>()
    var over = false
        private set
    private val invited = linkedMapOf("vikram" to "Vikram", "meera" to "Meera")
    private val sockets = LinkedHashMap<String, Socket>()
    private var lastPos: String? = null
    /** No connection gets through. */
    var down = false
    /** The "ok" for pieces gets lost. */
    var silentAboutPieces = false

    fun count(type: String) = received.count { JSONObject(it).optString("t") == type }

    fun isConnected(uid: String) = uid in sockets

    /** [uid]'s phone connects. */
    fun connect(uid: String, from: Int, listener: WebSocketListener): WebSocket {
        val socket = Socket(uid, listener)
        when {
            down -> socket.fail(null)
            over -> socket.fail(404)
            uid != rider && uid !in invited -> socket.fail(403)
            else -> {
                sockets.put(uid, socket)?.drop(4000)
                listener.onOpen(socket, response(101))
                if (uid == rider) {
                    socket.tell(JSONObject().put("t", "hi").put("next", pieces.size).put("live", view()))
                    toFollowers(JSONObject().put("t", "rider").put("online", true))
                } else {
                    socket.tell(JSONObject().put("t", "hi").put("online", rider in sockets))
                    for (n in from until pieces.size) socket.tell(JSONObject().put("t", "track").put("n", n).put("d", pieces[n]))
                    lastPos?.let { socket.tell(JSONObject().put("t", "pos").put("d", it)) }
                    socket.tell(JSONObject().put("t", "ready"))
                    tellRider()
                }
            }
        }
        return socket
    }

    /** The connection of [uid] breaks. */
    fun cut(uid: String) {
        val socket = sockets.remove(uid) ?: return
        socket.fail(null)
        gone(uid)
    }

    fun remove(uid: String) {
        invited.remove(uid)
        sockets.remove(uid)?.let {
            it.tell(JSONObject().put("t", "ended"))
            it.drop(1000)
        }
        tellRider()
    }

    fun end() {
        over = true
        pieces.clear()
        lastPos = null
        val all = sockets.values.toList()
        sockets.clear()
        for (socket in all) {
            socket.tell(JSONObject().put("t", "ended"))
            socket.drop(1000)
        }
    }

    private fun gone(uid: String) {
        if (uid == rider) toFollowers(JSONObject().put("t", "rider").put("online", false)) else tellRider()
    }

    private fun onText(uid: String, text: String) {
        if (text == "ping") {
            sockets[uid]?.say("pong")
            return
        }
        received += text
        val json = JSONObject(text)
        if (uid != rider) return
        when (json.optString("t")) {
            "pos" -> {
                lastPos = json.getString("d")
                toFollowers(json)
            }
            "track" -> {
                val n = json.getInt("n")
                if (n > pieces.size) {
                    sockets[rider]?.tell(JSONObject().put("t", "next").put("n", pieces.size))
                    return
                }
                if (n == pieces.size) {
                    pieces += json.getString("d")
                    toFollowers(json)
                }
                if (!silentAboutPieces) sockets[rider]?.tell(JSONObject().put("t", "ok").put("n", n))
            }
        }
    }

    private fun view(): JSONObject {
        val followers = JSONArray()
        invited.forEach { (uid, name) -> followers.put(JSONObject().put("uid", uid).put("name", name).put("watching", uid in sockets)) }
        return JSONObject().put("liveId", LIVE).put("rider", JSONObject().put("uid", rider).put("name", "Asha")).put("startedAt", 1L).put("followers", followers)
    }

    private fun tellRider() {
        sockets[rider]?.tell(JSONObject().put("t", "live").put("live", view()))
    }

    private fun toFollowers(json: JSONObject) {
        sockets.filterKeys { it != rider }.values.toList().forEach { it.tell(json) }
    }

    private inner class Socket(private val uid: String, private val listener: WebSocketListener) : WebSocket {
        private var open = true

        fun tell(json: JSONObject) = say(json.toString())

        fun say(text: String) {
            if (open) listener.onMessage(this, text)
        }

        fun drop(code: Int) {
            if (!open) return
            open = false
            listener.onClosing(this, code, "")
            listener.onClosed(this, code, "")
        }

        fun fail(status: Int?) {
            open = false
            listener.onFailure(this, java.io.IOException("test"), status?.let(::response))
        }

        override fun send(text: String): Boolean {
            if (!open) return false
            onText(uid, text)
            return true
        }

        override fun close(code: Int, reason: String?): Boolean {
            if (!open) return false
            open = false
            if (sockets[uid] === this) {
                sockets.remove(uid)
                gone(uid)
            }
            return true
        }

        override fun cancel() {
            close(1000, null)
        }

        override fun request(): Request = REQUEST
        override fun queueSize(): Long = 0
        override fun send(bytes: ByteString): Boolean = false
    }

    companion object {
        const val LIVE = "aLiveRideForTests_1"
        private val REQUEST = Request.Builder().url("https://example.com/").build()

        private fun response(code: Int) = Response.Builder().request(REQUEST).protocol(Protocol.HTTP_1_1).code(code).message("test").build()
    }
}
