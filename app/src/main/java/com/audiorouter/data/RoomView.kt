package com.audiorouter.data

import org.json.JSONObject

/** A group call or group ride as the server sees it. */
data class RoomView(
    val roomId: String,
    /** "call" or "ride". */
    val kind: String,
    val name: String?,
    val createdBy: String,
    val createdAt: Long,
    val members: List<RoomMember>,
) {
    val isRide: Boolean get() = kind == KIND_RIDE

    companion object {
        const val KIND_CALL = "call"
        const val KIND_RIDE = "ride"

        fun parse(json: JSONObject): RoomView {
            val list = json.optJSONArray("members")
            val members = (0 until (list?.length() ?: 0)).mapNotNull { i ->
                val m = list!!.optJSONObject(i) ?: return@mapNotNull null
                RoomMember(m.str("uid") ?: return@mapNotNull null, m.str("name").orEmpty(), m.optBoolean("joined"))
            }
            return RoomView(
                roomId = json.getString("roomId"),
                kind = json.str("kind") ?: KIND_CALL,
                name = json.str("name"),
                createdBy = json.str("createdBy").orEmpty(),
                createdAt = json.optLong("createdAt"),
                members = members,
            )
        }
    }
}

data class RoomMember(val uid: String, val name: String, val joined: Boolean)
