package com.odeeby.core.obd

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Adapter & Protocol Self-Test.
 *
 * For every preset: select it, read STPRS / ATDP / ATDPN, run a read-only
 * probe, record elapsed time, and export a report. This is the handoff
 * artifact the owner uses on real vehicles to pin the disputed MS-CAN /
 * SW-CAN mapping.
 *
 * Read-only by construction: probes are mode 01 PID 00, UDS 22 F190 or a
 * J1939 PGN request. Raw CAN presets include the ISO-TP single-frame PCI byte.
 */
data class SelfTestEntry(
    val protocolId: String,
    val displayName: String,
    val preset: String,
    val source: String,
    val selected: Boolean,
    val stprs: String?,
    val atdp: String?,
    val atdpn: String?,
    val probe: ProbeResult,
    val elapsedMs: Long,
    val note: String? = null,
)

data class ProbeResult(
    val kind: String,
    val request: String,
    val response: List<String>,
    val answered: Boolean,
    val timedOut: Boolean,
    val elapsedMs: Long,
)

data class SelfTestReport(
    val adapter: String?,
    val firmware: String?,
    val batteryVoltage: String?,
    val startedAtMs: Long,
    val finishedAtMs: Long,
    val entries: List<SelfTestEntry>,
    val rawLog: List<LogEntry>,
    /** Raw adapter lines for the standard reads, see [SelfTestReport.CAPTURE_REQUESTS]. */
    val captures: List<CaptureEntry> = emptyList(),
    /** Why the sweep is incomplete, or null when everything ran. */
    val problem: String? = null,
) {
    /** JSON, hand-written so this module needs no serializer plugin. */
    fun toJson(): String = buildString {
        appendLine("{")
        appendLine("  \"schemaVersion\": \"$SCHEMA_VERSION\",")
        appendLine("  \"adapter\": " + jsonString(adapter) + ",")
        appendLine("  \"firmware\": " + jsonString(firmware) + ",")
        appendLine("  \"batteryVoltage\": " + jsonString(batteryVoltage) + ",")
        appendLine("  \"startedAtMs\": $startedAtMs,")
        appendLine("  \"finishedAtMs\": $finishedAtMs,")
        if (problem != null) appendLine("  \"problem\": " + jsonString(problem) + ",")
        appendLine("  \"entries\": [")
        entries.forEachIndexed { index, entry ->
            appendLine(entryJson(entry) + if (index == entries.lastIndex) "" else ",")
        }
        appendLine("  ],")
        appendLine("  \"captures\": [")
        captures.forEachIndexed { index, capture ->
            appendLine(captureJson(capture) + if (index == captures.lastIndex) "" else ",")
        }
        appendLine("  ]")
        append("}")
    }

    /** One raw capture: the request, the adapter state, and the lines it printed. */
    private fun captureJson(capture: CaptureEntry): String =
        "    { \"request\": " + jsonString(capture.request) +
            ", \"state\": " + stateJson(capture.state) +
            ", \"lines\": " + jsonArray(capture.lines) + " }"

    private fun stateJson(state: Map<String, String>): String =
        state.entries.joinToString(", ", "{", "}") { (key, value) ->
            jsonString(key) + ": " + jsonString(value)
        }

    /** One entry, shaped exactly like `schemas/self-test-report.schema.json`. */
    private fun entryJson(entry: SelfTestEntry): String =
        "    { \"protocolId\": " + jsonString(entry.protocolId) +
            ", \"displayName\": " + jsonString(entry.displayName) +
            ", \"preset\": " + jsonString(entry.preset) +
            ", \"source\": " + jsonString(entry.source) +
            ", \"selected\": " + entry.selected +
            ", \"stprs\": " + jsonString(entry.stprs) +
            ", \"atdp\": " + jsonString(entry.atdp) +
            ", \"atdpn\": " + jsonString(entry.atdpn) +
            ", \"probe\": " + probeJson(entry.probe) +
            ", \"elapsedMs\": " + entry.elapsedMs +
            ", \"note\": " + jsonString(entry.note) + " }"

    private fun probeJson(probe: ProbeResult): String =
        "{ \"kind\": " + jsonString(probe.kind) +
            ", \"request\": " + jsonString(probe.request) +
            ", \"response\": " + jsonArray(probe.response) +
            ", \"answered\": " + probe.answered +
            ", \"timedOut\": " + probe.timedOut +
            ", \"elapsedMs\": " + probe.elapsedMs + " }"

    private fun jsonString(value: String?): String {
        if (value == null) return "null"
        val escaped = buildString {
            for (char in value) {
                when (char) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (char.code < 0x20) append("\\u%04X".format(char.code)) else append(char)
                }
            }
        }
        return "\"$escaped\""
    }

    private fun jsonArray(values: List<String>): String =
        values.joinToString(", ", "[", "]") { jsonString(it) }

    fun toText(): String = buildString {
        appendLine("Odeeby adapter & protocol self-test")
        appendLine("Adapter: ${adapter ?: "unknown"}")
        appendLine("Firmware: ${firmware ?: "unknown"}")
        appendLine("Battery: ${batteryVoltage ?: "unknown"}")
        appendLine("Started: $startedAtMs  Finished: $finishedAtMs")
        problem?.let { appendLine("Incomplete: $it") }
        appendLine()
        for (e in entries) {
            appendLine(
                "[${e.source} ${e.preset}] ${e.displayName} -> " +
                    "selected=${e.selected} STPRS=${e.stprs ?: "-"} ATDP=${e.atdp ?: "-"} ATDPN=${e.atdpn ?: "-"} " +
                    "probe=${e.probe.kind} answered=${e.probe.answered} " +
                    "time=${e.elapsedMs}ms" +
                    (e.note?.let { " note=$it" } ?: ""),
            )
            appendLine("  > ${e.probe.request}")
            for (line in e.probe.response) appendLine("  < $line")
        }
        if (captures.isNotEmpty()) {
            appendLine()
            appendLine("Raw captures")
            for (capture in captures) {
                appendLine("  > ${capture.request}")
                capture.state.forEach { (key, value) -> appendLine("    $key=$value") }
                for (line in capture.lines) appendLine("  < $line")
            }
        }
    }

    companion object {
        /** Report format; the schema accepts exactly this value. */
        const val SCHEMA_VERSION = "1.1"

        /**
         * The reads the owner needs a raw copy of: supported PIDs, rpm, readiness,
         * freeze-frame support, stored / pending / permanent codes, mode 06, and
         * the four mode 09 identity items. ATDP and ATDPN are recorded as
         * adapter state without changing header or formatting settings.
         */
        val CAPTURE_REQUESTS = listOf(
            "0100", "010C", "0101", "020000", "03", "07", "0A", "0600", "0900", "0902", "0904", "0906", "090A",
        )

        val CAPTURE_STATE_COMMANDS = listOf("ATDP", "ATDPN")
    }
}

