package com.odeeby.core.obd

/**
 * Read-only OBD-II (SAE J1979) interrogation built on top of a live
 * [AdapterSession].
 *
 * Every method here is a *read*. Clearing codes is a write and lives in M6
 * behind [SafetyGate]; this class has no code path that can change the car.
 *
 * Responses are parsed from what the adapter actually printed, including the
 * multi-line CAN form where each line is one frame. Unknown PIDs and unknown
 * DTCs are surfaced raw rather than guessed.
 */
class ObdService(private val session: AdapterSession) {

    data class Dtc(val code: String) {
        /** P = powertrain, C = chassis, B = body, U = network. */
        val system: Char get() = code.firstOrNull() ?: '?'
    }

    data class ReadinessMonitor(val name: String, val supported: Boolean, val complete: Boolean)

    data class StatusReport(
        val milOn: Boolean,
        val dtcCount: Int,
        val monitors: List<ReadinessMonitor>,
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
    )

    data class VehicleInfo(
        val vin: String?,
        val calibrationIds: List<String>,
        val calibrationVerificationNumbers: List<String>,
        val ecuName: String?,
    )

    /** Reads the advertised PID bitmaps for [mode] (0x01 live, 0x02 freeze frame). */
    suspend fun supportedPids(mode: Int = 0x01): Set<Int> {
        val supported = sortedSetOf<Int>()
        var base = 0x00
        var mask = readPidBitmap(mode, base)
        // The last bit of a bitmap announces a further page.
        while (mask != null && mask and 1 != 0) {
            supported.addAll(ObdPids.supportedPids(base, mask))
            base += 0x20
            mask = readPidBitmap(mode, base)
        }
        if (mask != null) supported.addAll(ObdPids.supportedPids(base, mask))
        return supported
    }

    /** Reads the 32-bit supported-PID bitmap at [base], or null if unanswered. */
    private suspend fun readPidBitmap(mode: Int, base: Int): Int? =
        readPidPayload(mode, base)?.takeIf { it.size >= 4 }?.let { readInt(it, 0) }

    /** Reads one live value. Null when the car does not answer this PID. */
    suspend fun readPid(pid: Int): PidValue? {
        val definition = ObdPids.mode01[pid] ?: return null
        val payload = readPidPayload(0x01, pid) ?: return null
        if (payload.size < definition.bytes) return null
        return ObdPids.decode(pid, payload)
    }

    /** Reads several PIDs in order, skipping the ones the car does not answer. */
    suspend fun readPids(pids: List<Int>): List<PidValue> = pids.mapNotNull { readPid(it) }

    /** Mode 01 PID 01: MIL state, DTC count and monitor readiness. */
    suspend fun status(): StatusReport? {
        val payload = readPidPayload(0x01, 0x01) ?: return null
        if (payload.size < 4) return null
        val a = payload[0].toInt() and 0xFF
        val b = payload[1].toInt() and 0xFF
        val c = payload[2].toInt() and 0xFF
        val d = payload[3].toInt() and 0xFF
        // Bit set in A means "supported", bit set in B/C/D means "not complete".
        val monitors = listOf(
            ReadinessMonitor("Misfire", a and 0x01 != 0, b and 0x01 == 0),
            ReadinessMonitor("Fuel system", a and 0x02 != 0, b and 0x02 == 0),
            ReadinessMonitor("Components", a and 0x04 != 0, b and 0x04 == 0),
            ReadinessMonitor("Catalyst", a and 0x08 != 0, c and 0x01 == 0),
            ReadinessMonitor("Heated catalyst", a and 0x10 != 0, c and 0x02 == 0),
            ReadinessMonitor("Evaporative system", a and 0x20 != 0, c and 0x04 == 0),
            ReadinessMonitor("Secondary air", a and 0x40 != 0, c and 0x08 == 0),
            ReadinessMonitor("O2 sensor", a and 0x80 != 0, c and 0x10 == 0),
            ReadinessMonitor("O2 sensor heater", b and 0x10 != 0, d and 0x01 == 0),
            ReadinessMonitor("EGR system", b and 0x20 != 0, d and 0x02 == 0),
        )
        return StatusReport(
            milOn = (payload[0].toInt() and 0x80) != 0,
            dtcCount = payload[1].toInt() and 0x7F,
            monitors = monitors,
            raw = payload,
        )
    }

