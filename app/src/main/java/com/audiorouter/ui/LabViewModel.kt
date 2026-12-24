package com.audiorouter.ui

import android.app.Application
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.audiorouter.APP_NAME
import com.audiorouter.audio.AudioEndpoint
import com.audiorouter.audio.AudioEndpointCatalog
import com.audiorouter.audio.RouteMethod
import com.audiorouter.lab.LabAudioService
import com.audiorouter.lab.LabPhase
import com.audiorouter.lab.LabState
import com.audiorouter.lab.LabStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LabSelection(
    val inputKey: String? = null,
    val outputKey: String? = null,
    val method: RouteMethod = RouteMethod.CALL_MODE,
)

class LabViewModel(application: Application) : AndroidViewModel(application) {

    private val catalog = AudioEndpointCatalog(application)

    val inputs: StateFlow<List<AudioEndpoint>> = catalog.inputs
    val outputs: StateFlow<List<AudioEndpoint>> = catalog.outputs
    val status: StateFlow<LabStatus> = LabState.status
    val logLines: StateFlow<List<String>> = LabState.lines

    private val _selection = MutableStateFlow(LabSelection())
    val selection: StateFlow<LabSelection> = _selection.asStateFlow()

    init {
        catalog.start()
        // Keep the selection valid as devices come and go. Defaults: Bluetooth mic, wired output.
        viewModelScope.launch {
            combine(inputs, outputs) { ins, outs -> ins to outs }.collect { (ins, outs) ->
                _selection.update { sel ->
                    sel.copy(
                        inputKey = sel.inputKey?.takeIf { key -> ins.any { it.key == key } }
                            ?: defaultInput(ins)?.key,
                        outputKey = sel.outputKey?.takeIf { key -> outs.any { it.key == key } }
                            ?: defaultOutput(outs)?.key,
                    )
                }
            }
        }
    }

    fun selectInput(key: String) = _selection.update { it.copy(inputKey = key) }

    fun selectOutput(key: String) = _selection.update { it.copy(outputKey = key) }

    fun selectMethod(method: RouteMethod) = _selection.update { it.copy(method = method) }

    fun refreshDevices() = catalog.refresh()

    fun clearLog() = LabState.clearLog()

    fun startTest() {
        val sel = _selection.value
        val inputKey = sel.inputKey ?: return
        val outputKey = sel.outputKey ?: return
        val app = getApplication<Application>()
        LabState.update { it.copy(phase = LabPhase.STARTING, error = null) }
        try {
            ContextCompat.startForegroundService(app, LabAudioService.startIntent(app, inputKey, outputKey, sel.method))
        } catch (e: Exception) {
            LabState.log("Couldn't start the test: ${e.message}")
            LabState.update { it.copy(phase = LabPhase.IDLE, error = e.message) }
        }
    }

    fun stopTest() {
        val app = getApplication<Application>()
        LabState.update { if (it.phase == LabPhase.IDLE) it else it.copy(phase = LabPhase.STOPPING) }
        app.startService(LabAudioService.stopIntent(app))
    }

    /** Plain-text summary to paste into a chat, so results from different phones can be compared. */
    fun buildReport(): String {
        val s = status.value
        return buildString {
            appendLine("$APP_NAME – routing test report")
            appendLine("Phone: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Method: ${(s.method ?: _selection.value.method).title}")
            appendLine("Mic   asked: ${s.requestedInput?.label ?: "-"} | actual: ${s.actualInput?.label ?: "-"}")
            appendLine("Sound asked: ${s.requestedOutput?.label ?: "-"} | actual: ${s.actualOutput?.label ?: "-"}")
            appendLine("Bluetooth call link: ${s.linkState} ${s.linkDevice}".trimEnd())
            s.error?.let { appendLine("Error: $it") }
            appendLine("What I heard: <write it here>")
            appendLine()
            appendLine("Microphones: ${inputs.value.joinToString { it.label }}")
            appendLine("Outputs: ${outputs.value.joinToString { it.label }}")
            appendLine()
            appendLine("Log:")
            logLines.value.forEach { appendLine(it) }
        }
    }

    override fun onCleared() {
        catalog.stop()
    }

    private fun defaultInput(ins: List<AudioEndpoint>): AudioEndpoint? =
        ins.firstOrNull { it.isBluetoothCallAudio } ?: ins.firstOrNull()

    private fun defaultOutput(outs: List<AudioEndpoint>): AudioEndpoint? =
        outs.firstOrNull { it.isWired } ?: outs.firstOrNull { !it.isBluetooth } ?: outs.firstOrNull()
}
