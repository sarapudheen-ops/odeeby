package com.odeeby.core.obd

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.math.BigDecimal

/**
 * Read-only OBD-II (SAE J1979) interrogation built on a live [AdapterSession].
 *
 * Every method here is a *read*. Clearing codes would be a write; it does not
 * exist yet, and this class has no code path that can change the car.
 *
 * Responses are assembled by [ResponseAssembler] from what the adapter
 * actually prints — CAN frames with ISO-TP framing, STN segments, or legacy
 * frames with a check byte — and decoded by [ObdDecode]. The message shapes
 * that differ between CAN and the legacy protocols are selected with the
 * session's active [BusFamily], never guessed.
 *
 * Multi-ECU buses: live values and readiness come from one ECU chosen
 * consistently ([preferredEcu], 7E8 by default, otherwise the first to answer),
 * while codes and mode 06 results are merged across every answering ECU with
 * the ECU id attached. Readiness is a per-ECU table and is not merged: the
 * screen names the ECU it came from.
 */
class ObdService(
    private val session: AdapterSession,
    /**
     * The ECU live values and readiness are read from: 7E8 when it answers,
     * otherwise the first to answer. Fixed for the session so the dashboard
     * cannot flicker between modules; [StatusReport.ecuId] names the module the
     * readiness table came from. Codes and mode 06 results are always merged.
     */
    val preferredEcu: String? = DEFAULT_ECU,
) {

    data class Dtc(val code: String, val ecuId: String? = null) {
        /** P = powertrain, C = chassis, B = body, U = network. */
        val system: Char get() = code.firstOrNull() ?: '?'
    }

    data class ReadinessMonitor(val name: String, val supported: Boolean, val complete: Boolean)

    data class StatusReport(
        val milOn: Boolean,
        val dtcCount: Int,
        val monitors: List<ReadinessMonitor>,
        val ecuId: String?,
        val raw: ByteArray,
    ) {
        override fun equals(other: Any?): Boolean = this === other
        override fun hashCode(): Int = System.identityHashCode(this)
    }

    data class FreezeFrame(val dtc: Dtc?, val values: List<PidValue>)

    data class Mode06Result(
        val obdMid: Int,
        val tid: Int,
        val unitAndScaleId: Int,
        val testValue: Int,
        val minLimit: Int,
        val maxLimit: Int,
        val ecuId: String?,
        val raw: ByteArray,
    ) {
        override fun equals(other: Any?): Boolean = this === other
        override fun hashCode(): Int = System.identityHashCode(this)
    }

    data class VehicleInfo(
        val vin: String?,
        val vinEcuId: String?,
        val calibrationIds: List<String>,
        val calibrationVerificationNumbers: List<String>,
        val ecuName: String?,
        val supportedInfoTypes: Set<Int>,
        /** True when no ECU answered the mode 09 capability request. */
        val readFailed: Boolean = false,
    )

    /** A decode that could not be trusted, surfaced instead of guessed at. */
    data class Problem(val request: String, val reason: String)

    /**
     * The most recent decode problem, or null.
     *
     * Set when a codes answer cannot be trusted. A codes read that completes
     * with nothing to report clears it again, so the screen does not keep
     * showing a fault the car has stopped reporting.
     */
    @Volatile
    var lastProblem: Problem? = null
        private set

    private val bus: BusFamily get() = session.activeBus

    private val canBus: Boolean get() = bus.framing == BusFraming.CAN

    /** Prevents self-tests and terminal commands from interleaving with this read operation. */
    suspend fun <T> withExclusiveAccess(block: suspend () -> T): T = session.withExclusiveAccess {
        session.restoreTerminalStateIfNeeded()
        block()
    }

    // ------------------------------------------------------------- PIDs ----

    /** Reads the advertised live-data PID bitmaps. */
    suspend fun supportedPids(): Set<Int> = supportedBitmapPages(mode = 0x01)

    /**
     * Walks the supported-PID bitmaps of mode 01.
     */
    private suspend fun supportedBitmapPages(mode: Int): Set<Int> {
        require(mode == 0x01) { "only mode 01 advertises a supported-PID bitmap" }
        val supported = sortedSetOf<Int>()
        var base = 0x00
        var mask = readBitmap(base)
        while (mask != null && mask and 1 != 0) {
            supported.addAll(ObdPids.supportedPids(base, mask))
            base += 0x20
            mask = readBitmap(base)
        }
        if (mask != null) supported.addAll(ObdPids.supportedPids(base, mask))
        return supported
    }

    private suspend fun readBitmap(base: Int): Int? =
        readPidPayload(0x01, base)?.takeIf { it.size >= 4 }?.let { readInt(it, 0) }

    /** Reads one live value from the preferred ECU. Null when it does not answer. */
    suspend fun readPid(pid: Int): PidValue? {
        val definition = ObdPids.mode01[pid] ?: return null
        val payload = readPidPayload(0x01, pid) ?: return null
        if (payload.size < definition.bytes) return null
        return ObdPids.decode(pid, payload)
    }

    /** Reads several PIDs in order, skipping the ones the car does not answer. */
    suspend fun readPids(pids: List<Int>): List<PidValue> = pids.mapNotNull { readPid(it) }

    /** Reads one manufacturer data-pack PID and restores the previous adapter state. */
    suspend fun readDataPid(pack: DataPack, definition: PidDefinition): PidValue? {
        val module = definition.ecu?.let { id -> pack.modules.firstOrNull { it.id == id } ?: return null }
        val previousProtocol = session.protocol.value
        try {
            val protocol = module?.protocol?.let { Protocols.byId(it) }
            if (module?.protocol != null && protocol == null) return null
            val protocolReady = protocol == null || protocol.id == previousProtocol?.id ||
                session.selectProtocol(protocol).acknowledged
            val headerReady = module == null || session.setHeader(module.address).acknowledged
            if (!protocolReady || !headerReady) return null
            val pid = definition.pid.toInt(16)
            val payload = when (definition.mode) {
                "01" -> readPidPayload(0x01, pid)
                "02" -> readMode02Payload(frame = 0, pid = pid)
                "22" -> readUdsPayload(pid)
                else -> null
            } ?: return null
            val data = if (payload.size >= definition.bytes) payload.copyOfRange(0, definition.bytes) else null
            val value = data?.let { DataPidFormula.evaluate(definition.formula, it) } ?: return null
            return PidValue(
                pid = pid,
                name = definition.name,
                value = value,
                unit = definition.unit.orEmpty(),
                raw = data,
                formatted = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString(),
            )
        } finally {
            withContext(NonCancellable) {
                session.restoreNeutralState()
                if (previousProtocol != null && previousProtocol.id != session.protocol.value?.id) {
                    session.selectProtocol(previousProtocol)
                }
            }
        }
    }

    /**
     * Mode 01 PID 01: MIL, DTC count and readiness from one ECU.
     *
     * The chosen ECU is the preferred one when it answers, otherwise the first
     * to answer, so the dashboard does not flicker between modules. Readiness
     * is a per-module table, so this is deliberately not merged; the returned
     * [StatusReport.ecuId] says which module answered.
     */
    suspend fun status(): StatusReport? {
        val answers = request("0101").answersWithService(0x41).filter {
            it.payload.size >= 2 && (it.payload[1].toInt() and 0xFF) == 0x01
        }
        val chosen = answers.firstOrNull { it.ecuId == preferredEcu } ?: answers.firstOrNull() ?: return null
        val statusBytes = ObdDecode.stripEcho(chosen.payload, 2) ?: return null
        val decoded = ObdDecode.readiness(statusBytes) ?: return null
        return StatusReport(
            milOn = decoded.milOn,
            dtcCount = decoded.dtcCount,
            monitors = decoded.monitors.map { ReadinessMonitor(it.name, it.supported, it.complete) },
            ecuId = chosen.ecuId,
            raw = decoded.raw,
        )
    }

    /** Mode 03: stored emission codes, merged across every answering ECU. */
    suspend fun storedDtcs(): List<Dtc> = readDtcMode(0x03)

    /** Mode 07: pending codes for the current drive cycle. */
    suspend fun pendingDtcs(): List<Dtc> = readDtcMode(0x07)

    /** Mode 0A: permanent codes. They clear themselves when the ECU is ready. */
    suspend fun permanentDtcs(): List<Dtc> = readDtcMode(0x0A)

    private suspend fun readDtcMode(mode: Int): List<Dtc> {
        // 0x03 answers 0x43, 0x07 answers 0x47 and 0x0A answers 0x4A.
        val request = "%02X".format(mode)
        val service = mode + 0x40
        val response = request(request)
        val answers = response.answersWithService(service)
        val codes = mutableListOf<Dtc>()
        var problem: Problem? = if (answers.isEmpty()) Problem(request, "no ECU answered") else null
        for (answer in answers) {
            val decoded = ObdDecode.dtcs(answer.payload, answer.ecuId, canBus, service)
            decoded.malformed?.let {
                problem = Problem(request, "$it (ECU ${answer.ecuId ?: "?"})")
            }
            codes.addAll(decoded.codes.map { Dtc(it.code, it.ecuId) })
        }
        // A clean answer to this same request clears its old complaint. A
        // problem found by one mode is not wiped by reading a different mode.
        lastProblem = problem ?: lastProblem?.takeUnless { it.request == request }
        return codes.distinctBy { it.code to it.ecuId }
    }

    /**
     * Mode 02: the freeze frame behind a code. [frame] 0 gives the frame that
     * captured the stored code; 1..255 ask for a specific frame.
     *
     * J1979 addresses the request as `02 <pid> <frame>`. PID 00 is the
     * supported-PID bitmap, PID 02 is the DTC that caused the frame.
     */
    suspend fun freezeFrame(frame: Int = 0): FreezeFrame? {
        val supported = supportedFreezeFramePids(frame)
        val dtcPayload = readMode02Payload(frame, 0x02)
        if (supported.isEmpty() && dtcPayload == null) return null
        // PID 02 is always meaningful for a stored freeze frame; some ECUs
        // omit it from the bitmap even when the frame is present. A zero or
        // malformed DTC means there is no trustworthy frame to display.
        val dtc = dtcPayload?.let { decodeDtcPair(it) }
        if (dtcPayload != null && dtc == null) return null
        val requestedPids = supported.ifEmpty { FREEZE_FRAME_PIDS }
        val values = requestedPids
            .filterNot { it == 0x00 || it == 0x02 }
            .mapNotNull { pid ->
                val payload = readMode02Payload(frame, pid) ?: return@mapNotNull null
                val definition = ObdPids.mode01[pid]
                when {
                    definition == null -> PidValue(
                        pid = pid,
                        name = "PID 0x%02X".format(pid),
                        value = null,
                        unit = "raw",
                        raw = payload.copyOf(),
                        formatted = Hex.encode(payload),
                    )
                    payload.size < definition.bytes -> null
                    else -> ObdPids.decode(pid, payload)
                }
            }
        return if (dtc == null && values.isEmpty()) null else FreezeFrame(dtc, values)
    }

    /**
     * The PIDs the selected freeze frame advertises. Mode 02 uses the same
     * 32-bit bitmap layout as mode 01, starting at PID 00.
     */
    suspend fun supportedFreezeFramePids(frame: Int = 0): Set<Int> {
        val supported = sortedSetOf<Int>()
        var base = 0x00
        var mask = readMode02Bitmap(frame, base)
        while (mask != null && mask and 1 != 0) {
            supported.addAll(ObdPids.supportedPids(base, mask))
            base += 0x20
            mask = readMode02Bitmap(frame, base)
        }
        if (mask != null) supported.addAll(ObdPids.supportedPids(base, mask))
        return supported
    }

    private suspend fun readMode02Bitmap(frame: Int, base: Int): Int? =
        readMode02Payload(frame, base)?.takeIf { it.size >= 4 }?.let { readInt(it, 0) }

    /**
     * The OBD MIDs advertised by every answering ECU. Each ECU's bitmap is
     * walked independently through pages 00, 20, 40 and so on. Mode 06's CAN
     * record layout is not applicable to legacy K-line/J1850 buses.
     */
    suspend fun supportedMode06Mids(): Set<Int> {
        if (!canBus) return emptySet()
        val supported = sortedSetOf<Int>()
        val firstAnswers = mode06BitmapAnswers(0x00)
        for (first in firstAnswers) {
            var base = 0x00
            var answer: EcuAnswer? = first
            while (answer != null && base <= 0xE0) {
                val current = answer
                val mask = readInt(current.payload, 2)
                // Bit zero opens the next bitmap page; it is not a test MID.
                val pageMids = ObdPids.supportedPids(base, mask).filter { it and 0x1F != 0 }
                supported.addAll(pageMids)
                if (mask and 1 == 0) break
                base += 0x20
                answer = mode06BitmapAnswers(base).firstOrNull { it.ecuId == current.ecuId }
            }
        }
        return supported
    }

    private suspend fun mode06BitmapAnswers(base: Int): List<EcuAnswer> =
        mode06Request("06%02X".format(base)).answersWithService(0x46).filter {
            it.payload.size >= 6 && (it.payload[1].toInt() and 0xFF) == base
        }

    /**
     * Mode 06: on-board monitoring test results for one OBD MID, merged across
     * ECUs. The record shape is `46 <OBDMID> <TID> <UAS> <value> <min> <max>`
     * and one answer may hold several TIDs.
     */
    suspend fun mode06Tests(obdMid: Int): List<Mode06Result> {
        require(obdMid in 0..0xFF) { "OBD MID out of range: $obdMid" }
        if (!canBus) return emptyList()
        val answers = mode06Request("06%02X".format(obdMid)).answersWithService(0x46).filter {
            it.payload.size >= 2 && (it.payload[1].toInt() and 0xFF) == obdMid
        }
        return answers.flatMap { answer ->
            ObdDecode.mode06(answer.payload, answer.ecuId).map {
                Mode06Result(
                    obdMid = it.obdMid,
                    tid = it.tid,
                    unitAndScaleId = it.unitAndScaleId,
                    testValue = it.testValue,
                    minLimit = it.minLimit,
                    maxLimit = it.maxLimit,
                    ecuId = it.ecuId,
                    raw = it.raw,
                )
            }
        }
    }

    /**
     * Mode 09: VIN, calibration IDs, CVNs and the ECU name.
     *
     * PID 00 is read first so unsupported information types are never asked
     * for. On a legacy bus the message-count PID is read before the data, and
     * the multi-message answer gets a longer timeout.
     */
    suspend fun vehicleInfo(): VehicleInfo {
        val supported = mode09SupportedTypes() ?: return VehicleInfo(
            vin = null,
            vinEcuId = null,
            calibrationIds = emptyList(),
            calibrationVerificationNumbers = emptyList(),
            ecuName = null,
            supportedInfoTypes = emptySet(),
            readFailed = true,
        )
        val timeout = if (canBus) DEFAULT_TIMEOUT_MS else LEGACY_TIMEOUT_MS
        val vin = if (0x02 in supported) vinFromChunks(mode09Chunks(0x02, timeout)) else null
        return VehicleInfo(
            vin = vin?.vin,
            vinEcuId = vin?.ecuId,
            calibrationIds = if (0x04 in supported) {
                mode09Chunks(0x04, timeout).flatMap { ObdDecode.calibrationIds(listOf(it.chunk)) }
            } else {
                emptyList()
            },
            calibrationVerificationNumbers = if (0x06 in supported) {
                mode09Chunks(0x06, timeout).flatMap { ObdDecode.calibrationVerificationNumbers(listOf(it.chunk)) }
            } else {
                emptyList()
            },
            ecuName = if (0x0A in supported) {
                val chunks = mode09Chunks(0x0A, timeout)
                val preferred = chunks.filter { it.ecuId == preferredEcu }
                (preferred.ifEmpty { chunks }).firstNotNullOfOrNull { ObdDecode.ecuName(listOf(it.chunk)) }
            } else {
                null
            },
            supportedInfoTypes = supported,
        )
    }

    private fun vinOf(chunks: List<ByteArray>) = ObdDecode.vin(chunks)

    private data class Chunk(val ecuId: String?, val sequence: Int, val chunk: ByteArray)
    private data class VinAnswer(val vin: String, val ecuId: String?)

    /** Chooses one coherent VIN answer instead of concatenating different ECUs. */
    private fun vinFromChunks(chunks: List<Chunk>): VinAnswer? {
        val candidates = chunks.groupBy { it.ecuId }.mapNotNull { (ecuId, answers) ->
            // A single CAN response may already contain the full VIN; legacy
            // answers arrive as numbered chunks that must be joined per ECU.
            val complete = answers.firstNotNullOfOrNull { answer ->
                vinOf(listOf(answer.chunk))?.let { VinAnswer(it, ecuId) }
            }
            if (complete != null) return@mapNotNull complete
            val ordered = answers.sortedBy { it.sequence }.map { it.chunk }
            vinOf(ordered)?.let { VinAnswer(it, ecuId) }
        }
        return candidates.firstOrNull { it.ecuId == preferredEcu } ?: candidates.firstOrNull()
    }

    /**
     * The information types the car advertises, from the `0900` bitmap.
     *
     * PID 00 carries no item-count byte: `49 00` is followed by the four
     * bitmap bytes directly, so the bitmap is payload[2..5]. The preferred ECU
     * is chosen the same way as the live values, because the VIN and the
     * identity items are read from that module and its bitmap is the one that
     * describes them.
     */
    private suspend fun mode09SupportedTypes(): Set<Int>? {
        val answers = request("0900").answersWithService(0x49)
            .filter { it.payload.size >= 6 && (it.payload[1].toInt() and 0xFF) == 0x00 }
        val answer = answers.firstOrNull { it.ecuId == preferredEcu } ?: answers.firstOrNull()
            ?: return null
        val bitmap = answer.payload.copyOfRange(2, 6)
        val types = sortedSetOf<Int>()
        for (bit in 0 until 32) {
            if (readInt(bitmap, 0) shr (31 - bit) and 1 == 1) types.add(bit + 1)
        }
        return types.ifEmpty { DEFAULT_INFO_TYPES }
    }

    /**
     * Collects the answers of one mode 09 information type.
     *
     * On CAN the adapter reassembles the whole multi-frame message, so one
     * answer holds every item. On a legacy bus each message carries one item
     * and arrives as its own answer; the count PID says how many to expect.
     */
    private suspend fun mode09Chunks(pid: Int, timeoutMs: Long): List<Chunk> {
        if (!canBus) {
            val expected = mode09MessageCount(pid, timeoutMs)
            if (expected > 0) {
                return readLegacyMode09(pid, expected, timeoutMs)
            }
        }
        val answers = request("09%02X".format(pid), timeoutMs).answersWithService(0x49)
        val chunks = answers.mapNotNull { chunkOf(it, pid) }
        return if (canBus) chunks else orderLegacyChunks(chunks)
    }

    private suspend fun readLegacyMode09(pid: Int, expected: Int, timeoutMs: Long): List<Chunk> {
        val answers = request("09%02X".format(pid), timeoutMs).answersWithService(0x49)
        return orderLegacyChunks(answers.mapNotNull { chunkOf(it, pid) }, expected)
    }

    private fun orderLegacyChunks(chunks: List<Chunk>, expectedPerEcu: Int = Int.MAX_VALUE): List<Chunk> =
        // Message numbers belong to one ECU's answer. Keep each ECU separate
        // and order its chunks by that number instead of relying on arrival order.
        chunks.groupBy { it.ecuId }
            .values
            .flatMap { group -> group.sortedBy { it.sequence }.take(expectedPerEcu) }

    private fun chunkOf(answer: EcuAnswer, pid: Int): Chunk? {
        val data = ObdDecode.mode09Items(answer.payload, pid) ?: return null
        val sequence = answer.payload.getOrNull(2)?.toInt()?.and(0xFF) ?: 0
        return Chunk(answer.ecuId, sequence, data)
    }

    private suspend fun mode09MessageCount(pid: Int, timeoutMs: Long): Int {
        val countPid = ObdDecode.InfoType.values().firstOrNull { it.pid == pid }?.countPid ?: return 0
        val answers = request("09%02X".format(countPid), timeoutMs).answersWithService(0x49)
        val answer = answers.firstOrNull { it.ecuId == preferredEcu } ?: answers.firstOrNull() ?: return 0
        val item = ObdDecode.mode09Items(answer.payload, countPid) ?: return 0
        return item.firstOrNull()?.toInt()?.and(0xFF) ?: 0
    }

    // --------------------------------------------------------- plumbing ----

    /** Unlike a clean NO DATA answer, transport and adapter failures must reach the UI. */
    private suspend fun mode06Request(text: String): AssembledResponse {
        val result = session.sendRaw(text)
        if (result.timedOut) error("Mode 06 request $text timed out")
        if (result.unsupported) error("The adapter does not support mode 06 request $text")
        val response = ResponseAssembler.assemble(result.lines, bus)
        val failure = response.status.firstOrNull { line ->
            val status = line.text.uppercase()
            status != "NO DATA" && status != "OK" && !status.startsWith("SEARCHING")
        }
        if (failure != null) error("Mode 06 request $text failed: ${failure.text}")
        if (!response.hasAnswer && response.rejected.isNotEmpty()) {
            error("Mode 06 request $text was rejected: ${response.rejected.first().reason ?: "invalid response"}")
        }
        return response
    }

    /** Sends one request and assembles the answer for the active bus. */
    private suspend fun request(text: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): AssembledResponse {
        val slow = timeoutMs > DEFAULT_TIMEOUT_MS
        if (slow) session.raiseTimeout()
        try {
            val result = session.sendRaw(text, timeoutMs)
            if (result.unsupported) return AssembledResponse.EMPTY
            return ResponseAssembler.assemble(result.lines, bus)
        } finally {
            if (slow) withContext(NonCancellable) { session.restoreDefaultTimeout() }
        }
    }

    /** Sends one PID request and returns the data bytes after service and PID. */
    private suspend fun readPidPayload(mode: Int, pid: Int): ByteArray? {
        val answers = request("%02X%02X".format(mode, pid and 0xFF)).answersWithService(mode + 0x40).filter {
            it.payload.size >= 2 && (it.payload[1].toInt() and 0xFF) == (pid and 0xFF)
        }
        val chosen = answers.firstOrNull { it.ecuId == preferredEcu } ?: answers.firstOrNull() ?: return null
        return ObdDecode.stripEcho(chosen.payload, 2)
    }

    /** Sends a UDS ReadDataByIdentifier request and returns the DID's data bytes. */
    private suspend fun readUdsPayload(did: Int): ByteArray? {
        val answers = request("22%04X".format(did)).answersWithService(0x62).filter {
            it.payload.size >= 3 &&
                (it.payload[1].toInt() and 0xFF) == (did ushr 8 and 0xFF) &&
                (it.payload[2].toInt() and 0xFF) == (did and 0xFF)
        }
        val chosen = answers.firstOrNull { it.ecuId == preferredEcu } ?: answers.firstOrNull() ?: return null
        return chosen.payload.copyOfRange(3, chosen.payload.size)
    }

    /** Sends "02 <pid> <frame>" and returns the data bytes after the echo. */
    private suspend fun readMode02Payload(frame: Int, pid: Int): ByteArray? {
        val answers = request("02%02X%02X".format(pid and 0xFF, frame and 0xFF)).answersWithService(0x42).filter {
            it.payload.size >= 3 &&
                (it.payload[1].toInt() and 0xFF) == (pid and 0xFF) &&
                (it.payload[2].toInt() and 0xFF) == (frame and 0xFF)
        }
        val chosen = answers.firstOrNull { it.ecuId == preferredEcu } ?: answers.firstOrNull() ?: return null
        return ObdDecode.stripEcho(chosen.payload, 3)
    }

    private fun AssembledResponse.answersWithService(service: Int): List<EcuAnswer> =
        answers.filter { it.payload.isNotEmpty() && (it.payload[0].toInt() and 0xFF) == service }

    private fun decodeDtcPair(bytes: ByteArray): Dtc? {
        if (bytes.size < 2) return null
        val high = bytes[0].toInt() and 0xFF
        val low = bytes[1].toInt() and 0xFF
        if (high == 0 && low == 0) return null
        return Dtc(ObdPids.decodeDtc(high, low))
    }

    private fun readInt(bytes: ByteArray, offset: Int): Int {
        if (offset + 3 >= bytes.size) return 0
        return ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
    }

    companion object {
        /** The ECU live values are read from when it answers: the engine. */
        const val DEFAULT_ECU = "7E8"

        const val DEFAULT_TIMEOUT_MS = 2_000L

        /** Legacy multi-message reads (mode 09) need longer than the default. */
        const val LEGACY_TIMEOUT_MS = 5_000L

        /** Pair-PID numbers worth probing in a freeze frame. */
        private val FREEZE_FRAME_PIDS =
            listOf(0x02, 0x03, 0x04, 0x05, 0x0B, 0x0C, 0x0D, 0x0F, 0x10, 0x11, 0x1F, 0x21)

        /** Mode 09 information types assumed when PID 00 cannot be read. */
        private val DEFAULT_INFO_TYPES = setOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x09, 0x0A)
    }
}
