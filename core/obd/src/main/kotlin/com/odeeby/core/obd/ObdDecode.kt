package com.odeeby.core.obd

/**
 * Pure decoders for the read-only OBD-II services.
 *
 * Kept apart from [ObdService] (which owns the session) so every rule here is
 * testable from verbatim adapter captures, and so the shapes that differ
 * between CAN and the legacy protocols are stated in one place.
 */
object ObdDecode {

    /** One monitor's readiness state, as the ECU reports it. */
    data class Monitor(val name: String, val supported: Boolean, val complete: Boolean)

    /**
     * Mode 01 PID 01 decoded with the J1979 layout.
     *
     * Byte B reports the continuous monitors twice: bits 0-2 say which are
     * supported (1 = supported) and bits 4-6 say whether they have completed
     * since the codes were cleared (0 = complete, 1 = not complete). Bit 3
     * selects the C/D table (0 = spark, 1 = compression) and bit 7 is
     * reserved, so neither is read here.
     *
     * There is no "unknown layout" outcome. An earlier revision bailed out
     * when byte A's DTC count and byte B's support bits looked contradictory;
     * those are unrelated fields, so the test produced false failures and was
     * removed. A payload that reaches here is always decoded with this layout.
     */
    data class Readiness(
        val milOn: Boolean,
        val dtcCount: Int,
        val monitors: List<Monitor>,
        val raw: ByteArray,
    )

    /** Returns null when the payload is too short to be a status answer. */
    fun readiness(payload: ByteArray): Readiness? {
        if (payload.size < 4) return null
        val a = payload[0].toInt() and 0xFF
        val b = payload[1].toInt() and 0xFF
        val c = payload[2].toInt() and 0xFF
        val d = payload[3].toInt() and 0xFF
        val compression = b and 0x08 != 0
        val monitors = buildList {
            // Low nibble = supported, high nibble = ready. A monitor that is
            // not supported is never claimed complete.
            add(continuousMonitor("Misfire", b, 0x01, 0x10))
            add(continuousMonitor("Fuel System", b, 0x02, 0x20))
            add(continuousMonitor("Components", b, 0x04, 0x40))
            val table = if (compression) COMPRESSION_MONITORS else SPARK_MONITORS
            table.forEachIndexed { bit, name ->
                if (name == null) return@forEachIndexed
                val available = c and (1 shl bit) != 0
                val complete = d and (1 shl bit) == 0
                add(Monitor(name, available, available && complete))
            }
        }
        return Readiness(
            milOn = a and 0x80 != 0,
            dtcCount = a and 0x7F,
            monitors = monitors,
            raw = payload.copyOfRange(0, 4),
        )
    }

    private fun continuousMonitor(name: String, b: Int, supportedBit: Int, readyBit: Int): Monitor {
        val supported = (b and supportedBit) != 0
        return Monitor(name, supported, supported && (b and readyBit) == 0)
    }

    /** Bit -> monitor name for a spark-ignition engine, C/D bytes. */
    private val SPARK_MONITORS: List<String?> = listOf(
        "Catalyst",
        "Heated Catalyst",
        "Evaporative System",
        "Secondary Air",
        "Gasoline Particulate Filter",
        "Oxygen Sensor",
        "Oxygen Sensor Heater",
        "EGR and/or VVT",
    )

    /** Bit -> monitor name for a compression-ignition engine, C/D bytes. */
    private val COMPRESSION_MONITORS: List<String?> = listOf(
        "NMHC Catalyst",
        "NOx/SCR Aftertreatment",
        null,
        "Boost Pressure",
        null,
        "Exhaust Gas Sensor",
        "PM Filter",
        "EGR and/or VVT",
    )

    /**
     * Drops the echoed request bytes from a data answer, e.g. "41 0C" for a
     * live value or "42 00 0C" for a freeze frame. Null when the answer is
     * shorter than its own echo, which means it carries no data.
     */
    fun stripEcho(payload: ByteArray, echoBytes: Int): ByteArray? {
        if (payload.size <= echoBytes) return null
        return payload.copyOfRange(echoBytes, payload.size)
    }

    // ------------------------------------------------------------- codes ---

