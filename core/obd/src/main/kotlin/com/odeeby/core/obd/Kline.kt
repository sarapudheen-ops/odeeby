package com.odeeby.core.obd

/**
 * ISO 9141-2 / ISO 14230-4 (KWP2000) framing and checksum.
 *
 * K-line is a single-wire UART bus with a checksum byte and optional header.
 * ISO 9141-2 uses a simple additive checksum; KWP2000 uses the same sum but
 * adds format/length bytes. Timing (P1-P4) is handled by the adapter, not
 * here, but the framing must match what the ECU expects.
 */
object KlineFraming {

    enum class Format(val headerBytes: Int) {
        /** ISO 9141-2: no header, length implied by data. */
        ISO_9141(0),

        /** KWP2000 with physical addressing: format, target, source. */
        KWP_3_BYTE_HEADER(3),

        /** KWP2000 with format + target only. */
        KWP_2_BYTE_HEADER(2),

        /** KWP2000 with format only. */
        KWP_1_BYTE_HEADER(1),
    }

    /** Additive 8-bit checksum used by ISO 9141-2 and KWP2000. */
    fun checksum(bytes: ByteArray): Byte {
        var sum = 0
        for (b in bytes) sum = (sum + (b.toInt() and 0xFF)) and 0xFF
        return sum.toByte()
    }

    /** Appends the additive checksum byte. */
    fun withChecksum(bytes: ByteArray): ByteArray {
        var sum = 0
        for (b in bytes) sum = (sum + (b.toInt() and 0xFF)) and 0xFF
        return bytes + sum.toByte()
    }

    fun verifyChecksum(frame: ByteArray): Boolean {
        if (frame.size < 2) return false
        val expected = frame.last().toInt() and 0xFF
        var sum = 0
        for (index in 0 until frame.size - 1) sum = (sum + (frame[index].toInt() and 0xFF)) and 0xFF
        return expected == sum
    }

    /** Builds a KWP2000 physical request frame with checksum. */
    fun kwpRequest(
        target: Int,
        source: Int,
        payload: ByteArray,
        includeLength: Boolean = true,
    ): ByteArray {
        require(target in 0..0xFF && source in 0..0xFF)
        require(payload.size in 1..0x3F) { "KWP short header requires 1 to 63 payload bytes" }
        // The old boolean selects physical vs functional addressing, not
        // whether length can be omitted: both short formats carry length.
        val format = if (includeLength) 0x80 else 0xC0
        val header = byteArrayOf((format or payload.size).toByte(), target.toByte(), source.toByte())
        return withChecksum(header + payload)
    }

    /** Builds an ISO 9141-2 request with the standard 5-baud init address. */
    fun iso9141Request(payload: ByteArray): ByteArray = withChecksum(payload)

    /**
     * Parses a K-line response frame: validates checksum and strips header and
     * checksum. Returns null on bad checksum or malformed length.
     */
    fun parseResponse(frame: ByteArray, format: Format): ByteArray? {
        if (frame.size < format.headerBytes + 2) return null
        if (!verifyChecksum(frame)) return null
        val payloadStart = format.headerBytes
        val payloadEnd = frame.size - 1
        // This codec implements only the short length form. A zero length
        // means an additional length byte, not an empty message.
        if (format != Format.ISO_9141 && (frame[0].toInt() and 0x3F) != payloadEnd - payloadStart) return null
        return frame.copyOfRange(payloadStart, payloadEnd)
    }
}

/** KWP2000 service IDs used by the app. */
enum class KwpService(val id: Int, val label: String) {
    START_DIAGNOSTIC_SESSION(0x10, "StartDiagnosticSession"),
    ECU_RESET(0x11, "ECUReset"),
    CLEAR_DIAGNOSTIC_INFORMATION(0x14, "ClearDiagnosticInformation"),
    READ_DTC_BY_STATUS(0x18, "ReadDTCByStatus"),
    READ_ECU_IDENTIFICATION(0x1A, "ReadECUIdentification"),
    READ_DATA_BY_LOCAL_IDENTIFIER(0x21, "ReadDataByLocalIdentifier"),
    READ_DATA_BY_IDENTIFIER(0x22, "ReadDataByIdentifier"),
    SECURITY_ACCESS(0x27, "SecurityAccess"),
    WRITE_DATA_BY_IDENTIFIER(0x2E, "WriteDataByIdentifier"),
    INPUT_OUTPUT_CONTROL(0x30, "InputOutputControlByLocalIdentifier"),
    START_ROUTINE_BY_LOCAL_IDENTIFIER(0x31, "StartRoutineByLocalIdentifier"),
    STOP_ROUTINE_BY_LOCAL_IDENTIFIER(0x32, "StopRoutineByLocalIdentifier"),
    REQUEST_ROUTINE_RESULTS(0x33, "RequestRoutineResultsByLocalIdentifier"),
    REQUEST_DOWNLOAD(0x34, "RequestDownload"),
    TRANSFER_DATA(0x36, "TransferData"),
    WRITE_DATA_BY_LOCAL_IDENTIFIER(0x3B, "WriteDataByLocalIdentifier"),
    TESTER_PRESENT(0x3E, "TesterPresent"),
    ;

