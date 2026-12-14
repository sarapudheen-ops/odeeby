package com.odeeby.app.diagnostics

import com.odeeby.core.obd.ObdService
import com.odeeby.core.obd.PidValue
import com.odeeby.core.obd.SelfTestReport
import com.odeeby.core.obd.UnitAndScaling
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong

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

    /** A section whose latest read failed, rather than returned a genuine empty result. */
    enum class ReadSection {
        SUPPORTED_PIDS,
        VEHICLE_INFO,
        STORED_CODES,
        PENDING_CODES,
        PERMANENT_CODES,
        STATUS,
    }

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
        /** The ECU live values are read from, 7E8 when it answers. */
        val liveEcuId: String? = null,
        /** Mode 02: the frame behind the stored code, when the car has one. */
        val freezeFrame: FreezeFrameState? = null,
        /** Mode 06: every monitoring test result, merged across ECUs. */
        val mode06: List<Mode06State> = emptyList(),
        /** A failed mode 06 read, which is different from a car with no tests. */
        val mode06Problem: String? = null,
        /** Mode 09: calibration IDs, CVNs and the ECU name. */
        val calibrationIds: List<String> = emptyList(),
        val calibrationVerificationNumbers: List<String> = emptyList(),
        val ecuName: String? = null,
        val lastReadAtMs: Long? = null,
        val reading: Boolean = false,
        val problem: String? = null,
        /** The last decode the read path refused to trust, or null. */
        val lastReadProblem: String? = null,
        /** Sections that failed during this read; previous valid values are retained. */
        val failedReads: Set<ReadSection> = emptySet(),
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
        /** "MID 01 · TID 01 · 100 km/h (limits 80..200 km/h) · ECU 7E8" */
        val label: String
            get() {
                val scaling = UnitAndScaling.of(unitAndScaleId)
                val value = scaling?.format(testValue) ?: testValue.toString()
                val minimum = scaling?.formatNumber(minLimit) ?: minLimit.toString()
                val maximum = scaling?.format(maxLimit) ?: maxLimit.toString()
                val rawId = if (scaling == null) " · raw UAS %02X".format(unitAndScaleId) else ""
                val test = "MID %02X · TID %02X".format(obdMid, tid)
                return "$test · $value (limits $minimum..$maximum)" +
                    (ecuId?.let { " · ECU $it" } ?: "") + rawId
            }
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

    private val readMutex = Mutex()
    private val generation = AtomicLong()

    /**
     * Pairs with [generation]: the bump in [clear] and the final write of an
     * in-flight read happen under this lock, so a read that passed its last
     * [ensureCurrent] can no longer land on a snapshot [clear] has emptied.
     * Held only across plain assignments, never across adapter I/O, so clearing
     * never waits on a slow read.
     */
    private val stateLock = Any()

    /** Reads the slow-changing things once: VIN, supported PIDs, codes, MIL. */
    suspend fun readIdentityAndCodes() = readMutex.withLock {
        val run = generation.get()
        val service = serviceProvider() ?: run {
            publish(run) { it.copy(problem = "Connect an adapter first.") }
            return@withLock
        }
        service.withExclusiveAccess {
            publish(run) { it.copy(reading = true, problem = null) }
            try {
                val failures = mutableSetOf<ReadSection>()
                val supported = guarded { service.supportedPids() }
                if (supported.isNullOrEmpty()) failures.add(ReadSection.SUPPORTED_PIDS)
                ensureCurrent(run)
                val status = guarded { service.status() }
                if (status == null) failures.add(ReadSection.STATUS)
                ensureCurrent(run)
                val info = guarded { service.vehicleInfo().takeUnless { it.readFailed } }
                if (info == null) failures.add(ReadSection.VEHICLE_INFO)
                ensureCurrent(run)
                val codes = readCodeSections(service, run, failures)
                val readProblem = service.lastProblem?.let { "${it.request}: ${it.reason}" }
                val freeze = freezeFrameOf(service)
                ensureCurrent(run)
                val mode06 = mode06Of(service)
                ensureCurrent(run)
                publish(run) {
                    it.copy(
                        supported = retain(ReadSection.SUPPORTED_PIDS in failures, it.supported, supported),
                        vin = info?.vin ?: it.vin,
                        storedCodes = retain(ReadSection.STORED_CODES in failures, it.storedCodes, codes.stored),
                        pendingCodes = retain(ReadSection.PENDING_CODES in failures, it.pendingCodes, codes.pending),
                        permanentCodes = retain(ReadSection.PERMANENT_CODES in failures, it.permanentCodes, codes.permanent),
                        milOn = status?.milOn ?: it.milOn,
                        dtcCount = status?.dtcCount ?: it.dtcCount,
                        monitors = status?.monitors
                            ?.map { MonitorState(it.name, it.supported, it.complete) }
                            ?: it.monitors,
                        liveEcuId = status?.ecuId ?: it.liveEcuId,
                        freezeFrame = freeze,
                        mode06 = mode06.results,
                        mode06Problem = mode06.problem,
                        calibrationIds = info?.calibrationIds ?: it.calibrationIds,
                        calibrationVerificationNumbers = info?.calibrationVerificationNumbers
                            ?: it.calibrationVerificationNumbers,
                        ecuName = info?.ecuName ?: it.ecuName,
                        lastReadAtMs = System.currentTimeMillis(),
                        reading = false,
                        problem = if (status == null) "The vehicle did not return its status." else null,
                        lastReadProblem = readProblem,
                        failedReads = failures,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                publish(run) {
                    it.copy(
                        reading = false,
                        problem = e.message ?: "The car did not answer.",
                    )
                }
            }
        }
    }

    /** Polls the dashboard PIDs once and merges them into the snapshot. */
    suspend fun readLiveValues(pids: List<Int> = DASHBOARD_PIDS) = readMutex.withLock {
        val run = generation.get()
        val service = serviceProvider() ?: return@withLock
        service.withExclusiveAccess {
            val read = mutableMapOf<Int, PidValue>()
            for (pid in pids) {
                ensureCurrent(run)
                guarded { service.readPid(pid) }?.let { read[pid] = it }
            }
            ensureCurrent(run)
            publish(run) {
                it.copy(
                    // Every requested PID is refreshed: silence becomes a dash,
                    // never a convincing old value with a new timestamp.
                    values = it.values - pids.toSet() + read,
                    lastReadAtMs = if (read.isEmpty()) it.lastReadAtMs else System.currentTimeMillis(),
                )
            }
        }
    }

    fun setReport(report: SelfTestReport?) {
        _snapshot.value = _snapshot.value.copy(report = report)
    }

    fun clear() {
        synchronized(stateLock) {
            generation.incrementAndGet()
            _snapshot.value = Snapshot()
        }
    }

    /**
     * Applies [update] only when the connection is still the one [run] was
     * captured on. The check and the write share [stateLock] with [clear], so
     * an in-flight read from a previous connection can never repopulate a
     * snapshot that has already been cleared.
     */
    private fun publish(run: Long, update: (Snapshot) -> Snapshot) {
        synchronized(stateLock) {
            if (generation.get() == run) {
                _snapshot.value = update(_snapshot.value)
            }
        }
    }

    private fun ensureCurrent(run: Long) {
        if (generation.get() != run) throw CancellationException("The vehicle connection changed.")
    }

    private fun <T> retain(failed: Boolean, previous: T, next: T?): T = if (failed) previous else next ?: previous

    private suspend fun <T> guarded(block: suspend () -> T?): T? =
        withTimeoutOrNull(READ_TIMEOUT_MS) { runCatching { block() }.getOrNull() }

    /** Mode 02, but only when the car stored a code to freeze. */
    private suspend fun freezeFrameOf(service: ObdService): FreezeFrameState? =
        guarded {
            val frame = service.freezeFrame()
            if (frame == null) null else FreezeFrameState(frame.dtc?.code, frame.values)
        }

    private data class CodeReads(
        val stored: List<CodeEntry>?,
        val pending: List<CodeEntry>?,
        val permanent: List<CodeEntry>?,
    )

    private suspend fun readCodeSections(
        service: ObdService,
        run: Long,
        failures: MutableSet<ReadSection>,
    ): CodeReads {
        val stored = guarded { service.storedDtcs().map { CodeEntry(it.code, it.ecuId) } }
        if (stored == null || service.lastProblem?.request == "03") failures.add(ReadSection.STORED_CODES)
        ensureCurrent(run)
        val pending = guarded { service.pendingDtcs().map { CodeEntry(it.code, it.ecuId) } }
        if (pending == null || service.lastProblem?.request == "07") failures.add(ReadSection.PENDING_CODES)
        ensureCurrent(run)
        val permanent = guarded { service.permanentDtcs().map { CodeEntry(it.code, it.ecuId) } }
        if (permanent == null || service.lastProblem?.request == "0A") failures.add(ReadSection.PERMANENT_CODES)
        ensureCurrent(run)
        return CodeReads(stored, pending, permanent)
    }

    private data class Mode06Read(val results: List<Mode06State>, val problem: String?)

    /** Mode 06 for every MID the car advertises, with failures kept visible. */
    private suspend fun mode06Of(service: ObdService): Mode06Read {
        val mids = guarded { service.supportedMode06Mids() } ?: return Mode06Read(
            emptyList(),
            "The supported mode 06 tests could not be read.",
        )
        if (mids.isEmpty()) return Mode06Read(emptyList(), null)
        val failed = mutableListOf<Int>()
        val results = mids.flatMap { mid ->
            val tests = guarded { service.mode06Tests(mid) }
            if (tests.isNullOrEmpty()) failed.add(mid)
            tests.orEmpty().map {
                Mode06State(it.obdMid, it.tid, it.unitAndScaleId, it.testValue, it.minLimit, it.maxLimit, it.ecuId)
            }
        }
        val problem = failed.takeIf { it.isNotEmpty() }?.let { missing ->
            "Mode 06 results could not be read for ${missing.joinToString { "MID %02X".format(it) }}."
        }
        return Mode06Read(results, problem)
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
