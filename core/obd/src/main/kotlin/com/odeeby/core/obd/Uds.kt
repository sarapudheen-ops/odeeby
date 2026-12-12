package com.odeeby.core.obd

/**
 * Unified Diagnostic Services (ISO 14229-1) over the adapter.
 *
 * This layer handles what every modern ECU requires: sessions, response
 * pending (7F xx 78), busy (21), NRC decoding, multi-frame reads and session
 * keepalive. It is read-first; write services are exposed only through the
 * safety-gated feature APIs in later milestones.
 */

enum class UdsService(val id: Int, val label: String) {
    DIAGNOSTIC_SESSION_CONTROL(0x10, "DiagnosticSessionControl"),
    ECU_RESET(0x11, "ECUReset"),
    CLEAR_DIAGNOSTIC_INFORMATION(0x14, "ClearDiagnosticInformation"),
    READ_DTC_INFORMATION(0x19, "ReadDTCInformation"),
    READ_DATA_BY_IDENTIFIER(0x22, "ReadDataByIdentifier"),
    READ_MEMORY_BY_ADDRESS(0x23, "ReadMemoryByAddress"),
    READ_SCALING_DATA_BY_IDENTIFIER(0x24, "ReadScalingDataByIdentifier"),
    SECURITY_ACCESS(0x27, "SecurityAccess"),
    COMMUNICATION_CONTROL(0x28, "CommunicationControl"),
    READ_DATA_BY_PERIODIC_IDENTIFIER(0x2A, "ReadDataByPeriodicIdentifier"),
    DYNAMICALLY_DEFINE_DATA_IDENTIFIER(0x2C, "DynamicallyDefineDataIdentifier"),
    WRITE_DATA_BY_IDENTIFIER(0x2E, "WriteDataByIdentifier"),
    INPUT_OUTPUT_CONTROL_BY_IDENTIFIER(0x2F, "InputOutputControlByIdentifier"),
    ROUTINE_CONTROL(0x31, "RoutineControl"),
    REQUEST_DOWNLOAD(0x34, "RequestDownload"),
    REQUEST_UPLOAD(0x35, "RequestUpload"),
    TRANSFER_DATA(0x36, "TransferData"),
    REQUEST_TRANSFER_EXIT(0x37, "RequestTransferExit"),
    WRITE_MEMORY_BY_ADDRESS(0x3D, "WriteMemoryByAddress"),
    TESTER_PRESENT(0x3E, "TesterPresent"),
    CONTROL_DTC_SETTING(0x85, "ControlDTCSetting"),
    ;

    companion object {
        fun fromId(id: Int): UdsService? = entries.firstOrNull { it.id == id }
    }
}

