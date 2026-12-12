package com.odeeby.app.diagnostics

import com.odeeby.core.obd.CodeMode
import com.odeeby.core.obd.CodeRead
import com.odeeby.core.obd.ObdService
import com.odeeby.core.obd.PidValue
import com.odeeby.core.obd.ReadState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Current evidence only. A new connection to the same adapter is still a new vehicle session. */
class DiagnosticsRepository(
    private val clock: () -> Long = System::currentTimeMillis,
    private val serviceProvider: () -> ObdService?,
) {
    data class Snapshot(
        val sessionId: Long? = null,
        val values: Map<Int, PidValue> = emptyMap(),
        val liveTimes: Map<Int, Long> = emptyMap(),
        val liveProblem: String? = null,
        val supported: Set<Int> = emptySet(),
        val supportVerified: Boolean = false,
        val vin: String? = null,
        val vinEcuId: String? = null,
        val codeReads: Map<CodeMode, CodeRead> = emptyMap(),
        val codeTimes: Map<CodeMode, Long> = emptyMap(),
        val milOn: Boolean? = null,
        val dtcCount: Int? = null,
        val monitors: List<MonitorState> = emptyList(),
        val readinessEcuId: String? = null,
        val freezeFrame: FreezeFrameState? = null,
        val mode06: List<Mode06State> = emptyList(),
        val calibrationIds: List<String> = emptyList(),
        val calibrationVerificationNumbers: List<String> = emptyList(),
        val ecuName: String? = null,
        val identityEcuId: String? = null,
        val scanAttempted: Boolean = false,
        val reading: Boolean = false,
        val problem: String? = null,
        val lastReadProblem: String? = null,
    ) {
        val incompleteMonitors: List<String> get() = monitors.filter { it.supported && !it.complete }.map { it.name }

        /** A live poll, a partial scan or an unanswered request cannot certify the code scan. */
        val lastReadAtMs: Long?
            get() = codeTimes.values.maxOrNull()?.takeIf { CodeMode.entries.all { mode -> mode in codeTimes } }

        val storedCodes: List<CodeEntry> get() = records(CodeMode.STORED)
        val pendingCodes: List<CodeEntry> get() = records(CodeMode.PENDING)
        val permanentCodes: List<CodeEntry> get() = records(CodeMode.PERMANENT)

        private fun records(mode: CodeMode): List<CodeEntry> = codeReads[mode]?.codes.orEmpty().map { CodeEntry(it.code, it.ecuId) }

        fun countLabel(mode: CodeMode): String {
            val read = codeReads[mode] ?: return "not read"
            return when (read.state) {
                ReadState.NOT_READ -> "not read"
                ReadState.VERIFIED_EMPTY, ReadState.DATA -> read.verifiedCount.toString()
                ReadState.PARTIAL -> if (read.codes.isEmpty()) "partial" else "${read.codes.size} found (partial)"
                ReadState.NO_DATA -> "no reply"
                ReadState.UNSUPPORTED -> "unsupported"
                ReadState.NEGATIVE -> "rejected"
                ReadState.MALFORMED -> "invalid reply"
                ReadState.ADAPTER_ERROR -> "adapter error"
                ReadState.TIMEOUT -> "timed out"
                ReadState.DISCONNECTED -> "disconnected"
            }
        }

        /** Also called while rendering: a blocked poll must not keep an old gauge live. */
        fun fresh(now: Long): Snapshot {
            val current = liveTimes.filterValues { now - it in 0..LIVE_VALID_MS }
            return if (current.size == values.size && current.size == liveTimes.size) {
                this
            } else {
                copy(values = values.filterKeys { it in current }, liveTimes = current)
            }
        }
    }

    data class MonitorState(val name: String, val supported: Boolean, val complete: Boolean)

    data class FreezeFrameState(val code: String?, val values: List<PidValue>, val ecuId: String? = null)

    data class Mode06State(
        val obdMid: Int,
        val tid: Int,
        val unitAndScaleId: Int,
        val testValue: Int,
        val minLimit: Int,
        val maxLimit: Int,
        val ecuId: String?,
    ) {
        val label: String
            get() = "MID %02X · TID %02X · %d (limits %d..%d)".format(obdMid, tid, testValue, minLimit, maxLimit) +
                " · raw, scale ID %02X".format(unitAndScaleId) + (ecuId?.let { " · ECU $it" } ?: "")
    }

    data class CodeEntry(val code: String, val ecuId: String?) {
        val label: String get() = if (ecuId == null) code else "$code · ECU $ecuId"
    }

    private val _snapshot = MutableStateFlow(Snapshot())
    val snapshot: StateFlow<Snapshot> = _snapshot.asStateFlow()

    private class Flight(val service: ObdService, val job: Job, val scan: Boolean)
    private var active: Flight? = null

    suspend fun readIdentityAndCodes() = read(scan = true, pids = emptyList())

    suspend fun readLiveValues(pids: List<Int> = DASHBOARD_PIDS) = read(scan = false, pids = pids)

    /** Initial and manual scans include the dashboard in the same single-flight operation. */
    suspend fun refresh() = read(scan = true, pids = DASHBOARD_PIDS)

    @Synchronized
    fun clear() {
        val old = active
        active = null
        _snapshot.value = Snapshot()
        old?.job?.cancel()
    }

    @Synchronized
    private fun begin(job: Job, scan: Boolean): Flight? {
        val service = serviceProvider()?.takeIf { it.isConnected }
        if (service == null) {
            clear()
            _snapshot.value = Snapshot(problem = "Connect an adapter first.")
            return null
        }
        val prior = active
        val sameSession = _snapshot.value.sessionId == service.sessionId
        // Drop redundant polls and button taps. A scan can preempt a live poll.
        val redundant = prior != null && (!scan || prior.scan)
        if (sameSession && redundant) return null
        val flight = Flight(service, job, scan)
        active = flight
        prior?.job?.cancel()
        if (!sameSession || scan) {
            _snapshot.value = Snapshot(
                sessionId = service.sessionId,
                reading = scan,
                lastReadProblem = _snapshot.value.lastReadProblem.takeIf { sameSession },
            )
        }
        return flight
    }

    @Synchronized
    private fun update(flight: Flight, change: (Snapshot) -> Snapshot) {
        if (active !== flight || !flight.job.isActive) return
        if (!flight.service.isConnected || serviceProvider()?.sessionId != flight.service.sessionId) {
            clear()
            return
        }
        _snapshot.value = change(_snapshot.value)
    }

    @Synchronized
    private fun finish(flight: Flight) {
        if (active !== flight) return
        active = null
        _snapshot.value = _snapshot.value.copy(reading = false).fresh(clock())
    }

    private suspend fun read(scan: Boolean, pids: List<Int>) = coroutineScope {
        // Invalidation cancels this child, never the lifecycle's polling loop.
        launch {
            val flight = begin(currentCoroutineContext().job, scan) ?: return@launch
            try {
                val done = withTimeoutOrNull(if (scan) SCAN_BUDGET_MS else POLL_BUDGET_MS) {
                    if (scan) scan(flight)
                    if (pids.isNotEmpty()) poll(flight, pids)
                    true
                }
                if (done == null) {
                    update(flight) {
                        if (scan) {
                            it.copy(problem = "Scan reached the 30 s limit. Results are partial.", scanAttempted = true)
                        } else {
                            it.copy(liveProblem = "Live read timed out.", values = emptyMap(), liveTimes = emptyMap())
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                update(flight) { it.copy(problem = e.message ?: "The car did not answer.") }
            } finally {
                finish(flight)
            }
        }.join()
    }

    private suspend fun scan(flight: Flight) {
        val service = flight.service
        for (mode in CodeMode.entries) {
            val result = service.readCodes(mode)
            update(flight) { current ->
                val times = if (result.verifiedCount != null) current.codeTimes + (mode to clock()) else current.codeTimes - mode
                val codes = current.codeReads + (mode to result)
                current.copy(codeReads = codes, codeTimes = times, lastReadProblem = codeProblems(codes))
            }
        }
        val supported = service.supportedPids()
        // At this point the only Mode 01 requests have been the support pages.
        val completeMask = service.readProblems().none { it.request.startsWith("01") }
        val status = service.status()
        update(flight) {
            it.copy(
                supported = supported,
                supportVerified = completeMask,
                milOn = status?.milOn,
                dtcCount = status?.dtcCount,
                monitors = status?.monitors.orEmpty().map { m -> MonitorState(m.name, m.supported, m.complete) },
                readinessEcuId = status?.ecuId,
            )
        }
        val info = service.vehicleInfo { partial -> update(flight) { it.withIdentity(partial) } }
        update(flight) { it.withIdentity(info) }
        val frame = service.freezeFrame()
        update(flight) { it.copy(freezeFrame = frame?.let { f -> FreezeFrameState(f.dtc?.code, f.values, f.dtc?.ecuId) }) }
        for (mid in service.supportedMode06Mids()) {
            val tests = service.mode06Tests(mid).map {
                Mode06State(it.obdMid, it.tid, it.unitAndScaleId, it.testValue, it.minLimit, it.maxLimit, it.ecuId)
            }
            update(flight) { it.copy(mode06 = it.mode06 + tests) }
        }
        val otherIssues = service.readProblems().filterNot { problem ->
            problem.reason == "NO DATA" || CodeMode.entries.any { it.request == problem.request }
        }
        update(flight) { current ->
            val reasons = otherIssues.take(3).map { "${it.request}: ${it.reason}" }
            val problems = listOfNotNull(codeProblems(current.codeReads)) + reasons
            current.copy(scanAttempted = true, lastReadProblem = problems.joinToString("; ").ifBlank { null })
        }
    }

    private fun codeProblems(results: Map<CodeMode, CodeRead>): String? = results.values.flatMap { result ->
        result.issues.map { "${result.mode.request}: ${it.detail}" }
    }.joinToString("; ").ifBlank { null }

    private fun Snapshot.withIdentity(info: ObdService.VehicleInfo) = copy(
        vin = info.vin,
        vinEcuId = info.vinEcuId,
        identityEcuId = info.ecuId,
        calibrationIds = info.calibrationIds,
        calibrationVerificationNumbers = info.calibrationVerificationNumbers,
        ecuName = info.ecuName,
    )

    private suspend fun poll(flight: Flight, pids: List<Int>) {
        val before = _snapshot.value
        val values = mutableMapOf<Int, PidValue>()
        val times = mutableMapOf<Int, Long>()
        val problems = mutableListOf<String>()
        val targets = pids.distinct().filter { !before.supportVerified || it in before.supported }
        for (pid in targets) {
            if (!flight.service.isConnected) break
            val value = flight.service.readPid(pid)
            if (value != null) {
                values[pid] = value
                times[pid] = clock()
            }
            val issue = flight.service.problemFor("01%02X".format(pid))
            if (issue != null) problems.add("${issue.request}: ${issue.reason}")
        }
        currentCoroutineContext().ensureActive()
        update(flight) {
            // A missing reply invalidates that PID immediately, independently
            // of the freshness of its neighbours and of any code warnings.
            it.copy(
                values = it.values - pids.toSet() + values,
                liveTimes = it.liveTimes - pids.toSet() + times,
                liveProblem = problems.take(3).joinToString("; ").ifBlank { null },
            ).fresh(clock())
        }
    }

    companion object {
        const val LIVE_VALID_MS = 6_000L
        private const val POLL_BUDGET_MS = 12_000L
        private const val SCAN_BUDGET_MS = 30_000L
        val DASHBOARD_PIDS = listOf(0x0C, 0x0D, 0x05, 0x0F, 0x11, 0x10, 0x42, 0x2F, 0x5C)
    }
}
