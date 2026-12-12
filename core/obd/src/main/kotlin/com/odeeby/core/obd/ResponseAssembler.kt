package com.odeeby.core.obd

/**
 * One answer from one ECU, with the bytes as the ECU sent them.
 *
 * [ecuId] is the adapter's identifier for the sender: a CAN id such as "7E8",
 * a legacy address such as "10", or null when the adapter printed the payload
 * without a header. [source] is the verbatim line(s) it came from, kept for
 * the raw capture export and for error messages.
 */
data class EcuAnswer(
    val ecuId: String?,
    val payload: ByteArray,
    val source: String,
    val framing: BusFraming = BusFraming.UNSPECIFIED,
) {
    override fun equals(other: Any?): Boolean =
        other is EcuAnswer && ecuId == other.ecuId &&
            payload.contentEquals(other.payload) && source == other.source && framing == other.framing

    override fun hashCode(): Int =
        31 * (31 * (ecuId?.hashCode() ?: 0) + payload.contentHashCode()) + source.hashCode()

    override fun toString(): String = "EcuAnswer(ecu=$ecuId, ${Hex.encode(payload)})"
}

/** A line the adapter printed that is not data, with a reason when it is a fault. */
data class StatusLine(val text: String, val reason: String? = null, val ecuId: String? = null)

/**
 * The result of assembling one command's printed lines.
 *
 * [answers] are complete ECU messages in arrival order, one entry per ECU and
 * message. [rejected] records frames that arrived but could not be trusted
 * (bad check byte, sequence error, overrun) with the reason, so a bad cable or
 * a noisy bus is visible instead of silently swallowed.
 */
data class AssembledResponse(
    val answers: List<EcuAnswer>,
    val status: List<StatusLine>,
    val rejected: List<StatusLine>,
) {
    val hasAnswer: Boolean get() = answers.isNotEmpty()

    /** The first answer whose payload starts with [service], if any. */
    fun firstWithService(service: Int): EcuAnswer? =
        answers.firstOrNull { it.payload.isNotEmpty() && (it.payload[0].toInt() and 0xFF) == service }

    companion object {
        val EMPTY = AssembledResponse(emptyList(), emptyList(), emptyList())
    }
}

/**
 * Turns the lines of one adapter response into discrete ECU messages.
 *
 * This layer knows the difference between what a real adapter prints and what
 * the underlying protocol carries. It never interprets message contents: a
 * message is handed on byte-for-byte so the decoder above sees exactly what
 * the ECU said, and padding is never data.
 *
 * Supported shapes (hardware validation still required):
 * - CAN with headers: `7E8 04 41 0C 1A F8`. ISO-TP single, first and
 *   consecutive frames are grouped by CAN id and reassembled per ECU.
 * - CAN without headers (STN auto-format): a `014` total-length line, then
 *   `0: 49 02 01 ...` segments in order.
 * - Legacy with headers: three header bytes, data, check byte. K-line uses a
 *   byte sum, J1850 a CRC-8; a wrong check byte drops that frame.
 * - Legacy without headers: data only, one message per line.
 */
object ResponseAssembler {

    /** Status words an ELM/STN adapter prints instead of data. */
    private val STATUS_WORDS = listOf(
        "NO DATA",
        "?",
        "SEARCHING...",
        "SEARCHING",
        "CAN ERROR",
        "BUS INIT: ...ERROR",
        "BUS INIT: ERROR",
        "BUS BUSY",
        "UNABLE TO CONNECT",
        "STOPPED",
        "BUFFER FULL",
        "<DATA ERROR",
        "DATA ERROR",
        "FB ERROR",
        "LVRESET",
        "ERR",
        "OK",
    )

    fun statusWord(line: String): String? {
        val upper = line.trim().uppercase()
        if (upper.isEmpty()) return null
        return STATUS_WORDS.firstOrNull { word ->
            if (word.length == 1) upper == word else upper == word || upper.startsWith(word)
        }
    }

    fun assemble(lines: List<String>, bus: BusFamily): AssembledResponse {
        if (bus == BusFamily.J1939) {
            val unsupported = lines.map { StatusLine(it, "J1939 uses TP, not ISO-TP") }
            return AssembledResponse(emptyList(), emptyList(), unsupported)
        }
        val status = mutableListOf<StatusLine>()
        val rejected = mutableListOf<StatusLine>()
        val parsed = mutableListOf<ParsedLine>()
        for (line in lines.filter { it.isNotBlank() }) {
            if (statusWord(line) != null) {
                status.add(StatusLine(line.trim()))
            } else {
                val entry = classify(line, bus)
                when {
                    entry == null -> status.add(StatusLine(line.trim()))
                    entry.rejected -> rejected.add(StatusLine(line.trim(), entry.reason, entry.headerBytes?.let { legacyId(it) }))
                    else -> parsed.add(entry)
                }
            }
        }
        return AssembledResponse(dedupe(collect(parsed, bus, rejected)), status, rejected)
    }

