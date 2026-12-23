package com.audiorouter.call

import android.os.Handler
import android.os.Looper
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.PeerConnection

/**
 * A small side channel inside the call (a WebRTC data channel, end-to-end encrypted like the
 * audio): mute, riding and recording consent. Both phones open it with the same fixed id, so it
 * needs no extra signalling; a phone with an older app simply never answers "hi", and the
 * features that need it stay off.
 *
 * Messages are JSON: {"t":"hi","v":1,"muted":false,"riding":true}, {"t":"mute","on":true},
 * {"t":"riding","on":true}, {"t":"rec","a":"ask"|"yes"|"no"|"on"|"stop"}; in group calls and
 * rides {"t":"bye"} (leaving on purpose), and in group rides
 * {"t":"pos","lat":..,"lng":..,"acc":..,"spd":..,"brg":..,"at":ms} or {"t":"pos","off":true}.
 */
class CallControl(pc: PeerConnection, private val onMessage: (JSONObject) -> Unit, private val onOpen: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val channel: DataChannel? = pc.createDataChannel(
        LABEL,
        DataChannel.Init().apply {
            negotiated = true
            id = CHANNEL_ID
            ordered = true
        },
    )

    @Volatile private var closed = false

    val isOpen: Boolean get() = !closed && runCatching { channel?.state() == DataChannel.State.OPEN }.getOrDefault(false)

    init {
        channel?.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) = Unit

            override fun onStateChange() {
                // WebRTC's thread: the channel may be disposed meanwhile (the call ending), so ask carefully.
                if (closed) return
                val open = runCatching { channel.state() == DataChannel.State.OPEN }.getOrDefault(false)
                if (open) main.post { if (!closed) onOpen() }
            }

            override fun onMessage(buffer: DataChannel.Buffer) {
                if (closed || buffer.binary) return
                // The buffer is only valid during this call: copy it out.
                val data = buffer.data
                val bytes = ByteArray(data.remaining())
                data.get(bytes)
                val json = runCatching { JSONObject(String(bytes, StandardCharsets.UTF_8)) }.getOrNull() ?: return
                main.post { if (!closed) onMessage(json) }
            }
        })
    }

    /** Sends [json] if the channel is open. */
    fun send(json: JSONObject): Boolean {
        val c = channel ?: return false
        if (!isOpen) return false
        val bytes = json.toString().toByteArray(StandardCharsets.UTF_8)
        return runCatching { c.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false)) }.getOrDefault(false)
    }

    /** Stops delivering messages and releases the channel (the connection keeps its own end until it closes). */
    fun close() {
        if (closed) return
        closed = true
        runCatching { channel?.unregisterObserver() }
        runCatching { channel?.dispose() }
    }

    companion object {
        private const val LABEL = "ctl"
        private const val CHANNEL_ID = 0
        const val VERSION = 1

        fun hi(muted: Boolean, riding: Boolean): JSONObject =
            JSONObject().put("t", "hi").put("v", VERSION).put("muted", muted).put("riding", riding)

        fun mute(on: Boolean): JSONObject = JSONObject().put("t", "mute").put("on", on)

        /** Group calls and rides: leaving on purpose (not just a dropped connection). */
        fun bye(): JSONObject = JSONObject().put("t", "bye")

        fun riding(on: Boolean): JSONObject = JSONObject().put("t", "riding").put("on", on)

        fun rec(action: String): JSONObject = JSONObject().put("t", "rec").put("a", action)

        /** Group rides: where you are ([lat] null: you stopped sharing it). */
        fun pos(lat: Double?, lng: Double?, accuracyM: Float?, speedMps: Float?, bearing: Float?, atMs: Long): JSONObject {
            val json = JSONObject().put("t", "pos")
            if (lat == null || lng == null) return json.put("off", true)
            json.put("lat", lat).put("lng", lng).put("at", atMs)
            accuracyM?.let { json.put("acc", it.toDouble()) }
            speedMps?.let { json.put("spd", it.toDouble()) }
            bearing?.let { json.put("brg", it.toDouble()) }
            return json
        }
    }
}