/** One standard read, with the adapter state it was taken under. */
data class CaptureEntry(
    val request: String,
    val state: Map<String, String>,
    val lines: List<String>,
)

class AdapterSelfTest(
    private val session: AdapterSession,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * Runs the full read-only sweep. The caller supplies the protocol list so
     * both disputed STN maps can be exercised.
     */
    suspend fun run(
        protocols: List<Protocol> = Protocols.all,
        onProgress: (Int, Int, SelfTestEntry) -> Unit = { _, _, _ -> },
    ): SelfTestReport {
        val started = clock()
        val previousProtocol = checkNotNull(session.protocol.value) { "Protocol unknown; initialize the adapter before self-test." }
        val entries = mutableListOf<SelfTestEntry>()
        var restored = false
        try {
            for ((index, protocol) in protocols.withIndex()) {
                // What was measured so far is the point of the report, so a lost
                // adapter ends the sweep but never throws the results away.
                val entry = if (session.closedState.value) untested(protocol, ADAPTER_LOST) else testOne(protocol)
                entries.add(entry)
                onProgress(index + 1, protocols.size, entry)
                currentCoroutineContext().ensureActive()
            }
            // Captures must use the original protocol/bitrate, not the first
            // preset with a vaguely matching bus family.
            val back = restoreProtocol(previousProtocol)
            restored = true
            val captures = if (back) captureStandardReads() else emptyList()
            val finished = clock()
            return SelfTestReport(
                adapter = session.capabilities.value?.adapterName,
                firmware = session.capabilities.value?.firmwareVersion,
                batteryVoltage = session.capabilities.value?.batteryVoltage,
                startedAtMs = started,
                finishedAtMs = finished,
                entries = entries,
                rawLog = session.rawLog.snapshot(),
                captures = captures,
                problem = when {
                    session.closedState.value -> "The adapter stopped answering during the self-test."
                    !back -> "The adapter did not go back to ${previousProtocol.displayName}. Disconnect and connect again."
                    else -> null
                },
            )
        } finally {
            if (!restored) withContext(NonCancellable) { restoreProtocol(previousProtocol) }
        }
    }

    /** False when the adapter refused the earlier protocol twice or is gone. */
    private suspend fun restoreProtocol(target: Protocol): Boolean =
        session.selectProtocol(target).acknowledged || session.selectProtocol(target).acknowledged

    /**
     * Section 6: the adapter state plus the raw lines of each standard read, in
     * the order [SelfTestReport.CAPTURE_REQUESTS] lists them. Read-only.
     */
    private suspend fun captureStandardReads(): List<CaptureEntry> {
        val state = SelfTestReport.CAPTURE_STATE_COMMANDS.associateWith { command ->
            session.sendRaw(command).firstLine
        }
        return SelfTestReport.CAPTURE_REQUESTS.map { request ->
            CaptureEntry(request = request, state = state, lines = session.sendRaw(request).lines)
        }
    }

    private suspend fun testOne(protocol: Protocol): SelfTestEntry {
        val started = clock()
        if (protocol.source == ProtocolSource.VT) {
            return untested(protocol, "undocumented vendor preset deliberately skipped for safety")
        }
        val select = session.selectProtocol(protocol)
        if (!select.acknowledged) {
            // Only "?" is the adapter saying it does not know the preset.
            val note = when {
                select.unsupported -> "preset not supported by this adapter/firmware"
                select.cancelled -> ADAPTER_LOST
                select.timedOut -> "the adapter did not confirm this preset in time"
                else -> "the adapter answered '${select.firstLine}' instead of OK"
            }
            return untested(protocol, note, select.timedOut, clock() - started)
        }

        val stprs = if (protocol.source == ProtocolSource.STN) session.sendRaw("STPRS").firstLine else null
        val atdp = session.sendRaw("ATDP").firstLine
        val atdpn = session.sendRaw("ATDPN").firstLine
        val probe = runProbe(protocol)
        return SelfTestEntry(
            protocolId = protocol.id,
            displayName = protocol.displayName,
            preset = protocol.preset,
            source = protocol.source.name,
            selected = true,
            stprs = stprs,
            atdp = atdp,
            atdpn = atdpn,
            probe = probe,
            elapsedMs = clock() - started,
        )
    }

    /** An entry for a preset that was never probed, with the reason. */
    private fun untested(protocol: Protocol, note: String, timedOut: Boolean = false, elapsedMs: Long = 0) = SelfTestEntry(
        protocolId = protocol.id,
        displayName = protocol.displayName,
        preset = protocol.preset,
        source = protocol.source.name,
        selected = false,
        stprs = null,
        atdp = null,
        atdpn = null,
        probe = ProbeResult("none", "", emptyList(), answered = false, timedOut = timedOut, elapsedMs = 0),
        elapsedMs = elapsedMs,
        note = note,
    )

    private suspend fun runProbe(protocol: Protocol): ProbeResult {
        val started = clock()
        val (kind, request) = when {
            protocol.rawFrames -> "uds-read-raw" to "0322F190"
            protocol.bus == BusFamily.J1939 ->
                "j1939-pgn" to Hex.encode(J1939TpCodec.requestPgn(J1939Pgn.DM1_ACTIVE_DTC))
            protocol.bus == BusFamily.ISO_9141_2 ||
                protocol.bus == BusFamily.KWP2000 ||
                protocol.bus == BusFamily.J1850_PWM ||
                protocol.bus == BusFamily.J1850_VPW ||
                protocol.bus == BusFamily.UNKNOWN -> "obd-mode01" to "0100"
            else -> "uds-read" to "22F190"
        }
        // A K-line start-up alone takes longer than the normal two seconds, and
        // the automatic search tries every protocol before it gives up.
        val timeout = if (protocol.bus == BusFamily.UNKNOWN) {
            AdapterSession.SEARCH_TIMEOUT_MS
        } else {
            AdapterCommand.LONG_TIMEOUT_MS
        }
        val r = session.sendRaw(request, timeout)
        return ProbeResult(
            kind = kind,
            request = request,
            response = r.lines,
            answered = probeAnswered(r, protocol.bus, request),
            timedOut = r.timedOut,
            elapsedMs = clock() - started,
        )
    }

    internal fun probeAnswered(result: CommandResult, bus: BusFamily, request: String): Boolean {
        if (result.cancelled || result.timedOut) return false
        if (bus == BusFamily.J1939) return result.lines.any(::isDm1Frame)
        val service = if (request == "0100") 0x41 else 0x62
        return ResponseAssembler.assemble(result.lines, bus).answers.any { answer ->
            val data = answer.payload
            val positive = data.isNotEmpty() && (data[0].toInt() and 0xFF) == service
            val requestService = if (request == "0100") 0x01 else 0x22
            val negative = data.size >= 3 && (data[0].toInt() and 0xFF) == 0x7F &&
                (data[1].toInt() and 0xFF) == requestService
            positive || negative
        }
    }

    /**
     * True for a DM1 message, which is a PGN FECA frame and not ISO-TP.
     *
     * The adapter's default header format is priority, PGN and source address,
     * `6 0FECA 00`; with ATJHF0 it is the plain 29-bit identifier, `18FECA00`.
     * Both are eight digits. More than one code does not fit a single frame and
     * is announced by a broadcast message that names the PGN in its last bytes.
     */
    private fun isDm1Frame(line: String): Boolean {
        val compact = line.filterNot { it == ' ' || it == ':' }.uppercase()
        if (compact.length < 12 || compact.length % 2 != 0) return false
        if (!compact.all { it in '0'..'9' || it in 'A'..'F' }) return false
        val pgns = listOfNotNull(
            compact.substring(1, 6).toInt(16).takeIf { compact[0] in '0'..'7' && it <= MAX_PGN },
            compact.take(8).toLong(16).takeIf { it <= MAX_CAN_ID }?.let { J1939Id.parse(it.toInt()).pgn },
        )
        val announcesDm1 = compact.length == 24 && compact.startsWith("20", 8) && compact.endsWith("CAFE00")
        return pgns.any { pgn ->
            pgn == J1939Pgn.DM1_ACTIVE_DTC || (announcesDm1 && pgn and 0x3FF00 == J1939Pgn.TP_CM)
        }
    }

    private companion object {
        const val ADAPTER_LOST = "not tested: the adapter stopped answering"
        const val MAX_PGN = 0x3FFFF
        const val MAX_CAN_ID = 0x1FFFFFFFL
    }
}
