package com.audiorouter.data

/**
 * One of your contacts. [lastSeenMs]: when their app last checked in with the server.
 * [key]: their public key for end-to-end encrypted messages (null: their app is too old to chat).
 * [status]: "riding" while they are on the bike (and share it), else null.
 */
data class Person(
    val uid: String,
    val name: String,
    val lastSeenMs: Long?,
    val key: String? = null,
    val status: String? = null,
    val statusAt: Long? = null,
) {
    val riding: Boolean get() = status == STATUS_RIDING

    companion object {
        const val STATUS_RIDING = "riding"
    }
}

sealed interface PeopleState {
    data object Loading : PeopleState

    /** [problem]: the last refresh failed (the list shown is from before). */
    data class Ready(val people: List<Person>, val problem: String? = null) : PeopleState

    data class Failed(val message: String) : PeopleState
}
