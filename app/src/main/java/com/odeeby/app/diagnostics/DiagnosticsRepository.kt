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
        val storedCodes: List<CodeEntry> = emptyList(),
        val pendingCodes: List<CodeEntry> = emptyList(),
        val permanentCodes: List<CodeEntry> = emptyList(),
        val milOn: Boolean? = null,
        val dtcCount: Int? = null,
        /** Every readiness monitor the ECU reports, supported or not. */
        val monitors: List<MonitorState> = emptyList(),
        val incompleteMonitors: List<String> =
            monitors.filter { it.supported && !it.complete }.map { it.name },
        /** False when the ECU's readiness bytes contradict themselves. */
        val readinessLayoutKnown: Boolean = true,
        /** The ECU live values were last read from, or null before the first answer. */
        val liveEcuId: String? = null,
        /** The ECU the readiness/status table came from (mode 01 PID 01). */
        val readinessEcuId: String? = null,
        /** Mode 02: the frame behind the stored code, when the car has one. */
        val freezeFrame: FreezeFrameState? = null,
        /** Mode 06: every monitoring test result, merged across ECUs. */
        val mode06: List<Mode06State> = emptyList(),
        /** Mode 09: calibration IDs, CVNs and the ECU name. */
        val calibrationIds: List<String> = emptyList(),
        val calibrationVerificationNumbers: List<String> = emptyList(),
        val ecuName: String? = null,
        val lastReadAtMs: Long? = null,
        val reading: Boolean = false,
        val problem: String? = null,
        /** The last decode the read path refused to trust, or null. */
        val lastReadProblem: String? = null,
        val report: SelfTestReport? = null,
    )

    /** One readiness monitor, exactly as the ECU reported it. */
    data class MonitorState(val name: String, val supported: Boolean, val complete: Boolean)

    /** The freeze frame, flattened for display. */
    data class FreezeFrameState(val code: String?, val values: List<PidValue>)

    /** One mode 06 record, with the module that reported it. */
    data class Mode06State(
        val obdMid: Int,
        val tid: Int,
        val unitAndScaleId: Int,
        val testValue: Int,
        val minLimit: Int,
        val maxLimit: Int,
        val ecuId: String?,
    ) {
        /** "MID 01 · TID 01 · 100 (limits 80..200) · ECU 7E8" */
        val label: String
            get() = "MID %02X · TID %02X · %d (limits %d..%d)".format(obdMid, tid, testValue, minLimit, maxLimit) +
                (ecuId?.let { " · ECU $it" } ?: "")
    }

    /**
     * One trouble code with the module that reported it. Two ECUs can store the
     * same code, and the ECU is what tells the mechanic where to look.
     */
    data class CodeEntry(val code: String, val ecuId: String?) {
        /** "P0301 · ECU 7E8", or just the code when the ECU is unknown. */
        val label: String get() = if (ecuId == null) code else "$code · ECU $ecuId"
    }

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
            val stored = guarded { service.storedDtcs().map { CodeEntry(it.code, it.ecuId) } } ?: emptyList()
            val pending = guarded { service.pendingDtcs().map { CodeEntry(it.code, it.ecuId) } } ?: emptyList()
            val permanent = guarded { service.permanentDtcs().map { CodeEntry(it.code, it.ecuId) } } ?: emptyList()
            val readProblem = service.lastProblem?.let { "${it.request}: ${it.reason}" }
            val freeze = if (stored.isEmpty()) null else freezeFrameOf(service)
            val mode06 = mode06Of(service)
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
                readinessEcuId = status?.ecuId,
                liveEcuId = service.lastLiveEcuId ?: status?.ecuId ?: _snapshot.value.liveEcuId,
                freezeFrame = freeze,
                mode06 = mode06,
                calibrationIds = info?.calibrationIds.orEmpty(),
                calibrationVerificationNumbers = info?.calibrationVerificationNumbers.orEmpty(),
                ecuName = info?.ecuName,
                lastReadAtMs = System.currentTimeMillis(),
                reading = false,
                problem = null,
                lastReadProblem = readProblem,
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
            liveEcuId = service.lastLiveEcuId ?: _snapshot.value.liveEcuId,
            lastReadAtMs = System.currentTimeMillis(),
            problem = null,
            lastReadProblem = service.lastProblem?.let { "${it.request}: ${it.reason}" },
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

    /** Mode 02, but only when the car stored a code to freeze. */
    private suspend fun freezeFrameOf(service: ObdService): FreezeFrameState? =
        guarded {
            val frame = service.freezeFrame()
            if (frame == null) null else FreezeFrameState(frame.dtc?.code, frame.values)
        }

    /**
     * Mode 06 for the advertised MIDs, capped to avoid stalling the identity
     * read (up to 32 MIDs * 2 s each on a slow bus). Only the first bitmap
     * page (0600) is read, at most [MODE06_MID_LIMIT] MIDs are probed, and
     * probing stops after [MODE06_MISS_LIMIT] consecutive MIDs with no answer.
     */
    private suspend fun mode06Of(service: ObdService): List<Mode06State> {
        val mids = guarded { service.supportedMode06Mids() }?.take(MODE06_MID_LIMIT) ?: return emptyList()
        val out = mutableListOf<Mode06State>()
        var consecutiveMisses = 0
        for (mid in mids) {
            val results = guarded { service.mode06Tests(mid) }.orEmpty()
            if (results.isEmpty()) {
                consecutiveMisses++
                if (consecutiveMisses >= MODE06_MISS_LIMIT) break
            } else {
                consecutiveMisses = 0
                out += results.map {
                    Mode06State(it.obdMid, it.tid, it.unitAndScaleId, it.testValue, it.minLimit, it.maxLimit, it.ecuId)
                }
            }
        }
        return out
    }

    companion object {
        private const val READ_TIMEOUT_MS = 5_000L

        /** Mode 06 probe cap: at most this many MIDs from the 0600 bitmap. */
        private const val MODE06_MID_LIMIT = 8

        /** Stop probing after this many consecutive MIDs with no answer. */
        private const val MODE06_MISS_LIMIT = 2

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