    /** Mode 03: stored emission codes. */
    suspend fun storedDtcs(): List<Dtc> = readDtcMode(0x03)

    /** Mode 07: pending codes for the current drive cycle. */
    suspend fun pendingDtcs(): List<Dtc> = readDtcMode(0x07)

    /** Mode 0A: permanent codes. They clear themselves when the ECU is ready. */
    suspend fun permanentDtcs(): List<Dtc> = readDtcMode(0x0A)

    /**
     * Mode 02: the freeze frame behind a code. [frame] 0 gives the frame that
     * captured the stored code; 1..255 ask for a specific frame.
     */
    suspend fun freezeFrame(frame: Int = 0): FreezeFrame? {
        val header = readPidPayload(0x02, frame) ?: return null
        val dtc = decodeDtcPair(header.copyOfRange(0, minOf(2, header.size)))
        val values = FREEZE_FRAME_PIDS.mapNotNull { pid ->
            val definition = ObdPids.mode01[pid]
            // Mode 02 addressing is mode 02, frame number, then the PID.
            val payload = readPidPayload(0x02, (frame shl 8) or pid)
            val data = payload?.takeIf { definition != null && it.size >= definition.bytes }
            data?.let { ObdPids.decode(pid, it) }
        }
        return FreezeFrame(dtc, values)
    }

    /** Mode 06: on-board monitoring test results for one OBD MID. */
    suspend fun mode06Tests(obdMid: Int): List<Mode06Result> {
        val result = session.sendRaw("06%02X".format(obdMid))
        if (result.timedOut || result.unsupported) return emptyList()
        val payload = payloadAfter(result.lines, 0x46, countBytes = 2)
        if (payload.size < 8) return emptyList()
        val tests = mutableListOf<Mode06Result>()
        var offset = 2
        // A test record is TID, UAS, three two-byte fields.
        while (offset + 8 <= payload.size) {
            tests.add(
                Mode06Result(
                    obdMid = payload[0].toInt() and 0xFF,
                    tid = payload[offset].toInt() and 0xFF,
                    unitAndScaleId = payload[offset + 1].toInt() and 0xFF,
                    testValue = readShort(payload, offset + 2),
                    minLimit = readShort(payload, offset + 4),
                    maxLimit = readShort(payload, offset + 6),
                ),
            )
            offset += 8
        }
        return tests
    }

    /**
     * Mode 09: VIN, calibration IDs, CVNs and the ECU name.
     *
     * A mode 09 answer is "49 PID <count> <data>". Adapters reassemble the
     * multi-frame ISOTP transport for us, so one request per PID is enough; if
     * an adapter only returns part of the VIN, [vin] is null rather than a
     * half-string.
     */
    suspend fun vehicleInfo(): VehicleInfo {
        val vin = mode09Text(0x02)
        val calId = mode09Text(0x04)
        val cvn = mode09Bytes(0x06)?.let { Hex.encode(it) }
        return VehicleInfo(
            vin = vin?.takeIf { it.length == 17 && it.all { c -> c.isLetterOrDigit() } },
            calibrationIds = listOfNotNull(calId),
            calibrationVerificationNumbers = listOfNotNull(cvn),
            ecuName = mode09Text(0x0A),
        )
    }

    private suspend fun mode09Text(pid: Int): String? {
        val bytes = mode09Bytes(pid) ?: return null
        val text = bytes.decodeToString().trim().trimEnd('\u0000')
        return text.takeIf { it.isNotEmpty() && it.all { c -> c.code in 0x20..0x7E } }
    }

    private suspend fun mode09Bytes(pid: Int): ByteArray? {
        val result = session.sendRaw("09%02X".format(pid))
        if (result.timedOut || result.unsupported) return null
        val payload = payloadAfter(result.lines, 0x49, countBytes = 3)
        if (payload.size <= 3) return null
        return payload.copyOfRange(3, payload.size)
    }

