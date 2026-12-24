package com.audiorouter.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.audiorouter.Graph
import com.audiorouter.audio.AudioEndpoint
import com.audiorouter.audio.AudioEndpointCatalog
import com.audiorouter.audio.DeviceKind
import com.audiorouter.audio.callOutputs
import com.audiorouter.audio.fx.SoundParams
import com.audiorouter.audio.fx.SoundProfile
import com.audiorouter.call.CallState
import com.audiorouter.chat.ChatSummary
import com.audiorouter.chat.Chats
import com.audiorouter.data.Person
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What the main screens show: you, your contacts and chats, the current call, settings. */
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
    /** Your friend code, once the server has given one. */
    val friendCode: StateFlow<String?> = Graph.account.code
    val call: StateFlow<CallState?> = Graph.calls.state
    val sound: StateFlow<SoundParams> = Graph.sound.params
    val micKind: StateFlow<DeviceKind> = Graph.routePrefs.micKind
    val soundKind: StateFlow<DeviceKind> = Graph.routePrefs.soundKind
    val callLog: StateFlow<List<String>> = Graph.calls.logLines

    /** Contacts with their latest message (null until loaded from this phone). */
    val chats: StateFlow<List<ChatSummary>?> = Graph.chats.summaries
    val chatSync: StateFlow<Chats.Sync> = Graph.chats.sync
    val readReceipts: StateFlow<Boolean> = Graph.chats.readReceipts

    private val catalog = AudioEndpointCatalog(application)

    /** Mics and outputs connected right now. */
    val inputs: StateFlow<List<AudioEndpoint>> = catalog.inputs
    val outputs: StateFlow<List<AudioEndpoint>> = catalog.outputs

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

    /** A screen to show, asked for from outside (a notification, a friend-code link). */
    private val _route = MutableStateFlow<String?>(null)
    val route: StateFlow<String?> = _route.asStateFlow()

    init {
        catalog.start()
        viewModelScope.launch {
            signedIn.collect { if (it) Graph.chats.start() }
        }
    }

    fun refreshDevices() = catalog.refresh()

    /** Reloads contacts from the server. */
    fun refreshPeople() = Graph.chats.refreshContacts()

    fun signIn(name: String) = runBusy { Graph.account.signIn(name) }

    fun rename(name: String) = runBusy { Graph.account.rename(name) }

    /** Takes over the account shown as a QR code on your old phone. */
    fun importTransfer(text: String) = runBusy {
        Graph.account.importTransfer(text)
        Graph.chats.start(force = true)
    }

    /** Starts a call. Returns null on success, else why it couldn't start. */
    fun call(person: Person): String? = Graph.calls.startOutgoing(person)

    fun requestCall(person: Person) {
        _pendingCall.value = person
    }

    fun clearPendingCall() {
        _pendingCall.value = null
    }

    fun openRoute(route: String) {
        _route.value = route
    }

    fun consumeRoute() {
        _route.value = null
    }

    private val _rideStart = MutableStateFlow(false)
    /** The "Start ride" shortcut was used: the Ride tab starts ride mode once it shows. */
    val rideStart: StateFlow<Boolean> = _rideStart.asStateFlow()

    fun requestRideStart() {
        _rideStart.value = true
    }

    /** True once per request. */
    fun takeRideStart(): Boolean {
        if (!_rideStart.value) return false
        _rideStart.value = false
        return true
    }

    /** The chat with [peer] was asked for from outside. [record]: to leave them a voice message. */
    data class ChatRequest(val peer: String, val record: Boolean)

    private val _chatRequest = MutableStateFlow<ChatRequest?>(null)
    /** For the chat itself, which may be open already: show the newest message, start recording. */
    val chatRequest: StateFlow<ChatRequest?> = _chatRequest.asStateFlow()

    /** Shows the chat with [peer]: from a notification, or ([record]) after a call they didn't answer. */
    fun openChat(peer: String, record: Boolean) {
        _chatRequest.value = ChatRequest(peer, record)
        openRoute(Routes.chat(peer))
    }

    fun chatRequestDone() {
        _chatRequest.value = null
    }

    fun clearError() {
        _error.value = null
    }

    fun setMicKind(kind: DeviceKind) = Graph.routePrefs.setMicKind(kind)

    fun setSoundKind(kind: DeviceKind) = Graph.routePrefs.setSoundKind(kind)

    /** Which sound set calls use now (riding while ride mode or a group ride is on). */
    val soundProfile: StateFlow<SoundProfile> = Graph.sound.profile

    fun soundOf(which: SoundProfile): StateFlow<SoundParams> = Graph.sound.paramsOf(which)

    fun changeSound(which: SoundProfile, transform: (SoundParams) -> SoundParams) = Graph.sound.update(which, transform)

    fun resetSound(which: SoundProfile) = Graph.sound.reset(which)

    fun clearCallLog() = Graph.calls.clearLog()

    fun setReadReceipts(on: Boolean) = Graph.chats.setReadReceipts(on)

    /** Calls use less mobile data (from the next call). */
    fun setLowData(on: Boolean) = Graph.sound.update { it.copy(lowData = on) }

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
