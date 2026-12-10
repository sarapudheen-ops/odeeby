package com.odeeby.core.obd

/**
 * Adapter & Protocol Self-Test.
 *
 * For every preset: select it, read STPRS / ATDP / ATDPN, run a read-only
 * probe, record elapsed time, and export a report. This is the handoff
 * artifact the owner uses on real vehicles to pin the disputed MS-CAN /
 * SW-CAN mapping.
 *
 * Read-only by construction: probes are mode 01 PID 00, UDS 3E 00 then
 * 22 F190, a J1939 PGN request, or a raw-CAN listen. Nothing here writes.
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
    /** Debug-only: the last startup crash stored on this device, if any. */
    val crashReport: String? = null,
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
        appendLine("  \"entries\": [")
        entries.forEachIndexed { index, entry ->
            appendLine(entryJson(entry) + if (index == entries.lastIndex) "" else ",")
        }
        appendLine("  ],")
        appendLine("  \"captures\": [")
        captures.forEachIndexed { index, capture ->
            appendLine(captureJson(capture) + if (index == captures.lastIndex) "" else ",")
        }
        appendLine("  ],")
        appendLine("  \"crashReport\": " + jsonString(crashReport))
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
        val escaped = value.replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")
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
        if (crashReport != null) {
            appendLine()
            appendLine("Last startup crash")
            appendLine(crashReport)
        }
    }

    companion object {
        /** Report format; the schema accepts exactly this value. */
        const val SCHEMA_VERSION = "1.1"

        /**
         * The reads the owner needs a raw copy of: supported PIDs, rpm, readiness,
         * freeze-frame support, stored / pending / permanent codes, mode 06, and
         * the four mode 09 identity items. ATDP, ATDPN, ATH1 and ATC1 are recorded
         * as adapter state for each one.
         */
        val CAPTURE_REQUESTS = listOf(
            "0100", "010C", "0101", "020000", "03", "07", "0A", "0600", "0900", "0902", "0904", "0906", "090A",
        )

        val CAPTURE_STATE_COMMANDS = listOf("ATDP", "ATDPN", "ATH1", "ATCAF1")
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
        // The sweep drives the adapter through every preset, so the protocol
        // in force at the end is whatever it tried last. What matters for the
        // captures is the bus the vehicle was on, which the session recorded.
        val vehicleBus = session.activeBus
        val entries = mutableListOf<SelfTestEntry>()
        for ((index, protocol) in protocols.withIndex()) {
            val entry = testOne(protocol)
            entries.add(entry)
            onProgress(index + 1, protocols.size, entry)
        }
        val captures = captureStandardReads(vehicleBus)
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
        )
    }

    /** The ELM preset that selects [bus] again after the sweep. */
    private fun busProtocol(bus: BusFamily): Protocol? =
        Protocols.all.firstOrNull { it.source == ProtocolSource.ELM && it.bus == bus && bus != BusFamily.UNKNOWN }

    /**
     * Section 6: the adapter state plus the raw lines of each standard read, in
     * the order [SelfTestReport.CAPTURE_REQUESTS] lists them. Read-only.
     */
    private suspend fun captureStandardReads(vehicleBus: BusFamily): List<CaptureEntry> {
        // The sweep leaves the adapter on its last preset. Put it back on the
        // vehicle's own bus before reading, or every capture would be NO DATA.
        busProtocol(vehicleBus)?.let { session.selectProtocol(it) }
        val state = SelfTestReport.CAPTURE_STATE_COMMANDS.associateWith { command ->
            session.sendRaw(command).firstLine
        }
        return SelfTestReport.CAPTURE_REQUESTS.map { request ->
            CaptureEntry(request = request, state = state, lines = session.sendRaw(request).lines)
        }
    }

    private suspend fun testOne(protocol: Protocol): SelfTestEntry {
        val started = clock()
        val select = session.sendRaw(Protocols.selectCommand(protocol))
        val selected = !select.unsupported && !select.timedOut
        if (!selected) {
            return SelfTestEntry(
                protocolId = protocol.id,
                displayName = protocol.displayName,
                preset = protocol.preset,
                source = protocol.source.name,
                selected = false,
                stprs = null,
                atdp = null,
                atdpn = null,
                probe = ProbeResult("none", "", emptyList(), answered = false, timedOut = select.timedOut, elapsedMs = 0),
                elapsedMs = clock() - started,
                note = "preset not supported by this adapter/firmware",
            )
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

    private suspend fun runProbe(protocol: Protocol): ProbeResult {
        val started = clock()
        val (kind, request) = when (protocol.bus) {
            // Raw CAN presets have no ISO-TP layer, so the probe is a single
            // read-only UDS request sent as a raw frame. We never start a
            // monitor: ATMA/STM are blocked in the app (section 3).
            BusFamily.CAN_11BIT,
            BusFamily.CAN_29BIT,
            BusFamily.MS_CAN,
            BusFamily.SW_CAN,
            BusFamily.USER_CAN,
            -> "uds-read" to "22F190"
            BusFamily.J1939 -> "j1939-pgn" to "00FECA"
            BusFamily.ISO_9141_2,
            BusFamily.KWP2000,
            -> "kwp-read" to "3E00"
            BusFamily.J1850_PWM,
            BusFamily.J1850_VPW,
            -> "obd-mode01" to "0100"
            BusFamily.UNKNOWN -> "obd-mode01" to "0100"
        }
        val r = session.sendRaw(request)
        return ProbeResult(
            kind = kind,
            request = request,
            response = r.lines,
            answered = r.hasResponse,
            timedOut = r.timedOut,
            elapsedMs = clock() - started,
        )
    }
}