/** Negative Response Codes from ISO 14229-1. */
enum class Nrc(val code: Int, val description: String) {
    GENERAL_REJECT(0x10, "General reject"),
    SERVICE_NOT_SUPPORTED(0x11, "Service not supported"),
    SUB_FUNCTION_NOT_SUPPORTED(0x12, "Sub-function not supported"),
    INCORRECT_MESSAGE_LENGTH_OR_INVALID_FORMAT(0x13, "Incorrect message length or invalid format"),
    RESPONSE_TOO_LONG(0x14, "Response too long"),
    BUSY_REPEAT_REQUEST(0x21, "Busy, repeat request"),
    CONDITIONS_NOT_CORRECT(0x22, "Conditions not correct"),
    REQUEST_SEQUENCE_ERROR(0x24, "Request sequence error"),
    NO_RESPONSE_FROM_SUBNET_COMPONENT(0x25, "No response from subnet component"),
    FAILURE_PREVENTS_EXECUTION(0x26, "Failure prevents execution"),
    REQUEST_OUT_OF_RANGE(0x31, "Request out of range"),
    SECURITY_ACCESS_DENIED(0x33, "Security access denied"),
    AUTHENTICATION_REQUIRED(0x34, "Authentication required"),
    INVALID_KEY(0x35, "Invalid key"),
    EXCEEDED_NUMBER_OF_ATTEMPTS(0x36, "Exceeded number of attempts"),
    REQUIRED_TIME_DELAY_NOT_EXPIRED(0x37, "Required time delay not expired"),
    SECURE_DATA_TRANSMISSION_REQUIRED(0x38, "Secure data transmission required"),
    SECURE_DATA_TRANSMISSION_NOT_ALLOWED(0x39, "Secure data transmission not allowed"),
    SECURE_DATA_VERIFICATION_FAILED(0x3A, "Secure data verification failed"),
    UPLOAD_DOWNLOAD_NOT_ACCEPTED(0x70, "Upload/download not accepted"),
    TRANSFER_DATA_SUSPENDED(0x71, "Transfer data suspended"),
    GENERAL_PROGRAMMING_FAILURE(0x72, "General programming failure"),
    WRONG_BLOCK_SEQUENCE_COUNTER(0x73, "Wrong block sequence counter"),
    REQUEST_CORRECTLY_RECEIVED_RESPONSE_PENDING(0x78, "Response pending"),
    SUB_FUNCTION_NOT_SUPPORTED_IN_ACTIVE_SESSION(0x7E, "Sub-function not supported in active session"),
    SERVICE_NOT_SUPPORTED_IN_ACTIVE_SESSION(0x7F, "Service not supported in active session"),
    RPM_TOO_HIGH(0x81, "RPM too high"),
    RPM_TOO_LOW(0x82, "RPM too low"),
    ENGINE_IS_RUNNING(0x83, "Engine is running"),
    ENGINE_IS_NOT_RUNNING(0x84, "Engine is not running"),
    ENGINE_RUN_TIME_TOO_LOW(0x85, "Engine run time too low"),
    TEMPERATURE_TOO_HIGH(0x86, "Temperature too high"),
    TEMPERATURE_TOO_LOW(0x87, "Temperature too low"),
    VEHICLE_SPEED_TOO_HIGH(0x88, "Vehicle speed too high"),
    VEHICLE_SPEED_TOO_LOW(0x89, "Vehicle speed too low"),
    THROTTLE_PEDAL_TOO_HIGH(0x8A, "Throttle/pedal too high"),
    THROTTLE_PEDAL_TOO_LOW(0x8B, "Throttle/pedal too low"),
    TRANSMISSION_RANGE_NOT_IN_NEUTRAL(0x8C, "Transmission range not in neutral"),
    TRANSMISSION_RANGE_NOT_IN_GEAR(0x8D, "Transmission range not in gear"),
    BRAKE_SWITCHES_NOT_CLOSED(0x8F, "Brake switch(es) not closed"),
    SHIFTER_LEVER_NOT_IN_PARK(0x90, "Shifter lever not in park"),
    TORQUE_CONVERTER_CLUTCH_LOCKED(0x91, "Torque converter clutch locked"),
    VOLTAGE_TOO_HIGH(0x92, "Voltage too high"),
    VOLTAGE_TOO_LOW(0x93, "Voltage too low"),
    ;

    companion object {
        fun fromCode(code: Int): Nrc? = entries.firstOrNull { it.code == code }
        fun describe(code: Int): String = fromCode(code)?.description ?: "Unknown NRC 0x${Integer.toHexString(code)}"
    }
}

sealed interface UdsResponse {
    val service: UdsService?

    data class Positive(
        override val service: UdsService,
        val data: ByteArray,
    ) : UdsResponse {
        override fun equals(other: Any?): Boolean =
            other is Positive && service == other.service && data.contentEquals(other.data)

        override fun hashCode(): Int = 31 * service.hashCode() + data.contentHashCode()
    }

    data class Negative(
        override val service: UdsService?,
        val nrc: Nrc?,
        val rawNrc: Int,
        val responsePending: Boolean,
    ) : UdsResponse

    data class Raw(
        val bytes: ByteArray,
    ) : UdsResponse {
        override val service: UdsService? = null

        override fun equals(other: Any?): Boolean =
            other is Raw && bytes.contentEquals(other.bytes)

        override fun hashCode(): Int = bytes.contentHashCode()
    }

    data object Empty : UdsResponse {
        override val service: UdsService? = null
    }
}

object UdsCodec {

    /** Unknown SIDs, echoes and unverified shapes are raw evidence, not positive replies. */
    fun parse(payload: ByteArray, request: ByteArray? = null): UdsResponse {
        if (payload.isEmpty()) return UdsResponse.Empty
        val first = payload[0].toInt() and 0xFF
        if (first == 0x7F) return negative(payload, request)
        val service = UdsService.fromId(first - 0x40) ?: return UdsResponse.Raw(payload)
        if (request != null && request.firstOrNull() != service.id.toByte()) return UdsResponse.Raw(payload)
        val valid = when (service) {
            UdsService.READ_DATA_BY_IDENTIFIER -> payload.size >= 4 && echoes(payload, request, 2)
            UdsService.READ_DTC_INFORMATION -> validDtcReport(payload) && echoes(payload, request, 1)
            UdsService.TESTER_PRESENT -> payload.size == 2 && payload[1].toInt() == 0 && echoes(payload, request, 1)
            UdsService.DIAGNOSTIC_SESSION_CONTROL -> payload.size == 6 && echoes(payload, request, 1)
            else -> false // No verified decoder for this service yet.
        }
        if (!valid) return UdsResponse.Raw(payload)
        return UdsResponse.Positive(service, payload.copyOfRange(1, payload.size))
    }