    /** One decoded diagnostic trouble code, with the ECU that reported it. */
    data class ReportedDtc(val code: String, val ecuId: String?) {
        /** P = powertrain, C = chassis, B = body, U = network. */
        val system: Char get() = code.firstOrNull() ?: '?'
    }

    /** A codes answer that could not be read safely. */
    data class DtcDecode(val codes: List<ReportedDtc>, val malformed: String?)

    /**
     * Decodes the payload of a mode 03, 07 or 0A answer. [service] is the
     * answer's service id: 0x43 for stored, 0x47 for pending and 0x4A for
     * permanent codes. Any other first byte is rejected rather than guessed at.
     *
     * CAN carries `<service> <count> <pairs>`; the legacy protocols carry
     * `<service> <pairs>` with no count and may use several messages per ECU.
     * The two shapes are told apart by parity of the byte count after the
     * service id: odd on CAN (count + whole pairs), even on legacy (whole pairs
     * only). The count and pair layout is the same for all three services.
     */
    fun dtcs(payload: ByteArray, ecuId: String?, canBus: Boolean, service: Int = 0x43): DtcDecode {
        if (payload.isEmpty() || (payload[0].toInt() and 0xFF) != service) {
            return DtcDecode(emptyList(), "not a codes answer")
        }
        val body = payload.copyOfRange(1, payload.size)
        // A legacy ECU with nothing to report answers with the service byte
        // alone ("48 6B 18 4A 15"). That is zero codes, not a malformed answer.
        if (body.isEmpty()) return DtcDecode(emptyList(), null)
        if (!canBus) {
            if (body.size % 2 != 0) return DtcDecode(emptyList(), "legacy codes answer has an odd byte count")
            return DtcDecode(decodePairs(body, ecuId), null)
        }
        return decodeCanDtcs(body, ecuId)
    }

    private fun decodeCanDtcs(body: ByteArray, ecuId: String?): DtcDecode {
        if (body.size % 2 != 1) return DtcDecode(emptyList(), "CAN codes answer has no count byte")
        val declared = body[0].toInt() and 0xFF
        val pairs = body.copyOfRange(1, body.size)
        val decoded = decodePairs(pairs, ecuId)
        if (decoded.size != declared) {
            return DtcDecode(
                emptyList(),
                "CAN codes answer declares $declared DTCs but contains ${decoded.size} valid codes",
            )
        }
        return DtcDecode(decoded, null)
    }

    private fun decodePairs(pairs: ByteArray, ecuId: String?): List<ReportedDtc> {
        val codes = mutableListOf<ReportedDtc>()
        var index = 0
        while (index + 1 < pairs.size) {
            val high = pairs[index].toInt() and 0xFF
            val low = pairs[index + 1].toInt() and 0xFF
            if (high != 0 || low != 0) codes.add(ReportedDtc(ObdPids.decodeDtc(high, low), ecuId))
            index += 2
        }
        return codes
    }

    // ------------------------------------------------------------- mode 06 -

    data class TestResult(
        val obdMid: Int,
        val tid: Int,
        val unitAndScaleId: Int,
        val testValue: Int,
        val minLimit: Int,
        val maxLimit: Int,
        val ecuId: String?,
        val raw: ByteArray,
    )

    /**
     * Decodes the CAN response `46` followed by 9-byte records.
     *
     * Each record repeats the OBDMID:
     * `<OBDMID> <TID> <UAS> <value:2> <min:2> <max:2>`. The service byte is
     * sent once, so a second TID starts at byte 10, not byte 9. A trailing
     * partial record is ignored rather than shifting the next one.
     */
    fun mode06(payload: ByteArray, ecuId: String?): List<TestResult> {
        if (payload.size < 10 || (payload[0].toInt() and 0xFF) != 0x46) return emptyList()
        val results = mutableListOf<TestResult>()
        var offset = 1
        while (offset + 9 <= payload.size) {
            val record = payload.copyOfRange(offset, offset + 9)
            results.add(
                TestResult(
                    obdMid = record[0].toInt() and 0xFF,
                    tid = record[1].toInt() and 0xFF,
                    unitAndScaleId = record[2].toInt() and 0xFF,
                    testValue = u16(record, 3),
                    minLimit = u16(record, 5),
                    maxLimit = u16(record, 7),
                    ecuId = ecuId,
                    raw = record,
                ),
            )
            offset += 9
        }
        return results
    }

