package com.audiorouter.lab

import android.util.Log
import com.audiorouter.audio.AudioEndpoint
import com.audiorouter.audio.RouteMethod
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class LabPhase { IDLE, STARTING, RUNNING, STOPPING }

enum class LinkState { NOT_NEEDED, CONNECTING, ACTIVE, NOT_CONNECTED }

/** What the routing test is doing, and where the phone really sent the audio. */
data class LabStatus(
    val phase: LabPhase = LabPhase.IDLE,
    val method: RouteMethod? = null,
    val requestedInput: AudioEndpoint? = null,
    val requestedOutput: AudioEndpoint? = null,
    val actualInput: AudioEndpoint? = null,
    val actualOutput: AudioEndpoint? = null,
    val linkState: LinkState = LinkState.NOT_NEEDED,
    val linkDevice: String = "",
    val level: Float = 0f,
    val error: String? = null,
)

/** Process-wide state shared by the test service (writer) and the screen (reader). */
object LabState {
    private const val TAG = "AudioRouter"
    private const val MAX_LINES = 300
    private val timeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

    private val _status = MutableStateFlow(LabStatus())
    val status: StateFlow<LabStatus> = _status.asStateFlow()

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    fun update(transform: (LabStatus) -> LabStatus) = _status.update(transform)

    fun log(message: String) {
        Log.i(TAG, message)
        val line = "${LocalTime.now().format(timeFormat)}  $message"
        _lines.update { (it + line).takeLast(MAX_LINES) }
    }

    fun clearLog() {
        _lines.value = emptyList()
    }
}