    private fun negative(payload: ByteArray, request: ByteArray?): UdsResponse {
        if (payload.size != 3) return UdsResponse.Raw(payload)
        if (request != null && request.firstOrNull() != payload[1]) return UdsResponse.Raw(payload)
        val service = UdsService.fromId(payload[1].toInt() and 0xFF) ?: return UdsResponse.Raw(payload)
        val nrcCode = payload[2].toInt() and 0xFF
        val nrc = Nrc.fromCode(nrcCode)
        return UdsResponse.Negative(service, nrc, nrcCode, nrc == Nrc.REQUEST_CORRECTLY_RECEIVED_RESPONSE_PENDING)
    }

    private fun echoes(payload: ByteArray, request: ByteArray?, length: Int): Boolean =
        request == null || (1..length).all { request.getOrNull(it) == payload[it] }

    private fun validDtcReport(payload: ByteArray): Boolean = when (payload.getOrNull(1)?.toInt()) {
        0x01 -> payload.size == 6
        0x02, 0x0A -> payload.size >= 3 && (payload.size - 3) % 4 == 0
        else -> false
    }

    /** Builds a read-data-by-identifier request for one or more DIDs. */
    fun readDataByIdentifier(vararg dids: Int): ByteArray {
        require(dids.isNotEmpty()) { "At least one DID is required" }
        val out = mutableListOf<Byte>()
        out.add(UdsService.READ_DATA_BY_IDENTIFIER.id.toByte())
        for (did in dids) {
            require(did in 0..0xFFFF) { "DID out of range: $did" }
            out.add((did ushr 8).toByte())
            out.add((did and 0xFF).toByte())
        }
        return out.toByteArray()
    }

    fun diagnosticSessionControl(session: Int): ByteArray =
        byteArrayOf(UdsService.DIAGNOSTIC_SESSION_CONTROL.id.toByte(), session.toByte())

    fun testerPresent(): ByteArray = byteArrayOf(UdsService.TESTER_PRESENT.id.toByte(), 0x00)

    fun readDtcInformation(subFunction: Int, statusMask: Int = 0xFF): ByteArray =
        byteArrayOf(UdsService.READ_DTC_INFORMATION.id.toByte(), subFunction.toByte(), statusMask.toByte())

    fun clearDiagnosticInformation(group: Int = 0xFFFFFF): ByteArray =
        byteArrayOf(
            UdsService.CLEAR_DIAGNOSTIC_INFORMATION.id.toByte(),
            ((group ushr 16) and 0xFF).toByte(),
            ((group ushr 8) and 0xFF).toByte(),
            (group and 0xFF).toByte(),
        )

    fun securityAccess(subFunction: Int, data: ByteArray = ByteArray(0)): ByteArray =
        byteArrayOf(UdsService.SECURITY_ACCESS.id.toByte(), subFunction.toByte()) + data

    fun routineControl(subFunction: Int, routineId: Int, data: ByteArray = ByteArray(0)): ByteArray =
        byteArrayOf(
            UdsService.ROUTINE_CONTROL.id.toByte(),
            subFunction.toByte(),
            (routineId ushr 8).toByte(),
            (routineId and 0xFF).toByte(),
        ) + data

    fun ioControl(did: Int, control: Int, data: ByteArray = ByteArray(0)): ByteArray =
        byteArrayOf(
            UdsService.INPUT_OUTPUT_CONTROL_BY_IDENTIFIER.id.toByte(),
            (did ushr 8).toByte(),
            (did and 0xFF).toByte(),
            control.toByte(),
        ) + data

    fun writeDataByIdentifier(did: Int, data: ByteArray): ByteArray =
        byteArrayOf(
            UdsService.WRITE_DATA_BY_IDENTIFIER.id.toByte(),
            (did ushr 8).toByte(),
            (did and 0xFF).toByte(),
        ) + data

    fun ecuReset(resetType: Int): ByteArray =
        byteArrayOf(UdsService.ECU_RESET.id.toByte(), resetType.toByte())
}

/** Parsed DTC record from UDS 19 02 / 19 0A responses. */
data class UdsDtcRecord(
    val dtc: String,
    val rawDtc: Int,
    val status: Int,
    val failureType: Int? = null,
) {
    val statusFlags: DtcStatus get() = DtcStatus(status)
}

