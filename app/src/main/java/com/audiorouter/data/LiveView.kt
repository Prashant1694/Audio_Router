package com.audiorouter.data

import org.json.JSONObject

/** Someone who may follow a ride. [watching]: they're looking at it right now. */
data class LiveFollower(val uid: String, val name: String, val watching: Boolean)

/** A ride shared live, as the server sees it: who rides and who may follow, but not where. */
data class LiveView(
    val liveId: String,
    val rider: String,
    val riderName: String,
    val startedAt: Long,
    /** Only the rider is told. */
    val followers: List<LiveFollower>,
) {
    companion object {
        fun parse(json: JSONObject): LiveView {
            val rider = json.optJSONObject("rider")
            val list = json.optJSONArray("followers")
            return LiveView(
                liveId = json.getString("liveId"),
                rider = rider?.str("uid").orEmpty(),
                riderName = rider?.str("name").orEmpty(),
                startedAt = json.optLong("startedAt"),
                followers = (0 until (list?.length() ?: 0)).mapNotNull { i ->
                    val f = list!!.optJSONObject(i) ?: return@mapNotNull null
                    LiveFollower(f.str("uid") ?: return@mapNotNull null, f.str("name").orEmpty(), f.optBoolean("watching"))
                },
            )
        }
    }
}
