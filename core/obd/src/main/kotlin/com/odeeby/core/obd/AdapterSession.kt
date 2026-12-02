package com.odeeby.core.obd

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Result of the init sequence and capability probing. */
data class CapabilityReport(
    val adapterName: String?,
    val deviceId: String?,
    val firmwareVersion: String?,
    val stnFirmware: String?,
    val stnDevice: String?,
    val batteryVoltage: String?,
    val protocolDescription: String?,
    val protocolNumber: String?,
    val supportedStCommands: List<String>,
    val supportedVtCommands: List<String>,
    val unsupportedVtCommands: List<String>,
    val longRequestSupported: Boolean?,
    val maxLongRequestBytes: Int?,
    val notes: List<String>,
) {
    fun toText(): String = buildString {
        appendLine("Odeeby adapter capability report")
        appendLine("Adapter: ${adapterName ?: "unknown"}")
        appendLine("Device ID: ${deviceId ?: "unknown"}")
        appendLine("Firmware (VTVERS): ${firmwareVersion ?: "not reported"}")
        appendLine("STN firmware (STVR): ${stnFirmware ?: "not reported"}")
        appendLine("STN device (STDI): ${stnDevice ?: "not reported"}")
        appendLine("Battery: ${batteryVoltage ?: "unknown"}")
        appendLine("Protocol: ${protocolDescription ?: "unknown"} (${protocolNumber ?: "?"})")
        val longText = when (longRequestSupported) {
            true -> "yes (~${maxLongRequestBytes ?: "?"} bytes)"
            false -> "no"
            null -> "unknown"
        }
        appendLine("Long requests: $longText")
        appendLine("ST commands supported: ${supportedStCommands.joinToString(", ").ifEmpty { "none" }}")
        appendLine("VT commands supported: ${supportedVtCommands.joinToString(", ").ifEmpty { "none" }}")
        appendLine("VT commands unsupported: ${unsupportedVtCommands.joinToString(", ").ifEmpty { "none" }}")
        for (n in notes) appendLine("note: $n")
    }
}

/**
 * Owns the adapter: init, capability probing, routing, protocol selection and
 * the read-only diagnostic session.
 *
 * Init is deliberately tolerant. ATH1 and ATSP0 are required; every other
 * command may answer "?" on some firmware and that is recorded, not fatal.
 */
