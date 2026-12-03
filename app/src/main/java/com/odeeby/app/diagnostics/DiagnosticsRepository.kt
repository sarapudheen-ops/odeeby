package com.odeeby.app.diagnostics

import com.odeeby.core.obd.ObdService
import com.odeeby.core.obd.PidValue
import com.odeeby.core.obd.SelfTestReport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The app's view of "what the car is saying right now".
 *
 * Reads only. Everything goes through [ObdService], which cannot write. The
 * repository keeps the last successful answer per PID so the screen can show a
 * stable dashboard instead of flickering to blank between polls.
 */
class DiagnosticsRepository(
    private val serviceProvider: () -> ObdService?,
) {

    data class Snapshot(
        val values: Map<Int, PidValue> = emptyMap(),
        val supported: Set<Int> = emptySet(),
        val vin: String? = null,
        val storedCodes: List<String> = emptyList(),
        val pendingCodes: List<String> = emptyList(),
        val permanentCodes: List<String> = emptyList(),
        val milOn: Boolean? = null,
        val dtcCount: Int? = null,
        /** Every readiness monitor the ECU reports, supported or not. */
        val monitors: List<MonitorState> = emptyList(),
        val incompleteMonitors: List<String> =
            monitors.filter { it.supported && !it.complete }.map { it.name },
        /** False when the ECU's readiness bytes contradict themselves. */
        val readinessLayoutKnown: Boolean = true,
        /** The ECU live values are read from, 7E8 when it answers. */
        val liveEcuId: String? = null,
        val lastReadAtMs: Long? = null,
        val reading: Boolean = false,
        val problem: String? = null,
        val report: SelfTestReport? = null,
    )

    /** One readiness monitor, exactly as the ECU reported it. */
    data class MonitorState(val name: String, val supported: Boolean, val complete: Boolean)

    private val _snapshot = MutableStateFlow(Snapshot())
    val snapshot: StateFlow<Snapshot> = _snapshot.asStateFlow()

    /** Reads the slow-changing things once: VIN, supported PIDs, codes, MIL. */
    suspend fun readIdentityAndCodes() {
        val service = serviceProvider() ?: run {
            _snapshot.value = _snapshot.value.copy(problem = "Connect an adapter first.")
            return
        }
        _snapshot.value = _snapshot.value.copy(reading = true, problem = null)
        try {
            val supported = guarded { service.supportedPids() } ?: emptySet()
            val status = guarded { service.status() }
            val info = guarded { service.vehicleInfo() }
            val stored = guarded { service.storedDtcs().map { it.code } } ?: emptyList()
            val pending = guarded { service.pendingDtcs().map { it.code } } ?: emptyList()
            val permanent = guarded { service.permanentDtcs().map { it.code } } ?: emptyList()
            _snapshot.value = _snapshot.value.copy(
                supported = supported,
                vin = info?.vin,
                storedCodes = stored,
                pendingCodes = pending,
                permanentCodes = permanent,
                milOn = status?.milOn,
                dtcCount = status?.dtcCount,
                monitors = status?.monitors
                    ?.map { MonitorState(it.name, it.supported, it.complete) }
                    .orEmpty(),
                readinessLayoutKnown = status?.layoutKnown ?: true,
                liveEcuId = service.preferredEcu,
                lastReadAtMs = System.currentTimeMillis(),
                reading = false,
                problem = null,
            )
        } catch (e: Exception) {
            _snapshot.value = _snapshot.value.copy(
                reading = false,
                problem = e.message ?: "The car did not answer.",
            )
        }
    }

    /** Polls the dashboard PIDs once and merges them into the snapshot. */
    suspend fun readLiveValues(pids: List<Int> = DASHBOARD_PIDS) {
        val service = serviceProvider() ?: return
        val read = mutableMapOf<Int, PidValue>()
        for (pid in pids) {
            guarded { service.readPid(pid) }?.let { read[pid] = it }
        }
        if (read.isEmpty()) return
        _snapshot.value = _snapshot.value.copy(
            values = _snapshot.value.values + read,
            lastReadAtMs = System.currentTimeMillis(),
            problem = null,
        )
    }

    fun setReport(report: SelfTestReport?) {
        _snapshot.value = _snapshot.value.copy(report = report)
    }

    fun clear() {
        _snapshot.value = Snapshot()
    }

    private suspend fun <T> guarded(block: suspend () -> T?): T? =
        withTimeoutOrNull(READ_TIMEOUT_MS) { runCatching { block() }.getOrNull() }

    companion object {
        private const val READ_TIMEOUT_MS = 5_000L

        /**
         * The dashboard read set, in the order the screen shows it: rpm,
         * speed, coolant, intake air, throttle, MAF, module voltage, fuel
         * level and oil temperature. Every one is a plain mode 01 read that a
         * car built after 2001 should answer, and none are manufacturer
         * specific.
         */
        val DASHBOARD_PIDS = listOf(0x0C, 0x0D, 0x05, 0x0F, 0x11, 0x10, 0x42, 0x2F, 0x5C)
    }
}
