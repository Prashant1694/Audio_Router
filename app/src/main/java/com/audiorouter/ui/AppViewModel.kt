package com.audiorouter.ui

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.audiorouter.Graph
import com.audiorouter.audio.AudioEndpoint
import com.audiorouter.audio.AudioEndpointCatalog
import com.audiorouter.audio.DeviceKind
import com.audiorouter.audio.callOutputs
import com.audiorouter.audio.fx.SoundParams
import com.audiorouter.call.CallState
import com.audiorouter.data.PeopleState
import com.audiorouter.data.Person
import com.audiorouter.data.ServerError
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What the main screens show: you, the people you can call, the current call, settings. */
class AppViewModel(application: Application) : AndroidViewModel(application) {
    /** This build has both the Firebase file (ringing) and the server address. */
    val callingReady: Boolean = Graph.callingReady
    val pushReady: Boolean = Graph.pushReady
    val serverReady: Boolean = Graph.serverReady

    val name: StateFlow<String?> = Graph.account.name
    /** Signed up with the server and has a name. */
    val signedIn: StateFlow<Boolean> = Graph.account.signedIn
    /** Why this phone can't be rung, or null. */
    val pushProblem: StateFlow<String?> = Graph.account.pushProblem
    val call: StateFlow<CallState?> = Graph.calls.state
    val sound: StateFlow<SoundParams> = Graph.sound.params
    val micKind: StateFlow<DeviceKind> = Graph.routePrefs.micKind
    val soundKind: StateFlow<DeviceKind> = Graph.routePrefs.soundKind
    val callLog: StateFlow<List<String>> = Graph.calls.logLines

    private val _people = MutableStateFlow<PeopleState>(PeopleState.Loading)
    val people: StateFlow<PeopleState> = _people.asStateFlow()
    private var peopleJob: Job? = null
    private var peopleLoadedAt = 0L

    private val catalog = AudioEndpointCatalog(application)

    /** The mic and the output a call would use right now. */
    val preview: StateFlow<Pair<AudioEndpoint?, AudioEndpoint?>> =
        combine(catalog.inputs, catalog.outputs, micKind, soundKind) { inputs, outputs, _, _ ->
            Graph.routePrefs.pickMic(inputs) to Graph.routePrefs.pickSound(outputs.callOutputs())
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null to null)

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** Someone to call back (from a missed-call notification), waiting for you to confirm. */
    private val _pendingCall = MutableStateFlow<Person?>(null)
    val pendingCall: StateFlow<Person?> = _pendingCall.asStateFlow()

    init {
        catalog.start()
        // Load the people list once signed in (right away if already).
        viewModelScope.launch {
            signedIn.collect { if (it) refreshPeople() }
        }
    }

    fun refreshDevices() = catalog.refresh()

    /** Reloads the people list, unless it was loaded less than [maxAgeMs] ago (0: always). */
    fun refreshPeople(maxAgeMs: Long = 0) {
        if (!callingReady || !signedIn.value || peopleJob?.isActive == true) return
        if (maxAgeMs > 0 && peopleLoadedAt != 0L && SystemClock.elapsedRealtime() - peopleLoadedAt < maxAgeMs) return
        peopleJob = viewModelScope.launch {
            val before = _people.value
            if (before !is PeopleState.Ready) _people.value = PeopleState.Loading
            try {
                _people.value = PeopleState.Ready(Graph.server.people())
                peopleLoadedAt = SystemClock.elapsedRealtime()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = when (e) {
                    is IOException -> "No connection to the server."
                    is ServerError -> "The server said ${e.code} (HTTP ${e.status})."
                    else -> e.message ?: "Something went wrong."
                }
                _people.value = if (before is PeopleState.Ready) before.copy(problem = message) else PeopleState.Failed(message)
            }
        }
    }

    fun signIn(name: String) = runBusy { Graph.account.signIn(name) }

    fun rename(name: String) = runBusy { Graph.account.rename(name) }

    /** Starts a call. Returns null on success, else why it couldn't start. */
    fun call(person: Person): String? = Graph.calls.startOutgoing(person)

    fun requestCall(person: Person) {
        _pendingCall.value = person
    }

    fun clearPendingCall() {
        _pendingCall.value = null
    }

    fun clearError() {
        _error.value = null
    }

    fun setMicKind(kind: DeviceKind) = Graph.routePrefs.setMicKind(kind)

    fun setSoundKind(kind: DeviceKind) = Graph.routePrefs.setSoundKind(kind)

    fun changeSound(transform: (SoundParams) -> SoundParams) = Graph.sound.update(transform)

    fun resetSound() = Graph.sound.reset()

    fun clearCallLog() = Graph.calls.clearLog()

    private fun runBusy(block: suspend () -> Unit) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            _error.value = null
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = e.message ?: "Something went wrong"
            } finally {
                _busy.value = false
            }
        }
    }

    override fun onCleared() {
        catalog.stop()
    }
}
