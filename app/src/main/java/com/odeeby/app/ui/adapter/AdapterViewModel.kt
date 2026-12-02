package com.odeeby.app.ui.adapter

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.odeeby.app.adapter.AdapterCandidate
import com.odeeby.app.adapter.AdapterConnectionManager
import com.odeeby.app.adapter.BluetoothDiscovery
import com.odeeby.core.obd.AdapterState
import com.odeeby.core.obd.SelfTestReport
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
    private val connections = AdapterConnectionManager(application)

    private val _ui = MutableStateFlow(AdapterUiState())
    val ui: StateFlow<AdapterUiState> = _ui.asStateFlow()

    init {
        viewModelScope.launch {
            connections.adapter.state.collect { adapterState ->
                _ui.value = _ui.value.copy(adapter = adapterState)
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
        refresh()
    }

    fun refresh() {
        val ready = discovery.bluetoothReady() && discovery.hasPermissions()
        _ui.value = _ui.value.copy(bluetoothReady = ready)
        if (discovery.hasPermissions()) {
            discovery.refreshBonded()
        }
        _ui.value = _ui.value.copy(
            candidates = discovery.candidates.value,
            problem = discovery.problem.value,
            bluetoothReady = ready,
        )
    }

    fun scan() {
        discovery.startBleScan()
        _ui.value = _ui.value.copy(scanning = discovery.scanning.value, problem = discovery.problem.value)
    }

    fun stopScan() = discovery.stopBleScan()

    fun connect(candidate: AdapterCandidate) {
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

    fun runSelfTest() {
        viewModelScope.launch {
            _ui.value = _ui.value.copy(selfTestRunning = true, selfTestProgress = 0 to 0)
            val report = connections.runSelfTest { done, total, _ -> selfTestProgress(done, total) }
            _ui.value = _ui.value.copy(
                selfTestRunning = false,
                report = report ?: _ui.value.report,
                problem = if (report == null) "The self-test could not run. Reconnect the adapter and try again." else null,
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
