package com.odeeby.app.diagnostics

import com.odeeby.core.data.vehicle.CatalogDashboardPlan
import com.odeeby.core.data.vehicle.DtcRecord
import com.odeeby.core.data.vehicle.PidConversion
import com.odeeby.core.data.vehicle.PidRecord
import com.odeeby.core.obd.ObdService
import com.odeeby.core.obd.PidValue
import com.odeeby.core.obd.SelfTestReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The app's view of "what the car is saying right now".
 *
 * Reads only. Everything goes through [ObdService], which cannot write. The
 * repository keeps the last successful answer per PID so the screen can show a
 * stable dashboard instead of flickering to blank between polls.
 */
class DiagnosticsRepository(
    private val dtcLookup: (String) -> List<DtcRecord> = { emptyList() },
    private val catalogPlan: () -> CatalogDashboardPlan? = { null },
    /** Kept last so existing `DiagnosticsRepository { service }` call sites stay valid. */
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
        /** The ECU live values are read from, 7E8 when it answers. */
        val liveEcuId: String? = null,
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
        /** The optional catalog-backed profile and explicitly selected live PIDs. */
        val catalogProfile: String? = null,
        val catalogRecords: List<PidRecord> = emptyList(),
        val catalogValues: Map<String, CatalogValue> = emptyMap(),
        val catalogProblem: String? = null,
    )

    /** One catalog value; a problem is never rendered as a numeric zero. */
    data class CatalogValue(val formatted: String?, val problem: String?)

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
    data class CodeEntry(
        val code: String,
        val ecuId: String?,
        val descriptions: List<DtcRecord> = emptyList(),
    ) {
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
            val stored = describe(guarded { service.storedDtcs().map { CodeEntry(it.code, it.ecuId) } }.orEmpty())
            val pending = describe(guarded { service.pendingDtcs().map { CodeEntry(it.code, it.ecuId) } }.orEmpty())
            val permanent = describe(guarded { service.permanentDtcs().map { CodeEntry(it.code, it.ecuId) } }.orEmpty())
            val readProblem = service.lastProblem?.let { "${it.request}: ${it.reason}" }
            val freeze = freezeFrameOf(service)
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
                liveEcuId = service.preferredEcu,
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
        if (read.isNotEmpty()) {
            _snapshot.value = _snapshot.value.copy(
                values = _snapshot.value.values + read,
                lastReadAtMs = System.currentTimeMillis(),
                problem = null,
                lastReadProblem = service.lastProblem?.let { "${it.request}: ${it.reason}" },
            )
        }
        readCatalogValues(service)
    }

    /** Resolves the persisted catalog selection and polls only its explicitly chosen PIDs. */
    private suspend fun readCatalogValues(service: ObdService) {
        val plan = try {
            withContext(Dispatchers.IO) { catalogPlan() }
        } catch (error: Exception) {
            _snapshot.value = _snapshot.value.copy(catalogProblem = error.message ?: "The catalog could not be read.")
            return
        }
        if (plan == null) {
            if (_snapshot.value.catalogProfile != null) {
                _snapshot.value = _snapshot.value.copy(
                    catalogProfile = null,
                    catalogRecords = emptyList(),
                    catalogValues = emptyMap(),
                )
            }
            return
        }
        val values = plan.records.associate { record ->
            record.key to readCatalogValue(service, record)
        }
        _snapshot.value = _snapshot.value.copy(
            catalogProfile = plan.profileTitle,
            catalogRecords = plan.records,
            catalogValues = values,
            catalogProblem = null,
            lastReadAtMs = System.currentTimeMillis(),
        )
    }

    private suspend fun readCatalogValue(service: ObdService, record: PidRecord): CatalogValue {
        val command = record.command ?: return CatalogValue(null, "No command")
        val payload = guarded { service.readCatalogPayload(command, record.header) }
            ?: return CatalogValue(null, "No answer")
        val converted = PidConversion.apply(record, payload)
        return if (converted.problem == null) {
            CatalogValue(PidConversion.format(converted, record), null)
        } else {
            CatalogValue(null, converted.problem)
        }
    }

    /** Looks up descriptions off the UI thread, once for each reported code. */
    private suspend fun describe(codes: List<CodeEntry>): List<CodeEntry> = withContext(Dispatchers.IO) {
        codes.map { entry ->
            // A missing or broken catalog must never hide the codes the ECU reported.
            entry.copy(descriptions = runCatching { dtcLookup(entry.code) }.getOrDefault(emptyList()))
        }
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

    /** Mode 06 for every MID the car advertises, merged. */
    private suspend fun mode06Of(service: ObdService): List<Mode06State> {
        val mids = guarded { service.supportedMode06Mids() } ?: return emptyList()
        return mids.flatMap { mid ->
            guarded { service.mode06Tests(mid) }.orEmpty().map {
                Mode06State(it.obdMid, it.tid, it.unitAndScaleId, it.testValue, it.minLimit, it.maxLimit, it.ecuId)
            }
        }
    }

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
