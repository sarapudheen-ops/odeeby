package com.odeeby.core.obd

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class JsonReport(
    val schemaVersion: String,
    val adapter: String?,
    val firmware: String?,
    val batteryVoltage: String?,
    val startedAtMs: Long,
    val finishedAtMs: Long,
    val entries: List<SelfTestEntry>,
)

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

data class SelfTestReport(
    val adapter: String?,
    val firmware: String?,
    val batteryVoltage: String?,
    val startedAtMs: Long,
    val finishedAtMs: Long,
    val entries: List<SelfTestEntry>,
    val rawLog: List<LogEntry>,
) {
    fun toJson(): String = Json { prettyPrint = true }.encodeToString(JsonReport.serializer(), toJsonReport())

    private fun toJsonReport(): JsonReport = JsonReport(
        schemaVersion = "1.0",
        adapter = adapter,
        firmware = firmware,
        batteryVoltage = batteryVoltage,
        startedAtMs = startedAtMs,
        finishedAtMs = finishedAtMs,
        entries = entries,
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
    }
}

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
        val entries = mutableListOf<SelfTestEntry>()
        for ((index, protocol) in protocols.withIndex()) {
            val entry = testOne(protocol)
            entries.add(entry)
            onProgress(index + 1, protocols.size, entry)
        }
        val finished = clock()
        return SelfTestReport(
            adapter = session.capabilities.value?.adapterName,
            firmware = session.capabilities.value?.firmwareVersion,
            batteryVoltage = session.capabilities.value?.batteryVoltage,
            startedAtMs = started,
            finishedAtMs = finished,
            entries = entries,
            rawLog = session.rawLog.snapshot(),
        )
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
