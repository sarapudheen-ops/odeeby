package com.odeeby.app.ui.adapter

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.odeeby.app.OdeebyApp
import com.odeeby.app.adapter.AdapterCandidate
import com.odeeby.app.adapter.AdapterConnectionManager
import com.odeeby.app.adapter.BluetoothDiscovery
import com.odeeby.app.diagnostics.DiagnosticsRepository
import com.odeeby.app.ui.terminal.TerminalLine
import com.odeeby.core.obd.AdapterState
import com.odeeby.core.obd.SelfTestReport
import com.odeeby.core.obd.Terminal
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

    private val discovery = BluetoothDiscovery(application)
    private val app = application as OdeebyApp
    private val connections: AdapterConnectionManager = app.connections

    private val _ui = MutableStateFlow(AdapterUiState())
    val ui: StateFlow<AdapterUiState> = _ui.asStateFlow()

    /** Transcript for the expert raw terminal. */
    private val _terminal = MutableStateFlow<List<TerminalLine>>(listOf(EMPTY_TERMINAL_HINT))
    val terminal: StateFlow<List<TerminalLine>> = _terminal.asStateFlow()

    private var terminalGate = Terminal()

    init {
        viewModelScope.launch {
            connections.adapter.state.collect { adapterState ->
                val changed = adapterState.sessionId != _ui.value.adapter.sessionId
                if (changed) clearTerminal()
                _ui.value = _ui.value.copy(
                    adapter = adapterState,
                    selfTestRunning = adapterState.selfTestRunning,
                    selfTestProgress = if (changed) 0 to 0 else _ui.value.selfTestProgress,
                    report = _ui.value.report.takeUnless { changed },
                )
            }
        }
        viewModelScope.launch {
            discovery.candidates.collect { list ->
                _ui.value = _ui.value.copy(candidates = list)
            }
        }
        viewModelScope.launch {
            discovery.scanning.collect { waiting ->
                _ui.value = _ui.value.copy(scanning = waiting)
            }
        }
        viewModelScope.launch {
            connections.busy.collect { working ->
                _ui.value = _ui.value.copy(busy = working)
            }
        }
    }

    fun refresh() {
        val unavailable = discovery.bluetoothUnavailableReason()
        if (unavailable == null) {
            discovery.refreshBonded()
        }
        _ui.value = _ui.value.copy(
            candidates = if (unavailable == null) discovery.candidates.value else emptyList(),
            problem = unavailable ?: discovery.problem.value,
            bluetoothReady = unavailable == null,
        )
    }

    fun scan() {
        discovery.startBleScan()
        _ui.value = _ui.value.copy(scanning = discovery.scanning.value, problem = discovery.problem.value)
    }

    fun stopScan() = discovery.stopBleScan()

    fun connect(candidate: AdapterCandidate) {
        if (connections.busy.value || connections.adapter.currentSession != null) return
        stopScan()
        viewModelScope.launch {
            _ui.value = _ui.value.copy(problem = null)
            val ok = connections.connect(candidate.address, candidate.name, candidate.transport)
            _ui.value = _ui.value.copy(
                problem = if (ok) null else connections.adapter.state.value.lastError,
                adapter = connections.adapter.state.value,
            )
        }
    }

    fun disconnect() {
        viewModelScope.launch {
            connections.disconnect()
            _ui.value = _ui.value.copy(adapter = connections.adapter.state.value)
        }
    }

    private fun selfTestProgress(done: Int, total: Int) {
        _ui.value = _ui.value.copy(selfTestProgress = done to total)
    }

    /**
     * Reviews the line with [Terminal] and, only if it is allowed, sends it.
     * Refusals are printed in the transcript with the reason and never reach
     * the adapter.
     */
    fun sendTerminalLine(raw: String) {
        val session = connections.adapter.currentSession
        val submission = terminalGate.review(raw)
        val refusal = submission.refusal
        if (refusal != null) {
            appendTerminal(TerminalLine("refused: $refusal", TerminalLine.Kind.REFUSED))
            return
        }
        if (session == null) {
            appendTerminal(TerminalLine("not connected", TerminalLine.Kind.NOTE))
            return
        }
        viewModelScope.launch {
            appendTerminal(TerminalLine("> ${submission.command}", TerminalLine.Kind.SENT))
            appendTerminal(TerminalLine(terminalGate.describe(submission.command), TerminalLine.Kind.NOTE))
            val result = session.sendRaw(submission.command)
            if (connections.adapter.currentSession !== session) return@launch
            if (!result.completed) {
                appendTerminal(TerminalLine(result.error ?: "no answer", TerminalLine.Kind.NOTE))
                return@launch
            }
            val answers = result.lines.filter { it.isNotBlank() }
            if (answers.isEmpty()) {
                appendTerminal(
                    TerminalLine(if (result.timedOut) "timed out" else "no answer", TerminalLine.Kind.NOTE),
                )
            } else {
                answers.forEach { appendTerminal(TerminalLine("< $it", TerminalLine.Kind.RECEIVED)) }
            }
        }
    }

    fun clearTerminal() {
        terminalGate = Terminal()
        _terminal.value = listOf(EMPTY_TERMINAL_HINT)
    }

    private fun appendTerminal(line: TerminalLine) {
        val current = _terminal.value
        _terminal.value = (current + line).takeLast(TERMINAL_LINES)
    }

    /** State of the last read of the car, for the vehicle screen. */
    val diagnostics: StateFlow<DiagnosticsRepository.Snapshot> get() = app.diagnostics.snapshot

    /** One-off: supported PIDs, VIN, codes, MIL and readiness. */
    fun readVehicle() {
        viewModelScope.launch {
            val session = connections.adapter.currentSession
            if (session == null) {
                _ui.value = _ui.value.copy(problem = "Connect an adapter first.")
                return@launch
            }
            app.diagnostics.readIdentityAndCodes()
            if (connections.adapter.currentSession === session) app.diagnostics.readLiveValues()
        }
    }

    /**
     * Live values only, for the polling loop while the vehicle screen is open.
     *
     * Suspending on purpose: a slow adapter can take longer than the poll
     * interval to answer nine PIDs, and a fire-and-forget call would queue a
     * second read on top of the first until the bus falls behind. The caller
     * waits for the read, then waits out the rest of its interval.
     */
    suspend fun pollLive() {
        app.diagnostics.readLiveValues()
    }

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
        private const val TERMINAL_LINES = 400
        private val EMPTY_TERMINAL_HINT = TerminalLine(
            "Read-only terminal. Adapter commands and read-only messages only.",
            TerminalLine.Kind.NOTE,
        )

        /** Plain-language checklist shown before the first connection. */
        val FIRST_RUN_STEPS = listOf(
            "Plug the vLinker MC+ into the OBD socket, ignition on.",
            "Press the adapter button until it flashes, then pair it once in Android Bluetooth settings (PIN 1234).",
            "Come back here, tap Refresh list, then Connect.",
            "Run the self-test once on each car type so the app learns which protocols that workshop sees.",
        )
    }
}
