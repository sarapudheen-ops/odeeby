package com.odeeby.core.obd

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
    val skippedCommands: List<String> = emptyList(),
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
        appendLine("Commands deliberately skipped: ${skippedCommands.joinToString(", ").ifEmpty { "none" }}")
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
    private val operationMutex = Mutex()

    @Volatile
    private var terminalStateDirty = false

    private val _capabilities = MutableStateFlow<CapabilityReport?>(null)
    val capabilities: StateFlow<CapabilityReport?> = _capabilities.asStateFlow()

    private val _protocol = MutableStateFlow<Protocol?>(null)
    val protocol: StateFlow<Protocol?> = _protocol.asStateFlow()

    private var header: String? = null
    private var receiveFilter: String? = null
    private var flowControl: FlowControl? = null

    /**
     * The bus the adapter is actually talking on, established once per
     * connection by [detectBus] and read by every diagnostic request.
     *
     * Header policy: ATH1 stays on for the whole session. ECU ids are needed
     * to merge multi-ECU answers, and ISO-TP reassembly needs the frames
     * grouped per ECU, so turning headers off for reads would cost more than
     * it saves. The assembler handles every shape either way.
     */
    private val _activeBus = MutableStateFlow(BusFamily.UNKNOWN)
    val activeBus: BusFamily get() = _activeBus.value

    /** How the bus was established, for the self-test report. */
    @Volatile
    var busDetectionSource: String? = null
        private set

    data class FlowControl(val header: String, val data: String, val mode: String?)

    fun start() = queue.start()

    fun close() = queue.close()

    suspend fun sendRaw(text: String, timeoutMs: Long = AdapterCommand.DEFAULT_TIMEOUT_MS): CommandResult =
        queue.send(text, timeoutMs)

    /**
     * Serialises a complete high-level operation, not just its individual AT
     * commands. A self-test must not change protocol between two vehicle reads,
     * and a terminal command must not change headers during either operation.
     */
    suspend fun <T> withExclusiveAccess(block: suspend () -> T): T = operationMutex.withLock { block() }

    /**
     * Sends one reviewed terminal command. Terminal settings remain in place
     * for subsequent terminal reads; the next vehicle read or self-test restores
     * a neutral routing/formatting state before it starts.
     */
    suspend fun sendTerminal(text: String): CommandResult = withExclusiveAccess {
        try {
            sendRaw(text).also { result -> trackTerminalProtocol(text, result) }
        } finally {
            if (terminalRestoreRequired(text)) terminalStateDirty = true
        }
    }

    /** Called only while holding [withExclusiveAccess] for a non-terminal operation. */
    suspend fun restoreTerminalStateIfNeeded() {
        if (!terminalStateDirty) return
        withContext(NonCancellable) {
            restoreNeutralState()
            detectBus()
            terminalStateDirty = false
        }
    }

    private fun trackTerminalProtocol(text: String, result: CommandResult) {
        if (!result.acknowledged) return
        val command = text.trim().uppercase().replace(" ", "")
        val selected = Protocols.all.firstOrNull { Protocols.selectCommand(it).uppercase() == command } ?: return
        _protocol.value = selected
        _activeBus.value = selected.bus
        busDetectionSource = "terminal selected ${selected.id}"
    }

    private fun terminalRestoreRequired(text: String): Boolean {
        val command = text.trim().uppercase().replace(" ", "")
        val adapterCommand = command.startsWith("AT") || command.startsWith("ST") || command.startsWith("VT")
        return adapterCommand && command !in TERMINAL_READ_ONLY_QUERIES
    }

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
        if (!ath1.acknowledged) {
            notes.add("ATH1 was not acknowledged; header display may be wrong")
            ok = false
        }
        _protocol.value = null
        _activeBus.value = BusFamily.UNKNOWN
        busDetectionSource = null
        val atsp0 = queue.sendTolerant("ATSP0")
        if (!atsp0.acknowledged) {
            notes.add("ATSP0 was not acknowledged; protocol auto-search unavailable")
            ok = false
        } else {
            _protocol.value = Protocols.elmPresets.first { it.id == "elm-0" }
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

        val detected = detectBus()
        notes.addAll(detected)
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
            skippedCommands = SKIPPED_PROBES,
        )
        return ok
    }

    private suspend fun probeStCommands(): Pair<List<String>, List<String>> {
        // STPO and STPC are deliberately not probed: they can close the
        // protocol / drop the link. STPBR (baud) and STPTO (timeout) writes
        // are also skipped; only read-only queries are used here.
        //
        // STPBRR is the one probe the terminal would refuse. It is a read-only
        // report of the current OBD protocol baud rate, so init may send it;
        // CommandBlocklist bans the "STPBR" substring to catch the *setting*
        // form, and STPBRR matches as a side effect. The over-match is
        // deliberate on that side - a terminal does not need a baud report -
        // so the asymmetry is left in place rather than widening the allowlist.
        val probes = listOf("STPBRR", "STVR", "STDI", "STI", "STSN")
        val supported = mutableListOf<String>()
        val unsupported = mutableListOf<String>()
        for (p in probes) {
            val r = queue.sendTolerant(p)
            if (r.unsupported || r.timedOut) unsupported.add(p) else supported.add(p)
        }
        return supported to unsupported
    }

    private suspend fun probeVtCommands(): Pair<List<String>, List<String>> {
        // Only the small set used as read-only queries by the app is sent.
        // Protocol-selection, timing, bootloader and undocumented vendor macros
        // are reported as deliberately skipped, never "probed" for side effects.
        val readOnlyProbes = listOf("VTVERS")
        val supported = mutableListOf<String>()
        val unsupported = mutableListOf<String>()
        for (p in readOnlyProbes) {
            val r = queue.sendTolerant(p)
            if (r.unsupported || r.timedOut) unsupported.add(p) else supported.add(p)
        }
        return supported to unsupported
    }

    /**
     * Asks the adapter, not the car, whether it accepts long messages.
     *
     * The previous version sent 48- and 1023-byte UDS ReadDataByIdentifier
     * requests to the vehicle. That is a diagnostic request the car has to
     * process, and a padded request can be rejected or answered noisily by a
     * real ECU. ATAL is an adapter setting, so it puts nothing on the bus.
     * Anything left unproven is "unknown".
     *
     * The buffer size is deliberately not probed. A bare STBRR is not an STN
     * command: the read-only report is STPBRR, and STBRR matches the
     * blocklisted STBR (baud) fragment. The size is only used for the
     * "supported (~N bytes)" label, so it stays unknown rather than sending a
     * command the app would refuse from its own terminal.
     */
    private suspend fun probeLongRequests(): Pair<Boolean?, Int?> {
        val atal = queue.sendTolerant("ATAL")
        if (atal.unsupported) return false to null
        if (atal.timedOut) return null to null
        return true to null
    }

    /**
     * Establishes which bus the adapter is on.
     *
     * When a protocol was selected explicitly its [Protocol.bus] is the answer.
     * Under automatic search the adapter only knows after a successful
     * request, so one short read of the supported-PID bitmap is sent and the
     * reported protocol number (ATDPN, e.g. "A6") is mapped. If nothing
     * answers, the bus stays UNKNOWN and the assembler decides per line.
     */
    suspend fun detectBus(): List<String> {
        val notes = mutableListOf<String>()
        val selected = _protocol.value
        if (selected != null && selected.bus != BusFamily.UNKNOWN) {
            _activeBus.value = selected.bus
            busDetectionSource = "selected protocol ${selected.id}"
            return notes
        }
        _activeBus.value = BusFamily.UNKNOWN
        busDetectionSource = "detecting"
        val probe = queue.sendTolerant("0100", AdapterCommand.LONG_TIMEOUT_MS)
        if (probe.timedOut) {
            notes.add("Bus detection: no answer to 0100; treating the bus as unknown")
            busDetectionSource = "unanswered"
            return notes
        }
        val dpn = queue.sendTolerant("ATDPN")
        val answer = dpn.firstLine.trim()
        val family = busFamilyOfDpn(answer)
        _activeBus.value = family
        busDetectionSource = if (isNoProtocol(answer)) "no protocol reported" else "ATDPN=$answer"
        if (family == BusFamily.UNKNOWN) {
            notes.add("Bus detection: adapter reported '$answer'; treating the bus as unknown")
        }
        return notes
    }

    /** Re-reads ATDPN, for callers that changed the protocol outside [detectBus]. */
    suspend fun refreshBus(): BusFamily {
        val answer = queue.sendTolerant("ATDPN").firstLine.trim()
        val family = busFamilyOfDpn(answer)
        if (family != BusFamily.UNKNOWN) {
            _activeBus.value = family
            busDetectionSource = "ATDPN=$answer"
        }
        return _activeBus.value
    }

    /**
     * Puts the adapter's own command timeout back to the default. A legacy
     * mode 09 read raises it per request; this keeps the next request quick.
     */
    suspend fun restoreDefaultTimeout() {
        queue.sendTolerant("ATST32")
    }

    /** Raises the adapter's own timeout for one slow legacy read. */
    suspend fun raiseTimeout(units: String = "ATST64") {
        queue.sendTolerant(units)
    }

    /** Selects a protocol and records the choice. Read-only. */
    suspend fun selectProtocol(protocol: Protocol): CommandResult {
        val result = queue.send(Protocols.selectCommand(protocol))
        if (result.acknowledged) {
            _protocol.value = protocol
            if (protocol.bus == BusFamily.UNKNOWN) {
                detectBus()
            } else {
                _activeBus.value = protocol.bus
                busDetectionSource = "selected protocol ${protocol.id}"
            }
        }
        return result
    }

    suspend fun setHeader(header: String): CommandResult {
        val r = queue.send("ATSH$header")
        if (r.acknowledged) this.header = header
        return r
    }

    suspend fun setReceiveFilter(filter: String?): CommandResult {
        val r = if (filter == null) queue.send("ATAR") else queue.send("ATCRA$filter")
        if (r.acknowledged) this.receiveFilter = filter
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
        if (results.all { it.acknowledged }) this.flowControl = fc
        return results.last()
    }

    /** Restores the adapter to a neutral state after discovery sweeps. */
    suspend fun restoreNeutralState() {
        queue.send("ATAR")
        queue.send("ATSH7DF")
        queue.send("ATCAF1")
        queue.send("ATCFC1")
        queue.send("ATE0")
        queue.send("ATL0")
        queue.send("ATS0")
        queue.send("ATH1")
        queue.send("ATAL")
        queue.send("ATST32")
        queue.send("ATAT1")
        header = "7DF"
        receiveFilter = null
        flowControl = null
    }

    fun commandQueue(): CommandQueue = queue

    companion object {
        private val TERMINAL_READ_ONLY_QUERIES = setOf(
            "ATRV", "ATDP", "ATDPN", "ATI", "AT@1", "STVR", "STDI", "STI", "STIX", "STSN", "VTVERS",
        )

        private val SKIPPED_PROBES = listOf(
            "VTIMSP", "VTIIAP", "VTISOSI", "VTP291", "VTISO", "VTBR", "VTFACT", "VTBOOT", "STFA",
            "STPTRQ", "STCAF", "STCSEGR", "STCSWM", "STCTR", "STIX", "STBC", "VTTOST", "VTVLCW",
        )
    }
}