    private suspend fun readDtcMode(mode: Int): List<Dtc> {
        val result = session.sendRaw("%02X".format(mode))
        if (result.timedOut || result.unsupported) return emptyList()
        // Modes 03/07/0A answer with a count byte, then two bytes per code.
        val payload = payloadAfter(result.lines, mode + 0x40, countBytes = 1)
        if (payload.size < 2) return emptyList()
        val bodies = (1 until payload.size).map { payload[it].toInt() and 0xFF }
        return decodeDtcPairs(bodies)
    }

    /** Sends one PID request and returns the data bytes after service and PID. */
    private suspend fun readPidPayload(mode: Int, pid: Int): ByteArray? {
        val request = "%02X%02X".format(mode, pid and 0xFF)
        val result = session.sendRaw(request)
        if (result.timedOut || result.unsupported) return null
        val payload = payloadAfter(result.lines, mode + 0x40, countBytes = 2)
        if (payload.size <= 2) return null
        return payload.copyOfRange(2, payload.size)
    }

    /**
     * Extracts the first data frame that starts with [expectedService] and is
     * longer than the echoed bytes.
     *
     * The adapter may print several ECUs; the first answering ECU wins, which
     * is what a generic read should do. Multi-frame answers arrive here already
     * reassembled by the adapter, so one line holds the whole message.
     */
    private fun payloadAfter(lines: List<String>, expectedService: Int, countBytes: Int): ByteArray {
        return lines.asSequence()
            .mapNotNull { hexOf(it) }
            .firstOrNull { it.size > countBytes && (it[0].toInt() and 0xFF) == expectedService }
            ?: ByteArray(0)
    }

    /**
     * Turns one printed line into bytes, dropping the CAN header the adapter
     * prints when headers are on: three hex digits for 11-bit CAN, eight for
     * 29-bit. A line with no header is used as-is.
     */
    internal fun hexOf(line: String): ByteArray? {
        val cleaned = line.replace(" ", "").replace(":", "").uppercase()
        if (cleaned.length < 4 || !cleaned.all { it.isHexDigit() }) return null
        val candidates = buildList {
            if (cleaned.length % 2 == 1) add(cleaned.drop(3))
            if (cleaned.length % 2 == 0 && cleaned.startsWith("18")) add(cleaned.drop(8))
            if (cleaned.length % 2 == 0) add(cleaned)
        }
        for (candidate in candidates) {
            if (candidate.length >= 2 && candidate.length % 2 == 0) {
                runCatching { Hex.decode(candidate) }.getOrNull()?.let { return it }
            }
        }
        return null
    }

    private fun Char.isHexDigit() = this in '0'..'9' || this in 'A'..'F'

    private fun decodeDtcPairs(bytes: List<Int>): List<Dtc> {
        val codes = mutableListOf<Dtc>()
        var index = 0
        while (index + 1 < bytes.size) {
            val a = bytes[index]
            val b = bytes[index + 1]
            if (a != 0 || b != 0) codes.add(Dtc(ObdPids.decodeDtc(a, b)))
            index += 2
        }
        return codes
    }

    private fun decodeDtcPair(bytes: ByteArray): Dtc? {
        if (bytes.size < 2) return null
        val a = bytes[0].toInt() and 0xFF
        val b = bytes[1].toInt() and 0xFF
        if (a == 0 && b == 0) return null
        return Dtc(ObdPids.decodeDtc(a, b))
    }

    private fun readShort(bytes: ByteArray, offset: Int): Int {
        if (offset + 1 >= bytes.size) return 0
        return ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
    }

    private fun readInt(bytes: ByteArray, offset: Int): Int {
        if (offset + 3 >= bytes.size) return 0
        return ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
    }

    companion object {
        /** Pair-PID numbers worth probing in a freeze frame. */
        private val FREEZE_FRAME_PIDS = listOf(0x04, 0x05, 0x0B, 0x0C, 0x0D, 0x0F, 0x10, 0x11, 0x21)
    }
}