    private fun collect(parsed: List<ParsedLine>, bus: BusFamily, rejected: MutableList<StatusLine>): List<EcuAnswer> {
        // The verified frame, not a guessed default for an unknown bus, decides
        // whether the message contains a CAN code count or legacy pairs.
        val legacy = parsed.filter { it.headerBytes != null }
        val can = parsed.filter { it.headerId != null }
        val bare = parsed.filter { it.headerBytes == null && it.headerId == null }
        val answers = mutableListOf<EcuAnswer>()
        for (entry in legacy) {
            val id = legacyId(requireNotNull(entry.headerBytes))
            answers += EcuAnswer(id, entry.data, entry.raw, BusFraming.LEGACY)
        }
        for ((id, frames) in can.groupBy { it.headerId }) {
            if (bus.framing == BusFraming.LEGACY) {
                rejected += StatusLine(frames.first().raw, "CAN frame on a legacy bus", id)
            } else {
                answers += reassembleCan(id, frames, rejected)
            }
        }
        if (bare.isNotEmpty()) {
            when {
                legacy.isNotEmpty() || can.isNotEmpty() -> rejected += StatusLine(bare.first().raw, "mixed header formats")
                bus.framing == BusFraming.LEGACY -> answers += bare.mapNotNull { headerlessAnswer(it) }
                bare.any { it.bareHexLength != null || it.segmentIndex != null } -> answers += collectSegments(bare, rejected)
                else -> answers += reassembleCan(null, bare, rejected)
            }
        }
        return answers
    }

    private fun legacyId(header: ByteArray) = "%02X".format(header[2].toInt() and 0xFF)

    private fun dedupe(answers: List<EcuAnswer>): List<EcuAnswer> {
        val seen = mutableSetOf<Pair<String?, String>>()
        // Preserve duplicate Mode 09 sequence numbers so identity validation
        // can reject ambiguous or repeated messages rather than hide them.
        return answers.filter { it.payload.firstOrNull()?.toInt() == 0x49 || seen.add(it.ecuId to Hex.encode(it.payload)) }
    }

    private fun reassembleCan(
        id: String?,
        frames: List<ParsedLine>,
        rejected: MutableList<StatusLine>,
    ): List<EcuAnswer> {
        val answers = mutableListOf<EcuAnswer>()
        val pending = mutableListOf<String>()
        val reassembler = IsoTpReassembler()
        for (line in frames) {
            val frame = IsoTpCodec.parse(line.data)
            if (pending.isNotEmpty() && frame !is IsoTpFrame.Consecutive) {
                rejected += StatusLine(pending.first(), "incomplete multi-frame message", id)
                pending.clear()
                reassembler.reset()
            }
            if (frame == null) {
                rejected += StatusLine(line.raw, "not an ISO-TP frame", id)
                continue
            }
            pending += line.raw
            when (val outcome = reassembler.accept(frame)) {
                is ReassemblyResult.Complete -> {
                    answers += EcuAnswer(id, outcome.payload, pending.joinToString(" / "), BusFraming.CAN)
                    pending.clear()
                }
                is ReassemblyResult.Failed -> {
                    rejected += StatusLine(pending.first(), outcome.reason, id)
                    pending.clear()
                }
                is ReassemblyResult.InProgress -> Unit
            }
        }
        if (pending.isNotEmpty()) rejected += StatusLine(pending.first(), "incomplete multi-frame message", id)
        return answers
    }

    /** STN prints a length, then consecutive segments with the PCI already removed. */
    private fun collectSegments(parsed: List<ParsedLine>, rejected: MutableList<StatusLine>): List<EcuAnswer> {
        val length = parsed.first().bareHexLength
        if (length == null || length == 0 || parsed.size < 2) {
            rejected += StatusLine(parsed.first().raw, "invalid segmented message")
            return emptyList()
        }
        val segments = parsed.drop(1)
        val joined = joinSegments(segments, length, rejected) ?: return emptyList()
        return listOf(EcuAnswer(null, joined, segments.joinToString(" / ") { it.raw }, BusFraming.CAN))
    }

