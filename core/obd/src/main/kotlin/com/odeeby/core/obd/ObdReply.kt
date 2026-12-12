package com.odeeby.core.obd

/** In particular, absence of a positive ECU reply is not VERIFIED_EMPTY. */
enum class ReadState {
    NOT_READ,
    VERIFIED_EMPTY,
    DATA,
    PARTIAL,
    NO_DATA,
    UNSUPPORTED,
    NEGATIVE,
    MALFORMED,
    ADAPTER_ERROR,
    TIMEOUT,
    DISCONNECTED,
}

data class ReadIssue(val state: ReadState, val reason: String, val ecuId: String? = null) {
    val detail: String get() = if (ecuId == null) reason else "$reason (ECU $ecuId)"
}

enum class CodeMode(val request: String, val service: Int) {
    STORED("03", 0x43),
    PENDING("07", 0x47),
    PERMANENT("0A", 0x4A),
}

/** Complete records survive another module's failure, but the count is then unknown. */
data class CodeRead(
    val mode: CodeMode,
    val codes: List<ObdService.Dtc>,
    /** Null denotes a positive but headerless answer, not silence. */
    val responders: Set<String?>,
    val issues: List<ReadIssue>,
) {
    val state: ReadState
        get() = when {
            responders.isEmpty() -> issues.firstOrNull()?.state ?: ReadState.NOT_READ
            issues.isNotEmpty() -> ReadState.PARTIAL
            codes.isEmpty() -> ReadState.VERIFIED_EMPTY
            else -> ReadState.DATA
        }

    val verifiedCount: Int? get() = codes.size.takeIf { state == ReadState.VERIFIED_EMPTY || state == ReadState.DATA }
}

/**
 * A complete prompt is necessary but not sufficient. Match every echoed byte
 * (service, PID/MID and Mode 02 frame) and the data shape before any formula
 * sees the answer. Retain failures beside valid answers from other modules.
 */
internal data class ObdReply(val answers: List<EcuAnswer>, val issues: List<ReadIssue>) {
    companion object {
        fun parse(result: CommandResult, bus: BusFamily): ObdReply {
            if (!result.completed) {
                val state = if (result.timedOut) ReadState.TIMEOUT else ReadState.DISCONNECTED
                return ObdReply(emptyList(), listOf(ReadIssue(state, result.error ?: "Adapter disconnected")))
            }
            val response = ResponseAssembler.assemble(result.reply, bus)
            val issues = mutableListOf<ReadIssue>()
            for (line in response.rejected) {
                issues += ReadIssue(ReadState.MALFORMED, line.reason ?: "Rejected frame", line.ecuId)
            }
            for (line in response.status) {
                val status = ResponseAssembler.statusWord(line.text)
                val kind = when (status) {
                    "SEARCHING...", "SEARCHING" -> continue
                    "NO DATA" -> ReadState.NO_DATA
                    "?" -> ReadState.UNSUPPORTED
                    null -> ReadState.MALFORMED
                    else -> ReadState.ADAPTER_ERROR
                }
                issues += ReadIssue(kind, line.text.take(80))
            }
            val request = Hex.decode(result.command)
            val answers = response.answers.filter { answer ->
                val problem = validate(answer, request)
                if (problem != null) issues += problem
                problem == null
            }
            if (answers.isEmpty() && issues.isEmpty()) issues += ReadIssue(ReadState.NO_DATA, "No positive ECU reply")
            val usable = if (request[0].toInt() == 0x01 || request[0].toInt() == 0x02) {
                // One request for one PID has one value per ECU. Identical
                // repeats have already been collapsed by the assembler.
                answers.groupBy { it.ecuId }.mapNotNull { (ecu, values) ->
                    if (values.size > 1) issues += ReadIssue(ReadState.MALFORMED, "Conflicting PID replies", ecu)
                    values.singleOrNull()
                }
            } else {
                answers
            }
            return ObdReply(usable, issues.distinct())
        }

        private fun validate(answer: EcuAnswer, request: ByteArray): ReadIssue? {
            val bytes = answer.payload
            if (bytes.size == 3 && bytes[0].toInt() == 0x7F && bytes[1] == request[0]) {
                return ReadIssue(ReadState.NEGATIVE, "Negative reply (NRC %02X)".format(bytes[2]), answer.ecuId)
            }
            val matches = bytes.size >= request.size && bytes[0].toInt() == request[0].toInt() + 0x40 &&
                (1 until request.size).all { bytes[it] == request[it] }
            val reason = when {
                !matches -> "Wrong service, PID or frame in reply"
                !validLength(request, bytes.size) -> "Invalid response length (${bytes.size} bytes)"
                else -> return null
            }
            return ReadIssue(ReadState.MALFORMED, reason, answer.ecuId)
        }

        private fun validLength(request: ByteArray, size: Int): Boolean {
            if (request.size == 1) return true // Code count and records are checked by ObdDecode.dtcs.
            val pid = request[1].toInt() and 0xFF
            val data = size - request.size
            if (pid % 0x20 == 0) return data == 4
            return when (request[0].toInt()) {
                0x01, 0x02 -> ObdPids.mode01[pid]?.let { data == it.bytes } ?: (data > 0)
                0x06 -> data > 0 && data % 8 == 0
                0x09 -> if (ObdDecode.InfoType.entries.any { it.countPid == pid }) data == 1 else data > 1
                else -> false
            }
        }
    }
}
