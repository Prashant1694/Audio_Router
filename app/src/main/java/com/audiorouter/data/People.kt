package com.audiorouter.data

/** Someone who uses the app. [lastSeenMs]: when their app last checked in with the server. */
data class Person(val uid: String, val name: String, val lastSeenMs: Long?)

sealed interface PeopleState {
    data object Loading : PeopleState

    /** [problem]: the last refresh failed (the list shown is from before). */
    data class Ready(val people: List<Person>, val problem: String? = null) : PeopleState

    data class Failed(val message: String) : PeopleState
}