/** ISO 14229-1 DTC status byte. */
@JvmInline
value class DtcStatus(val byte: Int) {
    val testFailed: Boolean get() = byte and 0x01 != 0
    val testFailedThisOperationCycle: Boolean get() = byte and 0x02 != 0
    val pendingDtc: Boolean get() = byte and 0x04 != 0
    val confirmedDtc: Boolean get() = byte and 0x08 != 0
    val testNotCompletedSinceLastClear: Boolean get() = byte and 0x10 != 0
    val testFailedSinceLastClear: Boolean get() = byte and 0x20 != 0
    val testNotCompletedThisOperationCycle: Boolean get() = byte and 0x40 != 0
    val warningIndicatorRequested: Boolean get() = byte and 0x80 != 0

    override fun toString(): String = buildString {
        if (testFailed) append("testFailed ")
        if (testFailedThisOperationCycle) append("failedThisCycle ")
        if (pendingDtc) append("pending ")
        if (confirmedDtc) append("confirmed ")
        if (testNotCompletedSinceLastClear) append("notCompletedSinceClear ")
        if (testFailedSinceLastClear) append("failedSinceClear ")
        if (testNotCompletedThisOperationCycle) append("notCompletedThisCycle ")
        if (warningIndicatorRequested) append("warningIndicator")
    }.trim()
}

object UdsDtcParser {

    /**
     * Parses a 19 02 / 19 0A response, with or without the leading 0x59 SID.
     * A verified empty list still has a report type and status availability mask.
     * @throws IllegalArgumentException for incomplete or unrelated data.
     */
    fun parseDtcList(data: ByteArray): List<UdsDtcRecord> {
        val start = if (data.firstOrNull()?.toInt() == 0x59) 1 else 0
        val report = data.getOrNull(start)?.toInt()
        require(report == 0x02 || report == 0x0A) { "Expected a DTC list report" }
        var offset = start + 2
        require(data.size >= offset && (data.size - offset) % 4 == 0) { "Incomplete DTC list" }
        val records = mutableListOf<UdsDtcRecord>()
        // Each record is exactly four bytes: three DTC bytes then the
        // status-of-DTC byte. The DTC's low byte is its failure type byte.
        while (offset + 3 < data.size) {
            val b1 = data[offset].toInt() and 0xFF
            val b2 = data[offset + 1].toInt() and 0xFF
            val b3 = data[offset + 2].toInt() and 0xFF
            val raw = (b1 shl 16) or (b2 shl 8) or b3
            records.add(
                UdsDtcRecord(
                    dtc = decodeDtc(raw),
                    rawDtc = raw,
                    status = data[offset + 3].toInt() and 0xFF,
                    failureType = failureTypeByte(raw),
                ),
            )
            offset += 4
        }
        return records
    }

    /**
     * 3-byte UDS DTC -> P/C/B/U + four hex digits.
     *
     * The low byte is the failure type byte (FTB), not part of the displayed
     * DTC number. Example: bytes 01 42 11 -> "P0142" with FTB 0x11.
     */
    fun decodeDtc(raw: Int): String {
        val high = (raw ushr 16) and 0xFF
        val middle = (raw ushr 8) and 0xFF
        val first = when ((high ushr 6) and 0x03) {
            0 -> 'P'
            1 -> 'C'
            2 -> 'B'
            else -> 'U'
        }
        val digits = ((high and 0x3F) shl 8) or middle
        return "$first${digits.toString(16).uppercase().padStart(4, '0')}"
    }

    /** Failure type byte of a 3-byte UDS DTC. */
    fun failureTypeByte(raw: Int): Int = raw and 0xFF

    /** Snapshot record (19 04 / 19 06) header. Data interpretation is per-OEM. */
    fun parseSnapshotHeader(data: ByteArray): SnapshotHeader? {
        if (data.size < 4) return null
        val dtc = (data[0].toInt() and 0xFF) shl 16 or
            ((data[1].toInt() and 0xFF) shl 8) or
            (data[2].toInt() and 0xFF)
        return SnapshotHeader(
            dtc = decodeDtc(dtc),
            rawDtc = dtc,
            status = data[3].toInt() and 0xFF,
            payload = data.copyOfRange(4, data.size),
        )
    }

    data class SnapshotHeader(
        val dtc: String,
        val rawDtc: Int,
        val status: Int,
        val payload: ByteArray,
    ) {
        override fun equals(other: Any?): Boolean =
            other is SnapshotHeader && dtc == other.dtc && rawDtc == other.rawDtc &&
                status == other.status && payload.contentEquals(other.payload)

        override fun hashCode(): Int {
            var r = dtc.hashCode()
            r = 31 * r + rawDtc
            r = 31 * r + status
            r = 31 * r + payload.contentHashCode()
            return r
        }
    }
}
