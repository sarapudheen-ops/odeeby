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
                val maximum = scaling?.formatNumber(maxLimit) ?: maxLimit.toString()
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
                val supported = guarded { service.supportedPids() } ?: emptySet()
                ensureCurrent(run)
                val status = guarded { service.status() }
                ensureCurrent(run)
                val info = guarded { service.vehicleInfo() }
                ensureCurrent(run)
                val stored = guarded { service.storedDtcs().map { CodeEntry(it.code, it.ecuId) } } ?: emptyList()
                ensureCurrent(run)
                val pending = guarded { service.pendingDtcs().map { CodeEntry(it.code, it.ecuId) } } ?: emptyList()
                ensureCurrent(run)
                val permanent = guarded { service.permanentDtcs().map { CodeEntry(it.code, it.ecuId) } } ?: emptyList()
                ensureCurrent(run)
                val readProblem = service.lastProblem?.let { "${it.request}: ${it.reason}" }
                val freeze = freezeFrameOf(service)
                ensureCurrent(run)
                val mode06 = mode06Of(service)
                ensureCurrent(run)
                publish(run) {
                    it.copy(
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
                        liveEcuId = status?.ecuId,
                        freezeFrame = freeze,
                        mode06 = mode06.results,
                        mode06Problem = mode06.problem,
                        calibrationIds = info?.calibrationIds.orEmpty(),
                        calibrationVerificationNumbers = info?.calibrationVerificationNumbers.orEmpty(),
                        ecuName = info?.ecuName,
                        lastReadAtMs = System.currentTimeMillis(),
                        reading = false,
                        problem = if (status == null) "The vehicle did not return its status." else null,
                        lastReadProblem = readProblem,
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
            if (read.isEmpty()) return@withExclusiveAccess
            publish(run) {
                it.copy(
                    values = it.values + read,
                    lastReadAtMs = System.currentTimeMillis(),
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

    private suspend fun <T> guarded(block: suspend () -> T?): T? =
        withTimeoutOrNull(READ_TIMEOUT_MS) { runCatching { block() }.getOrNull() }

    /** Mode 02, but only when the car stored a code to freeze. */
    private suspend fun freezeFrameOf(service: ObdService): FreezeFrameState? =
        guarded {
            val frame = service.freezeFrame()
            if (frame == null) null else FreezeFrameState(frame.dtc?.code, frame.values)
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
