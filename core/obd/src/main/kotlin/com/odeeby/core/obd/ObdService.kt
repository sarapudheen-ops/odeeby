package com.odeeby.core.obd

/**
 * Read-only SAE J1979 requests for one connection. A preferred ECU is a
 * preference, not attribution: each PID and readiness result names its actual
 * source. Codes and Mode 06 results keep every responding module.
 */
class ObdService(
    private val session: AdapterSession,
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
        val ecuId: String? = null,
    )

    data class Problem(val request: String, val reason: String)

    val sessionId: Long get() = session.id
    val isConnected: Boolean get() = session.isOpen
    private val problems = linkedMapOf<String, Problem>()
    val lastProblem: Problem? get() = synchronized(problems) { problems.values.lastOrNull() }

    fun problemFor(request: String): Problem? = synchronized(problems) { problems[request] }

    fun readProblems(): List<Problem> = synchronized(problems) { problems.values.toList() }

    private fun record(text: String, issues: List<ReadIssue>) {
        synchronized(problems) {
            problems.remove(text)
            if (issues.isNotEmpty()) problems[text] = Problem(text, issues.joinToString("; ") { it.detail })
        }
    }

    private suspend fun request(text: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): ObdReply {
        val reply = ObdReply.parse(session.readObd(text, timeoutMs), session.activeBus)
        record(text, reply.issues)
        return reply
    }

    /** Use a stable fallback even if modules answer in a different order. */
    private fun choose(answers: List<EcuAnswer>): EcuAnswer? =
        answers.firstOrNull { it.ecuId == preferredEcu } ?: answers.minByOrNull { it.ecuId.orEmpty() }

    suspend fun readPid(pid: Int): PidValue? {
        if (pid !in ObdPids.mode01) return null
        val answer = choose(request("01%02X".format(pid)).answers) ?: return null
        return ObdPids.parseResponse(answer.payload)?.copy(ecuId = answer.ecuId)
    }

    suspend fun readPids(pids: List<Int>): List<PidValue> = pids.mapNotNull { readPid(it) }

    suspend fun status(): StatusReport? {
        val chosen = choose(request("0101").answers) ?: return null
        val decoded = ObdDecode.readiness(chosen.payload.copyOfRange(2, 6)) ?: return null
        return StatusReport(
            milOn = decoded.milOn,
            dtcCount = decoded.dtcCount,
            monitors = decoded.monitors.map { ReadinessMonitor(it.name, it.supported, it.complete) },
            ecuId = chosen.ecuId,
            raw = decoded.raw,
        )
    }

    /** List-only conveniences for callers interested in records, not counts. */
    suspend fun storedDtcs(): List<Dtc> = readCodes(CodeMode.STORED).codes
    suspend fun pendingDtcs(): List<Dtc> = readCodes(CodeMode.PENDING).codes
    suspend fun permanentDtcs(): List<Dtc> = readCodes(CodeMode.PERMANENT).codes

    suspend fun readCodes(mode: CodeMode): CodeRead {
        val reply = request(mode.request)
        val codes = mutableListOf<Dtc>()
        val responders = mutableSetOf<String?>()
        val issues = reply.issues.toMutableList()
        for (answer in reply.answers) {
            val can = answer.framing == BusFraming.CAN
            val decoded = ObdDecode.dtcs(answer.payload, answer.ecuId, can, mode.service)
            when {
                answer.framing == BusFraming.UNSPECIFIED -> issues += ReadIssue(ReadState.MALFORMED, "Unknown code framing", answer.ecuId)
                decoded.malformed != null -> issues += ReadIssue(ReadState.MALFORMED, decoded.malformed, answer.ecuId)
                can && answer.ecuId in responders -> issues += ReadIssue(ReadState.MALFORMED, "Conflicting code replies", answer.ecuId)
                else -> {
                    responders.add(answer.ecuId)
                    codes += decoded.codes.map { Dtc(it.code, it.ecuId) }
                }
            }
        }
        record(mode.request, issues)
        return CodeRead(mode, codes.distinctBy { it.code to it.ecuId }, responders, issues)
    }

    /** The last bit announces another page, not a sensor/test. Never wrap E0 to 00. */
    private suspend fun bitmapPages(mode: Int, frame: Int? = null): Map<String?, Set<Int>> {
        val supported = linkedMapOf<String?, MutableSet<Int>>()
        var expected: Set<String?>? = null
        for (base in 0..0xE0 step 0x20) {
            val text = "%02X%02X".format(mode, base) + (frame?.let { "%02X".format(it) } ?: "")
            val reply = request(text)
            val next = mutableSetOf<String?>()
            val eligible = expected
            val missing = eligible.orEmpty() - reply.answers.map { it.ecuId }.toSet()
            if (missing.isNotEmpty()) {
                record(text, reply.issues + missing.map { ReadIssue(ReadState.NO_DATA, "Missing continuation page", it) })
            }
            for (answer in reply.answers) {
                if (eligible != null && answer.ecuId !in eligible) continue
                val mask = bitmap(answer)
                val ids = ObdPids.supportedPids(base, mask)
                supported.getOrPut(answer.ecuId) { sortedSetOf() }.addAll(ids.filter { it % 0x20 != 0 })
                if (mask and 1 != 0) next += answer.ecuId
            }
            if (next.isEmpty()) break
            if (base == 0xE0) record(text, reply.issues + ReadIssue(ReadState.MALFORMED, "Continuation past the final page"))
            expected = next
        }
        return supported
    }

    private fun bitmap(answer: EcuAnswer): Int =
        answer.payload.takeLast(4).fold(0) { mask, byte -> (mask shl 8) or (byte.toInt() and 0xFF) }

    suspend fun supportedPids(): Set<Int> = bitmapPages(0x01).values.flatten().toSortedSet()

    suspend fun supportedFreezeFramePids(frame: Int = 0): Set<Int> {
        require(frame in 0..255)
        return bitmapPages(0x02, frame).values.flatten().toSortedSet()
    }

    /** A frame belongs to the module that supplied its triggering DTC. */
    suspend fun freezeFrame(frame: Int = 0): FreezeFrame? {
        require(frame in 0..255)
        val pages = bitmapPages(0x02, frame)
        val cause = choose(
            request("0202%02X".format(frame)).answers.filter {
                it.ecuId != null && (it.payload[3].toInt() != 0 || it.payload[4].toInt() != 0)
            },
        ) ?: return null
        val dtc = Dtc(ObdPids.decodeDtc(cause.payload[3].toInt() and 0xFF, cause.payload[4].toInt() and 0xFF), cause.ecuId)
        val values = pages[cause.ecuId].orEmpty().filterNot { it == 0x02 }.mapNotNull { pid ->
            val text = "02%02X%02X".format(pid, frame)
            val reply = request(text)
            val answer = reply.answers.firstOrNull { it.ecuId == cause.ecuId }
            if (answer == null) {
                record(text, reply.issues + ReadIssue(ReadState.NO_DATA, "No matching freeze frame", cause.ecuId))
                return@mapNotNull null
            }
            val data = answer.payload.copyOfRange(3, answer.payload.size)
            val value = ObdPids.decode(pid, data) ?: PidValue(pid, "PID 0x%02X".format(pid), null, "raw", data, Hex.encode(data))
            value.copy(ecuId = cause.ecuId)
        }
        return FreezeFrame(dtc, values)
    }

    suspend fun supportedMode06Mids(): Set<Int> = bitmapPages(0x06).values.flatten().toSortedSet()

    suspend fun mode06Tests(obdMid: Int): List<Mode06Result> {
        require(obdMid in 1..255 && obdMid % 0x20 != 0) { "Expected a test MID, not a bitmap page" }
        return request("06%02X".format(obdMid)).answers.flatMap { answer ->
            ObdDecode.mode06(answer.payload, answer.ecuId).map {
                Mode06Result(it.obdMid, it.tid, it.unitAndScaleId, it.testValue, it.minLimit, it.maxLimit, it.ecuId, it.raw)
            }
        }
    }

    /**
     * Read only advertised Mode 09 items. The selected source supplies its own
     * mask, counts, VIN and calibration records; never concatenate ECUs. VINs
     * from other responding modules are checked for conflicts.
     */
    suspend fun vehicleInfo(onProgress: (VehicleInfo) -> Unit = {}): VehicleInfo {
        val masks = request("0900").answers
        val selected = choose(masks) ?: return VehicleInfo(null, null, emptyList(), emptyList(), null, emptySet())
        val supported = ObdPids.supportedPids(0, bitmap(selected)).toSet()
        val source = selected.ecuId
        val legacy = selected.framing == BusFraming.LEGACY
        var info = VehicleInfo(null, null, emptyList(), emptyList(), null, supported, source)
        val advertised = ObdDecode.InfoType.entries.filter { it.pid in supported && (!legacy || it.countPid in supported) }
        for (type in advertised) {
            val items = identityItems(type, legacy)
            val data = items[source] ?: continue
            info = when (type) {
                ObdDecode.InfoType.VIN -> {
                    val vins = items.values.mapNotNull { ObdDecode.vin(listOf(it)) }.distinct()
                    val vin = ObdDecode.vin(listOf(data))
                    if (vins.size == 1 && vin != null) {
                        info.copy(vin = vin, vinEcuId = source)
                    } else {
                        record("0902", listOf(ReadIssue(ReadState.MALFORMED, "Conflicting or invalid VIN replies")))
                        info
                    }
                }
                ObdDecode.InfoType.CALIBRATION_ID -> info.copy(calibrationIds = ObdDecode.calibrationIds(listOf(data)).distinct())
                ObdDecode.InfoType.CALIBRATION_VERIFICATION -> info.copy(
                    calibrationVerificationNumbers = ObdDecode.calibrationVerificationNumbers(listOf(data)).distinct(),
                )
                ObdDecode.InfoType.ECU_NAME -> info.copy(ecuName = ObdDecode.ecuName(listOf(data)))
            }
            onProgress(info)
        }
        return info
    }

    private suspend fun identityItems(type: ObdDecode.InfoType, legacy: Boolean): Map<String?, ByteArray> {
        val timeout = if (legacy) LEGACY_TIMEOUT_MS else DEFAULT_TIMEOUT_MS
        val counts = if (legacy) {
            request("09%02X".format(type.countPid), timeout).answers.groupBy { it.ecuId }
        } else {
            emptyMap()
        }
        val text = "09%02X".format(type.pid)
        val reply = request(text, timeout)
        val issues = reply.issues.toMutableList()
        val items = mutableMapOf<String?, ByteArray>()
        for ((ecu, group) in reply.answers.groupBy { it.ecuId }) {
            val count = counts[ecu]?.singleOrNull()?.payload?.get(2)?.toInt()?.and(0xFF)
            val bytes = if (legacy) legacyItems(group, count) else canItems(group, type)
            if (bytes == null || bytes.size % itemSize(type, legacy) != 0) {
                issues += ReadIssue(ReadState.MALFORMED, "Invalid item count, length or sequence", ecu)
            } else {
                items[ecu] = bytes
            }
        }
        record(text, issues)
        return items
    }

    private fun canItems(group: List<EcuAnswer>, type: ObdDecode.InfoType): ByteArray? {
        val answer = group.singleOrNull() ?: return null
        val count = answer.payload[2].toInt() and 0xFF
        if (type == ObdDecode.InfoType.VIN && count != 1) return null
        val data = ObdDecode.mode09Items(answer.payload, type.pid) ?: return null
        return data.takeIf { it.size == count * itemSize(type, legacy = false) }
    }

    private fun legacyItems(group: List<EcuAnswer>, count: Int?): ByteArray? {
        if (count == null || count != group.size) return null
        val data = ByteArray(4 * count)
        for ((index, answer) in group.withIndex()) {
            val bytes = answer.payload
            if (bytes.size != 7 || bytes[2].toInt() and 0xFF != index + 1) return null
            bytes.copyInto(data, index * 4, 3)
        }
        return data
    }

    private fun itemSize(type: ObdDecode.InfoType, legacy: Boolean): Int = when (type) {
        ObdDecode.InfoType.VIN -> if (legacy) 20 else 17
        ObdDecode.InfoType.CALIBRATION_ID -> 16
        ObdDecode.InfoType.CALIBRATION_VERIFICATION -> 4
        ObdDecode.InfoType.ECU_NAME -> 20
    }

    companion object {
        const val DEFAULT_ECU = "7E8"
        const val DEFAULT_TIMEOUT_MS = 2_000L
        const val LEGACY_TIMEOUT_MS = 5_000L
    }
}