    /** A whole message on one line, or null when the line is a segment or length. */
    private fun headerlessAnswer(entry: ParsedLine): EcuAnswer? {
        if (entry.segmentIndex != null || entry.bareHexLength != null) return null
        return entry.data.takeIf { it.isNotEmpty() }?.let { EcuAnswer(null, it, entry.raw, BusFraming.LEGACY) }
    }

    private fun joinSegments(
        segments: List<ParsedLine>,
        length: Int,
        rejected: MutableList<StatusLine>,
    ): ByteArray? {
        val bytes = mutableListOf<Byte>()
        segments.forEachIndexed { index, segment ->
            if (segment.segmentIndex != index) {
                rejected.add(StatusLine(segment.raw, "segment $index missing, got ${segment.segmentIndex}"))
                return null
            }
            bytes.addAll(segment.data.toList())
        }
        if (bytes.size != length) {
            rejected.add(StatusLine("", "declared $length bytes, got ${bytes.size}"))
            return null
        }
        return bytes.toByteArray()
    }

    // --------------------------------------------------------- classifying --

    private data class ParsedLine(
        val raw: String,
        val data: ByteArray,
        val headerId: String? = null,
        val headerBytes: ByteArray? = null,
        val segmentIndex: Int? = null,
        val bareHexLength: Int? = null,
        val reason: String? = null,
        val rejected: Boolean = false,
    )

    private val SEGMENT = Regex("^(\\d{1,3}):\\s*([0-9A-Fa-f ]+)$")
    private val LENGTH_LINE = Regex("^[0-9A-Fa-f]{3}$")

    private fun classify(line: String, bus: BusFamily): ParsedLine? {
        val trimmed = line.trim()
        SEGMENT.matchEntire(trimmed)?.let { match ->
            val index = match.groupValues[1].toInt()
            val body = match.groupValues[2].replace(" ", "")
            return if (body.length % 2 == 0 && body.isNotEmpty()) {
                ParsedLine(trimmed, Hex.decode(body), segmentIndex = index)
            } else {
                null
            }
        }
        if (LENGTH_LINE.matches(trimmed) && bus.framing != BusFraming.LEGACY) {
            return ParsedLine(trimmed, ByteArray(0), bareHexLength = trimmed.toInt(16))
        }
        return when (bus.framing) {
            BusFraming.CAN -> canLine(trimmed, bus)
            BusFraming.LEGACY -> legacyLine(trimmed, bus) ?: canLine(trimmed)
            // Without a known bus, a legacy frame is recognisable by its
            // header (48 6B / 41 6B / 0x8n); anything else is CAN-shaped.
            BusFraming.UNSPECIFIED -> legacyLine(trimmed, bus) ?: canLine(trimmed)
        }
    }

    /**
     * `7E8 04 41 0C 1A F8`, `18DAF110 02 43 00`, or a bare payload.
     *
     * An 11-bit header is three digits, so such a line has an odd number of
     * hex digits overall; parity alone cannot decide. [headerAndBody] splits
     * on the header length and checks that what remains is a CAN data field.
     */
    private fun canLine(line: String, bus: BusFamily = BusFamily.UNKNOWN): ParsedLine? {
        val compact = line.replace(" ", "").replace(":", "").uppercase()
        if (compact.length < 2 || !compact.all { it.isHexDigit() }) return null
        val explicitId = compact.length > 8 && line.takeWhile { it != ' ' && it != ':' }.length == 8
        // An explicit eight-digit token cannot be retried as a payload if
        // its identifier or PCI is invalid. Compact CAN can be ambiguous:
        // only infer a nonstandard extended ID beyond one classic data field.
        val extended = explicitId || compact.startsWith("18") || (bus == BusFamily.CAN_29BIT && compact.length > 16)
        val header = headerAndBody(compact, extended)
        val wrongBus = when (bus) {
            BusFamily.CAN_11BIT -> header?.first?.length == 8
            BusFamily.CAN_29BIT -> header?.first?.length == 3
            else -> false
        }
        if (wrongBus || (explicitId && header?.first?.length != 8)) {
            return ParsedLine(line, ByteArray(0), reason = "invalid CAN identifier or data", rejected = true)
        }
        if (header != null) return ParsedLine(line, header.second, headerId = header.first)
        if (compact.length % 2 != 0) return null
        return ParsedLine(line, Hex.decode(compact))
    }