    companion object {
        fun fromId(id: Int): KwpService? = entries.firstOrNull { it.id == id }
    }
}

/** 5-baud init address for a given ECU. Common addresses per brand. */
object KlineInitAddresses {
    const val OBD_FUNCTIONAL = 0x33
    const val ENGINE_DEFAULT = 0x10
    const val TOYOTA_ENGINE = 0x10
    const val NISSAN_ENGINE = 0x10
    const val VAG_ENGINE = 0x01
    const val BMW_ENGINE = 0x12
    const val MERCEDES_ENGINE = 0x33

    fun forBrand(brand: String): Int = when (brand.lowercase()) {
        "vw", "audi", "skoda", "seat", "volkswagen" -> VAG_ENGINE
        "bmw", "mini" -> BMW_ENGINE
        "mercedes", "mercedes-benz" -> MERCEDES_ENGINE
        "toyota", "lexus" -> TOYOTA_ENGINE
        "nissan", "infiniti" -> NISSAN_ENGINE
        else -> OBD_FUNCTIONAL
    }
}

sealed interface KwpResponse {
    data class Positive(val service: KwpService?, val data: ByteArray) : KwpResponse {
        override fun equals(other: Any?): Boolean =
            other is Positive && service == other.service && data.contentEquals(other.data)

        override fun hashCode(): Int = 31 * (service?.hashCode() ?: 0) + data.contentHashCode()
    }

    data class Negative(val service: KwpService?, val errorCode: Int, val message: String) : KwpResponse

    data class Raw(val bytes: ByteArray) : KwpResponse {
        override fun equals(other: Any?): Boolean =
            other is Raw && bytes.contentEquals(other.bytes)

        override fun hashCode(): Int = bytes.contentHashCode()
    }
}

object KwpCodec {

    fun parse(payload: ByteArray): KwpResponse {
        if (payload.isEmpty()) return KwpResponse.Raw(payload)
        val first = payload[0].toInt() and 0xFF
        if (first == 0x7F) {
            if (payload.size != 3) return KwpResponse.Raw(payload)
            val service = KwpService.fromId(payload[1].toInt() and 0xFF)
            val error = payload[2].toInt() and 0xFF
            return KwpResponse.Negative(service, error, kwpError(error))
        }
        val service = KwpService.fromId(first - 0x40) ?: return KwpResponse.Raw(payload)
        return KwpResponse.Positive(service, payload.copyOfRange(1, payload.size))
    }

    fun kwpError(code: Int): String = when (code) {
        0x10 -> "General reject"
        0x11 -> "Service not supported"
        0x12 -> "Sub-function not supported"
        0x21 -> "Busy, repeat request"
        0x22 -> "Conditions not correct"
        0x23 -> "Routine not complete"
        0x31 -> "Request out of range"
        0x33 -> "Security access denied"
        0x35 -> "Invalid key"
        0x36 -> "Exceeded number of attempts"
        0x78 -> "Response pending"
        0x7E -> "Sub-function not supported in active session"
        0x7F -> "Service not supported in active session"
        0x80 -> "Service not supported in active diagnostic mode"
        else -> "KWP error 0x${Integer.toHexString(code)}"
    }

    fun readEcuIdentification(localId: Int = 0x9B): ByteArray =
        byteArrayOf(KwpService.READ_ECU_IDENTIFICATION.id.toByte(), localId.toByte())

    fun readDataByLocalIdentifier(localId: Int): ByteArray =
        byteArrayOf(KwpService.READ_DATA_BY_LOCAL_IDENTIFIER.id.toByte(), localId.toByte())

    fun readDataByIdentifier(did: Int): ByteArray =
        byteArrayOf(
            KwpService.READ_DATA_BY_IDENTIFIER.id.toByte(),
            (did ushr 8).toByte(),
            (did and 0xFF).toByte(),
        )

    fun startSession(mode: Int): ByteArray =
        byteArrayOf(KwpService.START_DIAGNOSTIC_SESSION.id.toByte(), mode.toByte())

    fun testerPresent(): ByteArray = byteArrayOf(KwpService.TESTER_PRESENT.id.toByte(), 0x01)
}
