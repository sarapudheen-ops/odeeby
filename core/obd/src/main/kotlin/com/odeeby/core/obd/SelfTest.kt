package com.odeeby.core.obd

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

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
@Serializable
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

@Serializable
data class ProbeResult(
    val kind: String,
    val request: String,
    val response: List<String>,
    val answered: Boolean,
    val timedOut: Boolean,
    val elapsedMs: Long,
)

// Separate from the in-memory report so that new private fields (notably
// the rolling raw log) cannot leak into an export by accident.
@Serializable
private data class ReportDocument(
    val schemaVersion: String,
    val adapter: String?,
    val firmware: String?,
    val batteryVoltage: String?,
    val startedAtMs: Long,
    val finishedAtMs: Long,
    val entries: List<SelfTestEntry>,
    val captures: List<CaptureEntry>,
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
    fun toJson(): String = exportFormat.encodeToString(
        ReportDocument.serializer(),
        ReportDocument(SCHEMA_VERSION, adapter, firmware, batteryVoltage, startedAtMs, finishedAtMs, entries, captures),
    )

    /**
     * Keep local preset labels, request names, verdicts and timings only. Do
     * not try to find VINs in potentially fragmented or hex-encoded replies.
     */
    fun withoutRawData(): SelfTestReport = copy(
        adapter = null,
        firmware = null,
        batteryVoltage = null,
        rawLog = emptyList(),
        captures = emptyList(),
        entries = entries.map { entry ->
            entry.copy(
                stprs = null,
                atdp = null,
                atdpn = null,
                note = null,
                probe = entry.probe.copy(response = emptyList()),
            )
        },
    )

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
        private val exportFormat = Json {
            prettyPrint = true
            encodeDefaults = true
        }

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
@Serializable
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
        check(session.vehicleReadsAvailable) { "No verified OBD protocol. Reconnect before testing." }
        val voltage = session.query("ATRV")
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
            session.readSelector(original, selector)
            val state = mapOf(
                "ATDP" to session.query("ATDP").orEmpty(),
                "ATDPN" to if (original.source == ProtocolSource.ELM) selector else session.query("ATDPN").orEmpty(),
                "ATH1" to "OK (restore)",
                "ATCAF1" to "OK (restore)",
            )
            CaptureEntry(request, state, session.capture(request).lines)
        }

    private suspend fun testOne(protocol: Protocol): SelfTestEntry {
        val started = clock()
        val selection = if (protocol.source != ProtocolSource.VT) session.selectPreset(protocol) else null
        val selected = selection?.acknowledged == true
        val stprs = if (selected && protocol.source == ProtocolSource.STN) session.query("STPRS") else null
        val dpn = if (selected) session.query("ATDPN") else null
        val automatic = protocol.id == "elm-0"
        val note = selectionProblem(protocol, selection, stprs, dpn)
        val reply = if (note == null) session.probe(protocol) else null
        // ATSP0 negotiates on the first request. Parse with the resulting
        // framing and report that selector, not the pre-probe A0 placeholder.
        val detected = if (automatic && reply != null) session.query("ATDPN") else dpn
        val bus = if (automatic) busFamilyOfDpn(detected.orEmpty()) else protocol.bus
        val verified = !automatic || isAutomaticObd(detected)
        val response = if (verified && reply != null) ObdReply.parse(reply, bus) else null
        val atdp = if (selected) session.query("ATDP") else null
        return SelfTestEntry(
            protocolId = protocol.id,
            displayName = protocol.displayName,
            preset = protocol.preset,
            source = protocol.source.name,
            selected = selected,
            stprs = stprs,
            atdp = atdp,
            atdpn = detected,
            probe = probeResult(reply, response),
            elapsedMs = (clock() - started).coerceAtLeast(0),
            note = note ?: probeNote(response),
        )
    }

    private fun selectionProblem(protocol: Protocol, selection: CommandResult?, stprs: String?, dpn: String?): String? = when {
        selection == null -> "Unverified vendor selector; not sent."
        selection.unsupported -> "Selector not supported by this adapter."
        !selection.acknowledged -> "Selector was not acknowledged."
        !protocol.supportsObdReads -> "No verified request framing; vehicle probe skipped."
        protocol.source == ProtocolSource.STN && stprs != protocol.preset -> "Preset could not be verified."
        protocol.id == "elm-0" -> if (dpn == "0" || dpn == "A0" || isAutomaticObd(dpn)) null else "Automatic selection unverified."
        protocol.source == ProtocolSource.ELM && dpn != protocol.preset -> "Preset could not be verified."
        else -> null
    }

    private fun probeNote(response: ObdReply?): String? {
        if (response == null) return "No automatic OBD protocol confirmed."
        return response.issues.firstOrNull()?.let { "Probe: ${it.state.name.lowercase().replace('_', ' ')}." }
    }

    private fun probeResult(reply: CommandResult?, response: ObdReply?): ProbeResult {
        if (reply == null) return ProbeResult("none", "", emptyList(), false, false, 0)
        return ProbeResult(
            "obd-mode01",
            reply.command,
            reply.lines,
            !response?.answers.isNullOrEmpty(),
            reply.timedOut,
            reply.elapsedMs,
        )
    }
}