class AdapterSession(
    val link: AdapterLink,
    private val scope: CoroutineScope,
    val rawLog: RawLog = RawLog(),
) {
    private val queue = CommandQueue(link, scope, rawLog)
    private val _capabilities = MutableStateFlow<CapabilityReport?>(null)
    val capabilities: StateFlow<CapabilityReport?> = _capabilities.asStateFlow()

    private val _protocol = MutableStateFlow<Protocol?>(null)
    val protocol: StateFlow<Protocol?> = _protocol.asStateFlow()

    private var header: String? = null
    private var receiveFilter: String? = null
    private var flowControl: FlowControl? = null

    data class FlowControl(val header: String, val data: String, val mode: String?)

    fun start() = queue.start()

    fun close() = queue.close()

    suspend fun sendRaw(text: String, timeoutMs: Long = AdapterCommand.DEFAULT_TIMEOUT_MS): CommandResult =
        queue.send(text, timeoutMs)

    /** Full init sequence from section 3. Returns false only if ATH1/ATSP0 fail. */
    suspend fun initialize(): Boolean {
        queue.start()
        val notes = mutableListOf<String>()
        var ok = true

        val atz = queue.sendTolerant("ATZ", AdapterCommand.LONG_TIMEOUT_MS)
        if (atz.timedOut) {
            notes.add("ATZ timed out; continuing with the current adapter state")
        }
        queue.sendTolerant("ATE0")
        queue.sendTolerant("ATL0")
        queue.sendTolerant("ATS0")
        val ath1 = queue.sendTolerant("ATH1")
        if (ath1.timedOut || ath1.lines.any { it == "?" }) {
            notes.add("ATH1 was not acknowledged; header display may be wrong")
            ok = false
        }
        val atsp0 = queue.sendTolerant("ATSP0")
        if (atsp0.timedOut || atsp0.lines.any { it == "?" }) {
            notes.add("ATSP0 was not acknowledged; protocol auto-search unavailable")
            ok = false
        }

        val ati = queue.sendTolerant("ATI")
        val at1 = queue.sendTolerant("AT@1")
        val vtvers = queue.sendTolerant("VTVERS")
        val sti = queue.sendTolerant("STI")
        val stdi = queue.sendTolerant("STDI")
        val stvr = queue.sendTolerant("STVR")
        val atrv = queue.sendTolerant("ATRV")
        val dP = queue.sendTolerant("ATDP")
        val dpn = queue.sendTolerant("ATDPN")

        val (supportedSt, _) = probeStCommands()
        val (supportedVt, unsupportedVt) = probeVtCommands()
        val longProbe = probeLongRequests()

        _capabilities.value = CapabilityReport(
            adapterName = ati.lines.firstOrNull { it.contains("vLinker", true) || it.contains("ELM", true) }
                ?: ati.firstLine.ifBlank { null },
            deviceId = at1.firstLine.ifBlank { null },
            firmwareVersion = vtvers.firstLine.ifBlank { sti.firstLine.ifBlank { null } },
            stnFirmware = stvr.firstLine.ifBlank { null },
            stnDevice = stdi.firstLine.ifBlank { null },
            batteryVoltage = atrv.firstLine.ifBlank { null },
            protocolDescription = dP.firstLine.ifBlank { null },
            protocolNumber = dpn.firstLine.ifBlank { null },
            supportedStCommands = supportedSt,
            supportedVtCommands = supportedVt,
            unsupportedVtCommands = unsupportedVt,
            longRequestSupported = longProbe.first,
            maxLongRequestBytes = longProbe.second,
            notes = notes,
        )
        return ok
    }

    private suspend fun probeStCommands(): Pair<List<String>, List<String>> {
        // STPO and STPC are deliberately not probed: they can close the
        // protocol / drop the link. STPBR (baud) and STPTO (timeout) writes
        // are also skipped; only read-only queries are used here.
        val probes = listOf(
            "STPBRR", "STPTRQ", "STCAF", "STCSEGR", "STCSWM", "STCTR", "STFA",
            "STVR", "STDI", "STI", "STIX", "STSN", "STBC",
        )
        val supported = mutableListOf<String>()
        val unsupported = mutableListOf<String>()
        for (p in probes) {
            val r = queue.sendTolerant(p)
            if (r.unsupported || r.timedOut) unsupported.add(p) else supported.add(p)
        }
        return supported to unsupported
    }

    private suspend fun probeVtCommands(): Pair<List<String>, List<String>> {
        // Vendor macros whose names Vgate does not publish. Only the known
        // names are probed; a "?" is recorded and never treated as fatal.
        val probes = listOf("VTVERS", "VTTOST", "VTVLCW", "VTIMSP", "VTIIAP", "VTISOSI", "VTP291", "VTISO", "VTBR", "VTFACT", "VTBOOT")
        val supported = mutableListOf<String>()
        val unsupported = mutableListOf<String>()
        for (p in probes) {
            // Never probe commands that alter the adapter or enter bootloader.
            if (p == "VTFACT" || p == "VTBOOT" || p == "VTBR") {
                unsupported.add("$p (not probed: blocked for safety)")
                continue
            }
            val r = queue.sendTolerant(p)
            if (r.unsupported || r.timedOut) unsupported.add(p) else supported.add(p)
        }
        return supported to unsupported
    }

    private suspend fun probeLongRequests(): Pair<Boolean?, Int?> {
        // 48 bytes is the documented safe long request. Some units accept
        // 1023. We probe with an inert read-only payload and adapt.
        val probe48 = "22F190".padEnd(96, '0')
        val r48 = queue.sendTolerant(probe48)
        if (r48.unsupported) return false to null
        if (r48.timedOut) return null to null
        val probe512 = "22F190".padEnd(2046, '0')
        val r512 = queue.sendTolerant(probe512)
        return true to if (r512.unsupported || r512.timedOut) 48 else 1023
    }

    /** Selects a protocol and records the choice. Read-only. */
    suspend fun selectProtocol(protocol: Protocol): CommandResult {
        val result = queue.send(Protocols.selectCommand(protocol))
        if (!result.unsupported && !result.timedOut) {
            _protocol.value = protocol
        }
        return result
    }

    suspend fun setHeader(header: String): CommandResult {
        val r = queue.send("ATSH$header")
        if (!r.unsupported && !r.timedOut) this.header = header
        return r
    }

    suspend fun setReceiveFilter(filter: String?): CommandResult {
        val r = if (filter == null) queue.send("ATAR") else queue.send("ATCRA$filter")
        if (!r.unsupported && !r.timedOut) this.receiveFilter = filter
        return r
    }

    suspend fun setFlowControl(fc: FlowControl?): CommandResult {
        val results = mutableListOf<CommandResult>()
        if (fc == null) {
            results += queue.send("ATFCSH000")
            results += queue.send("ATFCSD000000")
            results += queue.send("ATFCSM1")
        } else {
            results += queue.send("ATFCSH${fc.header}")
            results += queue.send("ATFCSD${fc.data}")
            results += queue.send("ATFCSM${fc.mode ?: "1"}")
        }
        if (results.none { it.unsupported || it.timedOut }) this.flowControl = fc
        return results.last()
    }

    /** Restores the adapter to a neutral state after discovery sweeps. */
    suspend fun restoreNeutralState() {
        queue.send("ATAR")
        queue.send("ATSH7DF")
        queue.send("ATCAF1")
        queue.send("ATCFC1")
        queue.send("ATAL")
        queue.send("ATST32")
        queue.send("ATAT1")
    }

    fun commandQueue(): CommandQueue = queue
}