    /**
     * Splits a CAN line into its 11-bit or 29-bit header and the CAN data
     * field. The split is only accepted when the remainder is a whole number
     * of bytes and starts with a plausible ISO-TP PCI nibble.
     */
    private fun headerAndBody(compact: String, extended: Boolean): Pair<String, ByteArray>? {
        if (compact.length > 3 && (compact.length - 3) % 2 == 0) {
            val header = compact.substring(0, 3)
            val body = compact.substring(3)
            if (header.toInt(16) <= 0x7FF && isCanFrame(body)) return header to Hex.decode(body)
        }
        if (extended && compact.length > 8 && compact.length % 2 == 0) {
            val header = compact.substring(0, 8)
            val body = compact.substring(8)
            if (header.toLong(16) <= 0x1FFFFFFF && isCanFrame(body)) return header to Hex.decode(body)
        }
        return null
    }

    private fun isCanFrame(body: String): Boolean {
        if (body.length < 2 || body.length % 2 != 0 || !body.all { it.isHexDigit() }) return false
        val pci = body.substring(0, 2).toInt(16) ushr 4
        return pci in 0x0..0x3
    }

    /**
     * Legacy frame: three header bytes, data, check byte. Also handles a bare
     * headerless legacy payload, which arrives as plain bytes.
     */
    private fun legacyLine(line: String, bus: BusFamily): ParsedLine? {
        val compact = compactOf(line) ?: return null
        if (compact.length < 8 || compact.length % 2 != 0) return null
        val bytes = Hex.decode(compact)
        val header = bytes.copyOfRange(0, 3)
        val body = bytes.copyOfRange(3, bytes.size - 1)
        if (!plausibleLegacyHeader(header)) return null
        val check = bytes.last().toInt() and 0xFF
        val expected = expectedCheckByte(header, body, bus)
        val kwp = header[0].toInt() and 0x80 != 0
        val reason = when {
            kwp && header[0].toInt() and 0x3F != body.size -> "KWP length does not match data"
            check != expected -> "check byte %02X, expected %02X".format(check, expected)
            else -> null
        }
        return ParsedLine(line, body, headerBytes = header, reason = reason, rejected = reason != null)
    }

    private fun plausibleLegacyHeader(header: ByteArray): Boolean {
        val first = header[0].toInt() and 0xFF
        val second = header[1].toInt() and 0xFF
        // 48 6B (ISO/J1850), 41 6B (PWM) or KWP2000's 0x8n length prefix.
        return (first == 0x48 && second == 0x6B) || (first == 0x41 && second == 0x6B) || first and 0x80 != 0
    }

    /**
     * K-line (ISO 9141-2, KWP2000) uses the byte sum; J1850 uses a CRC-8 with
     * polynomial 0x1D, initial 0xFF, final xor 0xFF. The bus decides which:
     * KWP2000's first byte is 0x80 | data length, and ISO 9141-2/J1850 start
     * with 0x48 0x6B (K-line or VPW) or 0x41 0x6B (PWM, CRC). A `48 6B`
     * header is therefore not enough on its own; the selected bus is required.
     */
    internal fun expectedCheckByte(header: ByteArray, body: ByteArray, bus: BusFamily): Int {
        val all = header + body
        val useCrc = when (bus) {
            BusFamily.J1850_PWM, BusFamily.J1850_VPW -> true
            BusFamily.ISO_9141_2, BusFamily.KWP2000 -> false
            // Without a known bus, preserve the old shape-based heuristic:
            // 48 6B is treated as ISO/K-line, 41 6B as J1850/PWM, and a
            // high first byte as KWP2000.
            BusFamily.UNKNOWN -> {
                val first = header[0].toInt() and 0xFF
                val second = header[1].toInt() and 0xFF
                !(first and 0x80 != 0 || (first == 0x48 && second == 0x6B))
            }
            else -> false
        }
        return if (useCrc) crc8J1850(all) else all.fold(0) { acc, b -> (acc + (b.toInt() and 0xFF)) and 0xFF }
    }

    private fun crc8J1850(bytes: ByteArray): Int {
        var crc = 0xFF
        for (b in bytes) {
            crc = crc xor (b.toInt() and 0xFF)
            repeat(8) {
                crc = if (crc and 0x80 != 0) ((crc shl 1) xor 0x1D) and 0xFF else (crc shl 1) and 0xFF
            }
        }
        return crc xor 0xFF
    }

    private fun compactOf(line: String): String? {
        val compact = line.replace(" ", "").replace(":", "").uppercase()
        if (compact.length < 8 || compact.length % 2 != 0) return null
        return compact.takeIf { it.all { c -> c.isHexDigit() } }
    }

    private fun Char.isHexDigit() = this in '0'..'9' || this in 'A'..'F'
}
