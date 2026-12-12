package com.odeeby.app.ui.adapter

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.odeeby.app.OdeebyApp
import com.odeeby.app.adapter.AdapterCandidate
import com.odeeby.app.adapter.AdapterConnectionManager
import com.odeeby.app.adapter.AndroidBluetoothRadio
import com.odeeby.app.adapter.BluetoothDiscovery
import com.odeeby.app.diagnostics.DiagnosticsRepository
import com.odeeby.app.ui.terminal.TerminalTranscript
import com.odeeby.core.obd.AdapterState
import com.odeeby.core.obd.LinkState
import com.odeeby.core.obd.SelfTestReport
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Screen state for the adapter and self-test screens. */
data class AdapterUiState(
    val adapter: AdapterState = AdapterState(),
    val candidates: List<AdapterCandidate> = emptyList(),
    val scanning: Boolean = false,
    val busy: Boolean = false,
    val problem: String? = null,
    val bluetoothReady: Boolean = false,
    val report: SelfTestReport? = null,
    val selfTestRunning: Boolean = false,
    val selfTestProgress: Pair<Int, Int> = 0 to 0,
)

/**
 * Holds the single adapter connection for a screen.
 *
 * Deliberately thin: all connection logic lives in [AdapterConnectionManager]
 * and all protocol logic in :core:obd, so this class only maps them to UI.
 */
class AdapterViewModel(application: Application) : AndroidViewModel(application) {

    private val discovery = BluetoothDiscovery(AndroidBluetoothRadio(application), viewModelScope)
    private val app = application as OdeebyApp
    private val connections: AdapterConnectionManager = app.connections

    private val _ui = MutableStateFlow(AdapterUiState())
    val ui: StateFlow<AdapterUiState> = _ui.asStateFlow()

    private val transcript = TerminalTranscript()
    val terminal = transcript.state
    private var terminalJob: Job? = null

    init {
        viewModelScope.launch {
            connections.adapter.state.collect { adapterState ->
                val changed = adapterState.sessionId != _ui.value.adapter.sessionId
                if (changed) terminalJob?.cancel()
                transcript.bind(adapterState.sessionId.takeIf { adapterState.link == LinkState.CONNECTED })
                _ui.value = _ui.value.copy(
                    adapter = adapterState,
                    selfTestRunning = adapterState.selfTestRunning,
                    selfTestProgress = if (changed) 0 to 0 else _ui.value.selfTestProgress,
                    report = _ui.value.report.takeUnless { changed },
                )
            }
        }
        viewModelScope.launch {
            discovery.state.collect { result ->
                _ui.value = _ui.value.copy(
                    bluetoothReady = result.ready,
                    candidates = result.candidates,
                    scanning = result.scanning,
                    problem = result.problem,
                )
                val unavailable = !result.ready && result.problem != null
                if (unavailable && (connections.busy.value || connections.adapter.currentSession != null)) disconnect()
            }
        }
        viewModelScope.launch {
            connections.busy.collect { working ->
                _ui.value = _ui.value.copy(busy = working)
            }
        }
    }

    fun refresh() {
        discovery.refresh()
    }

    fun scan() {
        if (discovery.state.value.scanning) {
            stopScan()
        } else if (!connections.busy.value && connections.adapter.currentSession == null) {
            discovery.startBleScan()
        }
    }

    fun leaveAdapter() = discovery.leave()

    private fun stopScan() = discovery.stopBleScan()

    fun connect(candidate: AdapterCandidate) {
        if (connections.busy.value || connections.adapter.currentSession != null) return
        stopScan()
        if (!candidate.vgate || !discovery.refresh() || candidate !in discovery.state.value.candidates) return
        discovery.leave()
        viewModelScope.launch {
            _ui.value = _ui.value.copy(problem = null)
            val ok = connections.connect(candidate.address, candidate.name, candidate.transport)
            // The state collector must be the sole writer of the adapter generation.
            _ui.value = _ui.value.copy(problem = if (ok) null else discovery.state.value.problem)
        }
    }

    fun disconnect() {
        viewModelScope.launch { connections.disconnect() }
    }

    private fun selfTestProgress(done: Int, total: Int) {
        _ui.value = _ui.value.copy(selfTestProgress = done to total)
    }

    fun sendTerminalLine(sessionId: Long?, raw: String) {
        val session = connections.adapter.currentSession ?: return
        if (session.id != sessionId || connections.adapter.state.value.selfTestRunning) return
        val exchange = transcript.begin(session.id, raw) ?: return
        terminalJob = viewModelScope.launch {
            val result = session.sendRaw(exchange.command)
            if (connections.adapter.currentSession === session) transcript.complete(exchange, result)
        }
    }

    fun clearTerminal() {
        terminalJob?.cancel()
        transcript.clear()
    }

    /** State of the last read of the car, for the vehicle screen. */
    val diagnostics: StateFlow<DiagnosticsRepository.Snapshot> get() = app.diagnostics.snapshot

    /** Both calls are children of the visible Vehicle destination, not the process. */
    suspend fun readVehicle() = app.diagnostics.refresh()

    suspend fun pollLive() = app.diagnostics.readLiveValues()

    fun runSelfTest() {
        val session = connections.adapter.currentSession ?: return
        if (_ui.value.selfTestRunning) return
        viewModelScope.launch {
            _ui.value = _ui.value.copy(selfTestRunning = true, selfTestProgress = 0 to 0, report = null, problem = null)
            val report = connections.runSelfTest { done, total, _ -> selfTestProgress(done, total) }
            if (connections.adapter.currentSession !== session) return@launch
            _ui.value = _ui.value.copy(
                selfTestRunning = false,
                report = report,
                problem = if (report == null) connections.adapter.state.value.lastError ?: "Self-test interrupted." else null,
            )
        }
    }

    override fun onCleared() {
        discovery.stopBleScan()
        super.onCleared()
    }

    companion object {
        /** Plain-language checklist shown before the first connection. */
        val FIRST_RUN_STEPS = listOf(
            "Plug the vLinker MC+ into the OBD socket, ignition on.",
            "Press the adapter button until it flashes, then pair it once in Android Bluetooth settings (PIN 1234).",
            "Come back here, tap Refresh list, then Connect.",
            "Run the self-test once on each car type so the app learns which protocols that workshop sees.",
        )
    }
}
