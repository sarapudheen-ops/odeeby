package com.odeeby.app.diagnostics

import com.odeeby.core.data.vehicle.PidConversion
import com.odeeby.core.data.vehicle.PidRecord
import com.odeeby.core.data.vehicle.VehicleCatalog
import com.odeeby.core.obd.CommandBlocklist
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
    /**
     * The offline catalog, used for two read-only things: naming a trouble code
     * the car reported, and supplying the conversion for a custom dashboard
     * PID. Null when the catalog has not been opened, in which case codes are
     * shown by number only, exactly as before.
     */
    private val catalog: () -> VehicleCatalog? = { null },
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
        /** Catalog descriptions for the stored codes, keyed by code. */
        val storedDescriptions: Map<String, List<String>> = emptyMap(),
        /** Catalog descriptions for the pending codes, keyed by code. */
        val pendingDescriptions: Map<String, List<String>> = emptyMap(),
        /** Catalog descriptions for the permanent codes, keyed by code. */
        val permanentDescriptions: Map<String, List<String>> = emptyMap(),
        /** The profile the custom dashboard reads, or null for the generic one. */
        val dashboardProfile: DashboardProfile? = null,
        /** The most recent read of each custom dashboard PID. */
        val customValues: Map<Int, CustomValue> = emptyMap(),
        /** Codes the catalog could not describe, so the screen can offer to add them. */
        val undescribedCodes: List<String> = emptyList(),
    )

    /** The profile a custom dashboard is built from. */
    data class DashboardProfile(val shard: Int, val docKey: String, val title: String)

    /**
     * One custom dashboard reading.
     *
     * [value] is null when the conversion could not be applied; [problem] then
     * says why. A reading is never turned into a zero to make the row look
     * filled in.
     */
    data class CustomValue(
        val pidId: Int,
        val name: String,
        val text: String,
        val value: Double?,
        val problem: String?,
        val readAtMs: Long,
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
                storedDescriptions = describe(stored),
                pendingDescriptions = describe(pending),
                permanentDescriptions = describe(permanent),
                undescribedCodes = undescribed(stored + pending + permanent),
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
            lastReadProblem = service.lastProblem?.let { "${it.request}: ${it.reason}" },
        )
    }

    /**
     * Looks each reported code up in the catalog.
     *
     * Only exact matches are used: a code the catalog does not describe stays
     * undescribed and is listed in [Snapshot.undescribedCodes], which is what
     * the screen offers to add a description for. Nothing is guessed from a
     * neighbouring code.
     */
    private fun describe(codes: List<CodeEntry>): Map<String, List<String>> {
        val open = catalog() ?: return emptyMap()
        return codes.map { it.code }.distinct().associateWith { code ->
            runCatching { open.findDtc(code).map { "${it.source}: ${it.description}" } }.getOrDefault(emptyList())
        }.filterValues { it.isNotEmpty() }
    }

    private fun undescribed(codes: List<CodeEntry>): List<String> {
        val open = catalog() ?: return emptyList()
        return codes.map { it.code }.distinct().filter { code ->
            runCatching { open.findDtc(code).isEmpty() }.getOrDefault(true)
        }
    }

    /**
     * Selects the profile the custom dashboard reads, or clears it.
     *
     * Persisting the choice is the view model's job; this only changes what the
     * next [readCustomValues] reads.
     */
    fun selectDashboardProfile(profile: DashboardProfile?) {
        _snapshot.value = _snapshot.value.copy(
            dashboardProfile = profile,
            customValues = if (profile == null) emptyMap() else _snapshot.value.customValues,
        )
    }

    /**
     * Reads the explicitly selected profile's PIDs once.
     *
     * Only PIDs whose command passes [CommandBlocklist] are sent, so a profile
     * that carries a non-read command cannot use the dashboard as a way to
     * write to the car. Each answer is converted with [PidConversion] using
     * only the multiplier, divisor, offset and data length the catalog states;
     * a short answer becomes a problem, never a zero. The generic mode-01
     * dashboard is untouched by this.
     */
    suspend fun readCustomValues(pids: List<PidRecord>) {
        val service = serviceProvider() ?: return
        val profile = _snapshot.value.dashboardProfile ?: return
        val read = linkedMapOf<Int, CustomValue>()
        for ((index, pid) in pids.withIndex()) {
            val command = pid.command?.trim()?.uppercase().orEmpty()
            val answer = if (command.isEmpty() || CommandBlocklist.isBlocked(command)) {
                null
            } else {
                guarded { service.readRawRequest(command, pid.header) }
            }
            read[index] = if (answer == null) {
                val why = if (command.isEmpty()) {
                    "The catalog has no command for this PID."
                } else {
                    "The car did not answer this PID."
                }
                unavailable(pid, index, why)
            } else {
                val converted = PidConversion.apply(pid, answer.payload)
                CustomValue(
                    pidId = index,
                    name = pid.displayName,
                    text = PidConversion.format(converted, pid),
                    value = converted.value,
                    problem = converted.problem,
                    readAtMs = System.currentTimeMillis(),
                )
            }
        }
        if (read.isEmpty()) return
        _snapshot.value = _snapshot.value.copy(
            customValues = _snapshot.value.customValues + read,
            lastReadAtMs = System.currentTimeMillis(),
            dashboardProfile = profile,
            lastReadProblem = service.lastProblem?.let { "${it.request}: ${it.reason}" },
        )
    }

    private fun unavailable(pid: PidRecord, index: Int, problem: String): CustomValue = CustomValue(
        pidId = index,
        name = pid.displayName,
        text = "unavailable",
        value = null,
        problem = problem,
        readAtMs = System.currentTimeMillis(),
    )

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