    // ------------------------------------------------------------- mode 09 -

    /** Mode 09 information types, with the legacy message-count PID. */
    enum class InfoType(val pid: Int, val countPid: Int, val label: String) {
        VIN(0x02, 0x01, "VIN"),
        CALIBRATION_ID(0x04, 0x03, "Calibration ID"),
        CALIBRATION_VERIFICATION(0x06, 0x05, "Calibration verification number"),
        ECU_NAME(0x0A, 0x09, "ECU name"),
    }

    /**
     * Data items of one mode 09 answer.
     *
     * CAN: `49 <pid> <count> <data>` and the adapter reassembles multi-frame
     * answers, so one answer holds everything. Legacy: each message is
     * `49 <pid> <n> <data>` and several arrive per info type.
     *
     * PID 00 is the exception: it reports the supported-information-type
     * bitmap and carries no item-count byte, so the bitmap starts immediately
     * after the PID (`49 00 <4 bitmap bytes>`). Stripping a count byte there
     * (or refusing an answer shorter than three bytes) leaves three fifths of
     * the bitmap, so the caller's four-byte check always failed and every car
     * fell back to the assumed type list.
     */
    fun mode09Items(payload: ByteArray, pid: Int): ByteArray? {
        if (payload.size < 2) return null
        if ((payload[0].toInt() and 0xFF) != 0x49) return null
        if ((payload[1].toInt() and 0xFF) != pid) return null
        val skip = if (pid == 0x00) 2 else 3
        if (payload.size <= skip) return null
        return payload.copyOfRange(skip, payload.size)
    }

    /**
     * VIN from all the answers of one request. Leading 0x00 padding is
     * stripped, and the result must be exactly 17 ASCII alphanumerics;
     * anything else is null rather than a half-string.
     */
    fun vin(chunks: List<ByteArray>): String? {
        val bytes = chunks.fold(ByteArray(0)) { acc, chunk -> acc + chunk }
        val trimmed = bytes.dropWhile { it.toInt() == 0 }
        val text = trimmed.takeIf { it.size >= 17 }?.take(17)?.toByteArray()?.decodeToString()
        return text?.takeIf { it.length == 17 && it.all { c -> c.isLetterOrDigit() && c.code < 0x80 } }
    }

    /** Calibration IDs: 16-byte items, trailing NULs trimmed. */
    fun calibrationIds(chunks: List<ByteArray>): List<String> {
        val bytes = chunks.fold(ByteArray(0)) { acc, chunk -> acc + chunk }
        if (bytes.isEmpty()) return emptyList()
        return bytes.toList().chunked(16).mapNotNull { item ->
            val text = item.toByteArray().decodeToString().trimEnd('\u0000')
            text.takeIf { it.isNotBlank() && it.all { c -> c.code in 0x20..0x7E } }
        }
    }

    /** Calibration verification numbers: 4-byte items shown as hex. */
    fun calibrationVerificationNumbers(chunks: List<ByteArray>): List<String> {
        val bytes = chunks.fold(ByteArray(0)) { acc, chunk -> acc + chunk }
        if (bytes.isEmpty()) return emptyList()
        return bytes.toList().chunked(4).mapNotNull { item ->
            if (item.size < 4) null else Hex.encode(item.toByteArray())
        }
    }

    /** ECU name: printable text with fixed-field NUL padding removed. */
    fun ecuName(chunks: List<ByteArray>): String? {
        val bytes = chunks.fold(ByteArray(0)) { acc, chunk -> acc + chunk }
        val text = bytes.decodeToString().replace("\u0000", "").trim()
        return text.takeIf { it.isNotEmpty() && it.all { c -> c.code in 0x20..0x7E } }
    }

    private fun u16(bytes: ByteArray, offset: Int): Int {
        if (offset + 1 >= bytes.size) return 0
        return ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
    }
}
