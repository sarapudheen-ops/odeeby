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

    /**
     * Mode 01 PID 01: MIL state, DTC count and readiness.
     *
     * Only the three monitors whose bits are unambiguous across J1979
     * revisions are named: misfire, fuel system and components. The supported
     * bits are in B and the incomplete bits in C. Other monitors differ by
     * standard revision, so their raw bytes are kept and not guessed at.
     */
    suspend fun status(): StatusReport? {
        val payload = readPidPayload(0x01, 0x01) ?: return null
        if (payload.size < 4) return null
        val a = payload[0].toInt() and 0xFF
        val b = payload[1].toInt() and 0xFF
        val c = payload[2].toInt() and 0xFF
        // Common (compression-ignition) layouts put bits 0-2 in A; the
        // spark-ignition layout puts them in B. A generic reader must not
        // pretend to know which engine it is talking to, so it tries both.
        // The low nibble of C says whether the whole test set is complete; the
        // per-monitor "incomplete" bits live in D. Bit 0 of C clear means the
        // ECU has finished its tests, not that one particular monitor has.
        val testSetIncomplete = c and 0x0F != 0
        val monitors = listOf(
            readiness("Misfire", supportedOr(b, a, 0x01), incomplete = testSetIncomplete),
            readiness("Fuel system", supportedOr(b, a, 0x02), incomplete = testSetIncomplete),
            readiness("Components", supportedOr(b, a, 0x04), incomplete = testSetIncomplete),
        )
        return StatusReport(
            milOn = a and 0x80 != 0,
            dtcCount = a and 0x7F,
            monitors = monitors,
            raw = payload.copyOfRange(0, 4),
        )
    }

    /** A monitor bit is supported when either candidate layout has it set. */
    private fun supportedOr(primary: Int, fallback: Int, bit: Int): Boolean =
        primary and bit != 0 || fallback and bit != 0

    private fun readiness(name: String, supported: Boolean, incomplete: Boolean) =
        ReadinessMonitor(name = name, supported = supported, complete = !incomplete)

    /** Mode 03: stored emission codes. */
    suspend fun storedDtcs(): List<Dtc> = readDtcMode(0x03)

    /** Mode 07: pending codes for the current drive cycle. */
    suspend fun pendingDtcs(): List<Dtc> = readDtcMode(0x07)

    /** Mode 0A: permanent codes. They clear themselves when the ECU is ready. */
    suspend fun permanentDtcs(): List<Dtc> = readDtcMode(0x0A)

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
            // Freeze-frame PIDs are the mode 01 PIDs; a PID that has no
            // definition is still shown as raw bytes rather than dropped.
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
        if (payload.size < 4) return emptyList()
        // Byte 0 is the answered service, byte 1 the count, then pairs.
        val bodies = (2 until payload.size).map { payload[it].toInt() and 0xFF }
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

    /** Sends "02 <frame> <pid>" and returns the data bytes after the echo. */
    private suspend fun readMode02Payload(frame: Int, pid: Int): ByteArray? {
        val request = "02%02X%02X".format(frame and 0xFF, pid and 0xFF)
        val result = session.sendRaw(request)
        if (result.timedOut || result.unsupported) return null
        val payload = payloadAfter(result.lines, 0x42, countBytes = 3)
        if (payload.size <= 3) return null
        return payload.copyOfRange(3, payload.size)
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
        val joined = lines.asSequence()
            .mapNotNull { AdapterLine.payload(it) }
            .firstOrNull { it.size > countBytes && (it[0].toInt() and 0xFF) == expectedService }
        return joined ?: ByteArray(0)
    }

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
        private val FREEZE_FRAME_PIDS =
            listOf(0x02, 0x03, 0x04, 0x05, 0x0B, 0x0C, 0x0D, 0x0F, 0x10, 0x11, 0x1F, 0x21)
    }
}
