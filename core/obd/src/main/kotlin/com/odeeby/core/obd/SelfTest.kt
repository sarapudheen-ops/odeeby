package com.odeeby.core.obd

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive

/**
 * Adapter & Protocol Self-Test.
 *
 * For every preset: select it, read STPRS / ATDP / ATDPN, run a read-only
 * probe, record elapsed time, and export a report. This is the handoff
 * artifact the owner uses on real vehicles to pin the disputed MS-CAN /
 * SW-CAN mapping.
 *
 * No diagnostic traffic on unverified presets. A successful adapter
 * selection is distinct from a validated ECU response.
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
) {
    /** Keep the versioned field names and escape even control bytes in adapter text. */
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

    private fun jsonString(value: String?): String = JsonPrimitive(value).toString()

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
    }

    companion object {
        /** Report format; the schema accepts exactly this value. */
        const val SCHEMA_VERSION = "1.1"

        /**
         * The reads the owner needs a raw copy of: supported PIDs, rpm, readiness,
         * freeze-frame support, stored / pending / permanent codes, mode 06, and
         * the four mode 09 identity items. ATDP, ATDPN, ATH1 and ATCAF1 are recorded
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
    suspend fun run(
        protocols: List<Protocol> = Protocols.all,
        onProgress: (Int, Int, SelfTestEntry) -> Unit = { _, _, _ -> },
    ): SelfTestReport = session.exclusive {
        val started = clock()
        val original = checkNotNull(session.protocol.value) { "No verified protocol. Reconnect before testing." }
        check(original.supportsObdReads) { "No standard read format for this preset." }
        val voltage = session.exchange("ATRV").firstLine
        check((AdapterManager.parseVoltage(voltage) ?: 0.0) >= AdapterState.VOLTAGE_WARN) {
            "Self-test requires a verified battery reading of at least 12 V."
        }
        val selector = session.readSelector(original)
        val entries = mutableListOf<SelfTestEntry>()
        try {
            for ((index, protocol) in protocols.withIndex()) {
                // Disputed labels describe the same physical selector. Reusing
                // evidence avoids presenting a second identical probe as proof.
                val previous = entries.find { it.source == protocol.source.name && it.preset == protocol.preset }
                val entry = previous?.copy(
                    protocolId = protocol.id,
                    displayName = protocol.displayName,
                    note = "Alternative mapping of ${previous.protocolId}; same selector, not independently tested.",
                ) ?: testOne(protocol)
                entries.add(entry)
                onProgress(index + 1, protocols.size, entry)
            }
        } finally {
            withContext(NonCancellable) {
                if (session.isOpen) session.restore(original, selector)
            }
        }
        check(session.isOpen) { "Adapter disconnected during self-test" }
        val captures = captureStandardReads(original, selector)
        SelfTestReport(
            adapter = session.capabilities.value?.adapterName,
            firmware = session.capabilities.value?.firmwareVersion,
            batteryVoltage = voltage,
            startedAtMs = started,
            finishedAtMs = clock(),
            entries = entries,
            rawLog = session.rawLog.snapshot().filter { it.timestampMs >= started },
            captures = captures,
        )
    }

    private suspend fun captureStandardReads(original: Protocol, selector: String): List<CaptureEntry> =
        SelfTestReport.CAPTURE_REQUESTS.map { request ->
            // ATH1/ATCAF1 are settings acknowledged at restoration, not queries.
            // Read the actual protocol again rather than stamping an old answer
            // on every entry, and abort if it changed under us.
            check(session.readSelector(original) == selector) { "Protocol changed during capture" }
            val state = mapOf(
                "ATDP" to session.exchange("ATDP").firstLine,
                "ATDPN" to if (original.source == ProtocolSource.ELM) selector else session.exchange("ATDPN").firstLine,
                "ATH1" to "OK (restore)",
                "ATCAF1" to "OK (restore)",
            )
            CaptureEntry(request, state, session.exchange(request).lines)
        }

    private suspend fun testOne(protocol: Protocol): SelfTestEntry {
        val started = clock()
        val selection = if (protocol.source != ProtocolSource.VT) session.selectPreset(protocol) else null
        val selected = selection?.acknowledged == true
        val stprs = if (selected && protocol.source == ProtocolSource.STN) session.exchange("STPRS").firstLine else null
        val atdp = if (selected) session.exchange("ATDP").firstLine else null
        val dpn = if (selected) session.exchange("ATDPN").firstLine else null
        val note = when {
            selection == null -> "Unverified vendor selector; not sent."
            selection.unsupported -> "Selector not supported by this adapter."
            !selected -> "Selector was not acknowledged."
            !protocol.supportsObdReads -> "No verified request framing; vehicle probe skipped."
            protocol.source == ProtocolSource.STN && stprs != protocol.preset -> "Preset could not be verified."
            protocol.source == ProtocolSource.ELM && protocol.preset != "0" && dpn != protocol.preset -> "Preset could not be verified."
            else -> null
        }
        val probe = if (note == null) runProbe(protocol) else ProbeResult("none", "", emptyList(), false, false, 0)
        return SelfTestEntry(
            protocolId = protocol.id,
            displayName = protocol.displayName,
            preset = protocol.preset,
            source = protocol.source.name,
            selected = selected,
            stprs = stprs,
            atdp = atdp,
            atdpn = dpn,
            probe = probe,
            elapsedMs = clock() - started,
            note = note,
        )
    }

    private suspend fun runProbe(protocol: Protocol): ProbeResult {
        val started = clock()
        val reply = session.exchange("0100", AdapterCommand.LONG_TIMEOUT_MS)
        val response = ResponseAssembler.assemble(reply.reply, protocol.bus)
        val positive = response.answers.any { answer ->
            val payload = answer.payload
            payload.size == 6 && payload[0].toInt() == 0x41 && payload[1].toInt() == 0
        }
        return ProbeResult("obd-mode01", "0100", reply.lines, positive, reply.timedOut, clock() - started)
    }
}
