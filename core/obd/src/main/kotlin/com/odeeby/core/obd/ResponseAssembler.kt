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
) {
    override fun equals(other: Any?): Boolean =
        other is EcuAnswer && ecuId == other.ecuId &&
            payload.contentEquals(other.payload) && source == other.source

    override fun hashCode(): Int =
        31 * (31 * (ecuId?.hashCode() ?: 0) + payload.contentHashCode()) + source.hashCode()

    override fun toString(): String = "EcuAnswer(ecu=$ecuId, ${Hex.encode(payload)})"
}

/** A line the adapter printed that is not data, with a reason when it is a fault. */
data class StatusLine(val text: String, val reason: String? = null)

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
    /** The adapter had not finished when the wait ended, so more may have been coming. */
    val interrupted: Boolean = false,
) {
    val hasAnswer: Boolean get() = answers.isNotEmpty()

    /**
     * What the adapter itself complained about, such as `CAN ERROR` or
     * `BUFFER FULL`, or null. Silence (`NO DATA`) and progress lines are not
     * complaints. An answer printed next to one of these may be incomplete.
     */
    val adapterFault: String?
        get() = status.firstOrNull { line ->
            val text = line.text.uppercase()
            val harmless = text == "NO DATA" || text == "OK" || text.startsWith("SEARCHING") ||
                (text.startsWith("BUS INIT") && text.endsWith("OK"))
            !harmless
        }?.text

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
 * Shapes handled (all verified against real captures):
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
                    entry.rejected -> rejected.add(StatusLine(line.trim(), entry.reason))
                    else -> parsed.add(entry)
                }
            }
        }
        return AssembledResponse(dedupe(collect(parsed, bus, rejected)), status, rejected)
    }

    private fun collect(parsed: List<ParsedLine>, bus: BusFamily, rejected: MutableList<StatusLine>): List<EcuAnswer> =
        when (bus.framing) {
            BusFraming.CAN -> collectCanOrFrames(parsed, rejected)
            BusFraming.LEGACY -> collectLegacy(parsed, rejected)
            BusFraming.UNSPECIFIED -> collectUnspecified(parsed, rejected)
        }

    /** Headers on: group by ECU id. Headers off: the lines are bare frames. */
    private fun collectCanOrFrames(parsed: List<ParsedLine>, rejected: MutableList<StatusLine>): List<EcuAnswer> =
        if (isHeaderlessFrames(parsed)) {
            reassembleCan(null, parsed, rejected)
        } else {
            collectCan(parsed, rejectUnframed(parsed, rejected))
        }

    private fun isHeaderlessFrames(parsed: List<ParsedLine>): Boolean =
        !parsed.any { it.headerId != null || it.bareHexLength != null || it.segmentIndex != null } &&
            allFrames(parsed)

    private fun dedupe(answers: List<EcuAnswer>): List<EcuAnswer> {
        val seen = mutableSetOf<String>()
        return answers.filter { seen.add("${it.ecuId}:${Hex.encode(it.payload)}") }
    }

    // ---------------------------------------------------------------- CAN ---

    private fun collectCan(parsed: List<ParsedLine>, rejected: MutableList<StatusLine>): List<EcuAnswer> {
        if (parsed.none { it.headerId != null }) return collectHeaderless(parsed, rejected)
        val answers = mutableListOf<EcuAnswer>()
        val groups = LinkedHashMap<String, MutableList<ParsedLine>>()
        for (line in parsed.filter { it.headerId != null }) {
            groups.getOrPut(line.headerId!!) { mutableListOf() }.add(line)
        }
        for ((id, group) in groups) answers.addAll(reassembleCan(id, group, rejected))
        return answers
    }

    private fun collectUnspecified(parsed: List<ParsedLine>, rejected: MutableList<StatusLine>): List<EcuAnswer> = when {
        parsed.any { it.headerBytes != null } -> collectLegacy(parsed, rejected)
        parsed.any { it.headerId != null } -> collectCan(parsed, rejected)
        isHeaderlessFrames(parsed) -> reassembleCan(null, parsed, rejected)
        else -> collectHeaderless(parsed, rejected)
    }

    /**
     * Reassembles one ECU's frames. A single frame is a whole message; a first
     * frame plus consecutive frames is one message; anything out of sequence
     * or overrunning is rejected with the reason.
     */
    private fun reassembleCan(
        id: String?,
        frames: List<ParsedLine>,
        rejected: MutableList<StatusLine>,
    ): List<EcuAnswer> {
        val answers = mutableListOf<EcuAnswer>()
        val pending = mutableListOf<ParsedLine>()
        for (frame in frames) {
            acceptFrame(id, frame, pending, answers, rejected)
        }
        if (pending.isNotEmpty()) {
            rejected.add(StatusLine(pending.first().raw, "incomplete multi-frame message"))
        }
        return answers
    }

    /**
     * Feeds one frame into the reassembly state: a single frame is a whole
     * message, a first frame starts one, a flow-control frame is ignored, and
     * a consecutive frame completes or fails the message in progress.
     */
    private fun acceptFrame(
        id: String?,
        frame: ParsedLine,
        pending: MutableList<ParsedLine>,
        answers: MutableList<EcuAnswer>,
        rejected: MutableList<StatusLine>,
    ) {
        val pci = IsoTpCodec.parse(frame.data)
        if (pci == null) {
            rejected.add(StatusLine(frame.raw, "not an ISO-TP frame"))
            return
        }
        if (pci is IsoTpFrame.Single) {
            discardPending(pending, rejected)
            answers.add(EcuAnswer(id, pci.data, frame.raw))
            return
        }
        if (pci is IsoTpFrame.First) {
            discardPending(pending, rejected)
            pending.add(frame)
            return
        }
        if (pci is IsoTpFrame.FlowControl) {
            discardPending(pending, rejected)
            return
        }
        if (pending.isEmpty()) {
            rejected.add(StatusLine(frame.raw, "consecutive frame without a first frame"))
            return
        }
        pending.add(frame)
        when (val outcome = finish(pending)) {
            is ReassemblyResult.Complete -> {
                answers.add(EcuAnswer(id, outcome.payload, pending.joinToString(" / ") { it.raw }))
                pending.clear()
            }
            is ReassemblyResult.Failed -> {
                rejected.add(StatusLine(pending.first().raw, outcome.reason))
                pending.clear()
            }
            is ReassemblyResult.InProgress -> Unit
        }
    }

    private fun discardPending(pending: MutableList<ParsedLine>, rejected: MutableList<StatusLine>) {
        if (pending.isNotEmpty()) {
            rejected.add(StatusLine(pending.first().raw, "incomplete multi-frame message"))
            pending.clear()
        }
    }

    private fun finish(pending: List<ParsedLine>): ReassemblyResult {
        val reassembler = IsoTpReassembler()
        var last: ReassemblyResult = ReassemblyResult.InProgress(0, 0)
        for (line in pending) {
            val frame = IsoTpCodec.parse(line.data) ?: return ReassemblyResult.Failed("unreadable frame")
            last = reassembler.accept(frame)
            if (last is ReassemblyResult.Failed || last is ReassemblyResult.Complete) return last
        }
        return last
    }

    // -------------------------------------------------- headerless / STN ---

    /**
     * With headers off, a CAN line is still ISO-TP: `0N <data> <pad>` for a
     * single frame and a length line with `n:` segments for a long one. The
     * PCI byte and the padding are framing, never data, so a bare line on a
     * CAN bus is parsed as a frame. Anything that does not parse is rejected.
     */
    private fun rejectUnframed(parsed: List<ParsedLine>, rejected: MutableList<StatusLine>): MutableList<StatusLine> {
        for (entry in parsed) {
            if (entry.headerId != null || entry.segmentIndex != null || entry.bareHexLength != null) continue
            if (IsoTpCodec.parse(entry.data) == null) {
                rejected.add(StatusLine(entry.raw, "not an ISO-TP frame"))
            }
        }
        return rejected
    }

    /** True when every headerless line is an ISO-TP frame, i.e. the bus is CAN. */
    private fun allFrames(parsed: List<ParsedLine>): Boolean =
        parsed.isNotEmpty() && parsed.all { entry ->
            entry.headerId == null && entry.segmentIndex == null && entry.bareHexLength == null &&
                IsoTpCodec.parse(entry.data) != null
        }

    private fun collectHeaderless(parsed: List<ParsedLine>, rejected: MutableList<StatusLine>): List<EcuAnswer> {
        val length = parsed.firstOrNull()?.bareHexLength
        val segments = parsed.filter { it.segmentIndex != null }.sortedBy { it.segmentIndex }
        if (length == null || segments.isEmpty()) {
            if (length != null) rejected.add(StatusLine(parsed.first().raw, "length line without segments"))
            // A headerless bus prints complete messages, one per line.
            return parsed.mapNotNull { entry -> headerlessAnswer(entry) }
        }
        val joined = joinSegments(segments, length, rejected)
        return if (joined == null) emptyList() else listOf(EcuAnswer(null, joined, segments.joinToString(" / ") { it.raw }))
    }

    /** A whole message on one line, or null when the line is a segment or length. */
    private fun headerlessAnswer(entry: ParsedLine): EcuAnswer? {
        if (entry.segmentIndex != null || entry.bareHexLength != null) return null
        return entry.data.takeIf { it.isNotEmpty() }?.let { EcuAnswer(null, it, entry.raw) }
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
        if (bytes.size < length) {
            rejected.add(StatusLine("", "declared $length bytes, got ${bytes.size}"))
            return null
        }
        return bytes.take(length).toByteArray()
    }

    // -------------------------------------------------------------- legacy --

    private fun collectLegacy(parsed: List<ParsedLine>, rejected: MutableList<StatusLine>): List<EcuAnswer> {
        if (parsed.none { it.headerBytes != null }) {
            return parsed.mapNotNull { entry ->
                entry.data.takeIf { it.isNotEmpty() }?.let { EcuAnswer(null, it, entry.raw) }
            }
        }
        val answers = mutableListOf<EcuAnswer>()
        for (entry in parsed) {
            entry.headerBytes?.let { header -> legacyAnswer(header, entry, answers, rejected) }
        }
        return answers
    }

    /** One legacy frame: verify the check byte, then keep the source address. */
    private fun legacyAnswer(
        header: ByteArray,
        entry: ParsedLine,
        answers: MutableList<EcuAnswer>,
        rejected: MutableList<StatusLine>,
    ) {
        if (entry.checksumOk == false) {
            rejected.add(StatusLine(entry.raw, entry.reason ?: "check byte mismatch"))
            return
        }
        // Byte 3 of a legacy header is the source address, i.e. the ECU.
        answers.add(EcuAnswer("%02X".format(header.getOrNull(2)?.toInt()?.and(0xFF) ?: 0), entry.data, entry.raw))
    }

    // --------------------------------------------------------- classifying --

    private data class ParsedLine(
        val raw: String,
        val data: ByteArray,
        val headerId: String? = null,
        val headerBytes: ByteArray? = null,
        val segmentIndex: Int? = null,
        val bareHexLength: Int? = null,
        val checksumOk: Boolean? = null,
        val reason: String? = null,
        val rejected: Boolean = false,
    )

    private val SEGMENT = Regex("^(\\d{1,2}):\\s*([0-9A-Fa-f ]+)$")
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
            BusFraming.CAN -> canLine(trimmed)
            BusFraming.LEGACY -> legacyLine(trimmed, bus) ?: canLine(trimmed)
            // Without a known bus, a legacy frame is recognisable by its
            // header (48 6B / 41 6B / 0x8n); anything else is CAN-shaped.
            BusFraming.UNSPECIFIED -> legacyLine(trimmed, bus) ?: canLine(trimmed)
        }
    }

    /**
     * `7E8 04 41 0C 1A F8`, `18DAF110 41 0C`, or a bare payload.
     *
     * An 11-bit header is three digits, so such a line has an odd number of
     * hex digits overall; parity alone cannot decide. [headerAndBody] splits
     * on the header length and checks that what remains is a CAN data field.
     */
    private fun canLine(line: String): ParsedLine? {
        val compact = line.replace(" ", "").replace(":", "").uppercase()
        if (compact.length < 2 || !compact.all { it.isHexDigit() }) return null
        headerAndBody(compact)?.let { (header, body) ->
            return ParsedLine(line, body, headerId = header)
        }
        if (compact.length % 2 != 0) return null
        return ParsedLine(line, Hex.decode(compact))
    }

    /**
     * Splits a CAN line into its 11-bit or 29-bit header and the CAN data
     * field. The split is only accepted when the remainder is a whole number
     * of bytes and starts with a plausible ISO-TP PCI nibble.
     */
    /**
     * A short CAN frame is `0N` plus N data bytes, so 9..16 hex digits. That
     * minimum is what keeps a bare headerless payload such as `04410C1AF8`
     * from being mistaken for a header plus a body.
     */
    private fun headerAndBody(compact: String): Pair<String, ByteArray>? {
        if (compact.length > 3 && (compact.length - 3) % 2 == 0) {
            val header = compact.substring(0, 3)
            val body = compact.substring(3)
            if (isCanFrame(body)) return header to Hex.decode(body)
        }
        if (compact.length > 8 && (compact.length - 8) % 2 == 0 && compact.startsWith("18")) {
            val header = compact.substring(0, 8)
            val body = compact.substring(8)
            if (isCanFrame(body)) return header to Hex.decode(body)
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
        val ok = expected == check
        return ParsedLine(
            raw = line,
            data = body,
            headerBytes = header,
            checksumOk = ok,
            reason = if (ok) null else "check byte %02X, expected %02X".format(check, expected),
            rejected = !ok,
        )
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
