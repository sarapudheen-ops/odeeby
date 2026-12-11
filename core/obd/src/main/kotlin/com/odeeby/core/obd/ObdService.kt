package com.odeeby.core.obd

/**
 * Read-only OBD-II (SAE J1979) interrogation built on a live [AdapterSession].
 *
 * Every method here is a *read*. Clearing codes is a write and lives behind
 * [SafetyGate]; this class has no code path that can change the car.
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
        val layoutKnown: Boolean,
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
    )

    /**
     * One raw request and the bytes that came back.
     *
     * [payload] excludes the positive-response service and the request's own
     * echo bytes, so it is exactly what a conversion should read.
     */
    data class RawAnswer(
        val request: String,
        val header: String?,
        val ecuId: String?,
        val payload: ByteArray,
    ) {
        override fun equals(other: Any?): Boolean = this === other
        override fun hashCode(): Int = System.identityHashCode(this)
    }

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

    // ------------------------------------------------------------- PIDs ----

    /** Reads the advertised live-data PID bitmaps. */
    suspend fun supportedPids(): Set<Int> = supportedBitmapPages(mode = 0x01)

    /**
     * Walks the supported-PID bitmaps of a mode.
     *
     * Mode 02 is deliberately not offered here: PID 00 in mode 02 is the
     * freeze-frame DTC, not a supported-PID bitmap, so asking for it would
     * corrupt the answer.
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

    /**
     * Sends one raw hex request and returns the data bytes of the answer.
     *
     * This is the only entry point a catalog PID uses, because a profile's
     * `cmd` is a bare request such as `220105` rather than a mode-01 PID
     * number. It is still read-only by construction: the request must pass
     * [CommandBlocklist], which refuses anything outside the read services, and
     * the answer must carry the matching positive response service.
     *
     * [header] is the profile's stored transmit header, applied for this one
     * request only; the adapter is put back to a neutral state afterwards so a
     * later read on another module is not silently addressed to this one.
     * Returns null when the car does not answer or the request is refused.
     */
    suspend fun readRawRequest(command: String, header: String? = null): RawAnswer? {
        val request = command.trim().uppercase().replace(" ", "")
        val refusal = checkReadable(request)
        if (refusal != null) {
            lastProblem = Problem(request, refusal)
            return null
        }
        val appliedHeader = header?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
        if (appliedHeader != null) session.setHeader(appliedHeader)
        try {
            return askRaw(request, appliedHeader)
        } finally {
            if (appliedHeader != null) session.restoreNeutralState()
        }
    }

    /** Why [request] may not be sent, or null when it is a plain read. */
    private fun checkReadable(request: String): String? = when {
        request.isEmpty() -> "The request is empty."
        request.length < 2 || request.take(2).toIntOrNull(16) == null -> "The request is not hex."
        !CommandBlocklist.isReadOnlyService(request.take(2)) -> "That request is not a read-only service."
        CommandBlocklist.isBlocked(request) -> CommandBlocklist.reasonFor(request)
        else -> null
    }

    /** Sends [request] and keeps the answer from the preferred ECU. */
    private suspend fun askRaw(request: String, appliedHeader: String?): RawAnswer? {
        val service = request.take(2).toInt(16)
        val answers = request(request).answersWithService(service + 0x40)
        val chosen = answers.firstOrNull { it.ecuId == preferredEcu } ?: answers.firstOrNull() ?: return null
        val payload = ObdDecode.stripEcho(chosen.payload, 2) ?: return null
        return RawAnswer(request, appliedHeader, chosen.ecuId, payload)
    }

    /**
     * One raw request and the bytes that came back.
     *
     * [payload] excludes the positive-response service and the request's own
     * echo bytes, so it is exactly what a conversion should read.
     */
    data class RawAnswer(
        val request: String,
        val header: String?,
        val ecuId: String?,
        val payload: ByteArray,
    ) {
        override fun equals(other: Any?): Boolean = this === other
        override fun hashCode(): Int = System.identityHashCode(this)
    }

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

    // ------------------------------------------------------------- PIDs ----

    /** Reads the advertised live-data PID bitmaps. */
    suspend fun supportedPids(): Set<Int> = supportedBitmapPages(mode = 0x01)

    /**
     * Walks the supported-PID bitmaps of a mode.
     *
     * Mode 02 is deliberately not offered here: PID 00 in mode 02 is the
     * freeze-frame DTC, not a supported-PID bitmap, so asking for it would
     * corrupt the answer.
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

    /**
     * Sends one raw hex request and returns the data bytes of the answer.
     *
     * This is the only entry point a catalog PID uses, because a profile's
     * `cmd` is a bare request such as `220105` rather than a mode-01 PID
     * number. It is still read-only by construction: the request must pass
     * [CommandBlocklist], which refuses anything outside the read services, and
     * the answer must carry the matching positive response service.
     *
     * [header] is the profile's stored transmit header, applied for this one
     * request only; the adapter is put back to a neutral state afterwards so a
     * later read on another module is not silently addressed to this one.
     * Returns null when the car does not answer or the request is refused.
     */
    suspend fun readRawRequest(command: String, header: String? = null): RawAnswer? {
        val request = command.trim().uppercase().replace(" ", "")
        if (request.isEmpty()) return null
        val service = request.take(2).toIntOrNull(16) ?: return null
        if (!CommandBlocklist.isReadOnlyService(request.take(2))) {
            lastProblem = Problem(request, "That request is not a read-only service.")
            return null
        }
        if (CommandBlocklist.isBlocked(request)) {
            lastProblem = Problem(request, CommandBlocklist.reasonFor(request))
            return null
        }
        val appliedHeader = header?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
        if (appliedHeader != null) session.setHeader(appliedHeader)
        try {
            val answers = request(request).answersWithService(service + 0x40)
            val chosen = answers.firstOrNull { it.ecuId == preferredEcu } ?: answers.firstOrNull() ?: return null
            val payload = ObdDecode.stripEcho(chosen.payload, 2) ?: return null
            return RawAnswer(request, appliedHeader, chosen.ecuId, payload)
        } finally {
            if (appliedHeader != null) session.restoreNeutralState()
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
        val answers = request("0101").answersWithService(0x41)
        val chosen = answers.firstOrNull { it.ecuId == preferredEcu } ?: answers.firstOrNull() ?: return null
        val statusBytes = ObdDecode.stripEcho(chosen.payload, 2) ?: return null
        val decoded = ObdDecode.readiness(statusBytes) ?: return null
        return StatusReport(
            milOn = decoded.milOn,
            dtcCount = decoded.dtcCount,
            monitors = decoded.monitors.map { ReadinessMonitor(it.name, it.supported, it.complete) },
            layoutKnown = decoded.layoutKnown,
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
        val answers = request(request).answersWithService(service)
        val codes = mutableListOf<Dtc>()
        var problem: Problem? = null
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
     * Mode 02 is addressed as "02 <frame> <pid>", so the echo to strip is
     * three bytes, not the two used by the live-data modes.
     */
    suspend fun freezeFrame(frame: Int = 0): FreezeFrame? {
        val header = readMode02Payload(frame, 0x00) ?: return null
        val dtc = decodeDtcPair(header)
        val values = FREEZE_FRAME_PIDS.mapNotNull { pid ->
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
        return FreezeFrame(dtc, values)
    }

    /**
     * The OBD MIDs this car advertises for mode 06, read from the `0600`
     * bitmap. Mode 06 uses the same 32-bit supported-PID layout as mode 01,
     * but the bits name MIDs rather than PIDs.
     */
    suspend fun supportedMode06Mids(): Set<Int> {
        // The answer is "46 <32-bit MID bitmap>": one echo byte, then the mask.
        val mask = request("0600").answersWithService(0x46).firstOrNull()?.let { answer ->
            answer.payload.copyOfRange(1, answer.payload.size).takeIf { it.size >= 4 }?.let { readInt(it, 0) }
        } ?: return emptySet()
        return ObdPids.supportedPids(0x00, mask).toSet()
    }

    /**
     * Mode 06: on-board monitoring test results for one OBD MID, merged across
     * ECUs. The record shape is `46 <OBDMID> <TID> <UAS> <value> <min> <max>`
     * and one answer may hold several TIDs.
     */
    suspend fun mode06Tests(obdMid: Int): List<Mode06Result> {
        val answers = request("06%02X".format(obdMid)).answersWithService(0x46)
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
        val supported = mode09SupportedTypes()
        val timeout = if (canBus) DEFAULT_TIMEOUT_MS else LEGACY_TIMEOUT_MS
        val vinChunks = if (0x02 in supported) mode09Chunks(0x02, timeout) else emptyList()
        val vinAnswer = vinChunks.firstOrNull { it.ecuId != null && vinOf(listOf(it.chunk)) != null }
        return VehicleInfo(
            vin = vinOf(vinChunks.map { it.chunk }),
            vinEcuId = vinAnswer?.ecuId,
            calibrationIds = if (0x04 in supported) {
                ObdDecode.calibrationIds(mode09Chunks(0x04, timeout).map { it.chunk })
            } else {
                emptyList()
            },
            calibrationVerificationNumbers = if (0x06 in supported) {
                ObdDecode.calibrationVerificationNumbers(mode09Chunks(0x06, timeout).map { it.chunk })
            } else {
                emptyList()
            },
            ecuName = if (0x0A in supported) {
                ObdDecode.ecuName(mode09Chunks(0x0A, timeout).map { it.chunk })
            } else {
                null
            },
            supportedInfoTypes = supported,
        )
    }

    private fun vinOf(chunks: List<ByteArray>) = ObdDecode.vin(chunks)

    private data class Chunk(val ecuId: String?, val chunk: ByteArray)

    private suspend fun mode09SupportedTypes(): Set<Int> {
        val answer = request("0900").firstWithService(0x49) ?: return DEFAULT_INFO_TYPES
        val item = ObdDecode.mode09Items(answer.payload, 0x00) ?: return DEFAULT_INFO_TYPES
        if (item.size < 4) return DEFAULT_INFO_TYPES
        val types = sortedSetOf<Int>()
        for (bit in 0 until 32) {
            if (readInt(item, 0) shr (31 - bit) and 1 == 1) types.add(bit + 1)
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
        return answers.mapNotNull { answer ->
            ObdDecode.mode09Items(answer.payload, pid)?.let { Chunk(answer.ecuId, it) }
        }
    }

    private suspend fun readLegacyMode09(pid: Int, expected: Int, timeoutMs: Long): List<Chunk> {
        val answers = request("09%02X".format(pid), timeoutMs).answersWithService(0x49)
        // One request can return every numbered message, so take the first
        // `expected` good ones in arrival order and stop asking.
        return answers.mapNotNull { answer ->
            ObdDecode.mode09Items(answer.payload, pid)?.let { Chunk(answer.ecuId, it) }
        }.take(expected)
    }

    private suspend fun mode09MessageCount(pid: Int, timeoutMs: Long): Int {
        val countPid = ObdDecode.InfoType.values().firstOrNull { it.pid == pid }?.countPid ?: return 0
        val answer = request("09%02X".format(countPid), timeoutMs).firstWithService(0x49) ?: return 0
        val item = ObdDecode.mode09Items(answer.payload, countPid) ?: return 0
        return item.firstOrNull()?.toInt()?.and(0xFF) ?: 0
    }

    // --------------------------------------------------------- plumbing ----

    /** Sends one request and assembles the answer for the active bus. */
    private suspend fun request(text: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): AssembledResponse {
        val slow = timeoutMs > DEFAULT_TIMEOUT_MS
        if (slow) session.raiseTimeout()
        val result = session.sendRaw(text, timeoutMs)
        if (slow) session.restoreDefaultTimeout()
        if (result.unsupported) return AssembledResponse.EMPTY
        return ResponseAssembler.assemble(result.lines, bus)
    }

    /** Sends one PID request and returns the data bytes after service and PID. */
    private suspend fun readPidPayload(mode: Int, pid: Int): ByteArray? {
        val answers = request("%02X%02X".format(mode, pid and 0xFF)).answersWithService(mode + 0x40)
        val chosen = answers.firstOrNull { it.ecuId == preferredEcu } ?: answers.firstOrNull() ?: return null
        return ObdDecode.stripEcho(chosen.payload, 2)
    }

    /** Sends "02 <frame> <pid>" and returns the data bytes after the echo. */
    private suspend fun readMode02Payload(frame: Int, pid: Int): ByteArray? {
        val answers = request("02%02X%02X".format(frame and 0xFF, pid and 0xFF)).answersWithService(0x42)
        val chosen = answers.firstOrNull { it.ecuId == preferredEcu } ?: answers.firstOrNull() ?: return null
        return ObdDecode.stripEcho(chosen.payload, 3)
    }

    private fun AssembledResponse.answersWithService(service: Int): List<EcuAnswer> =
        answers.filter { it.payload.isNotEmpty() && (it.payload[0].toInt() and 0xFF) == service }

    private fun AssembledResponse.firstWithService(service: Int): EcuAnswer? =
        answersWithService(service).firstOrNull()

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
