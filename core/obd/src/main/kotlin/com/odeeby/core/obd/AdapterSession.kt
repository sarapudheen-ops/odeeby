package com.odeeby.core.obd

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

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
    /** ATAL acknowledgement alone is not evidence of a tested payload length. */
    val longRequestSummary: String
        get() = when (longRequestSupported) {
            true -> maxLongRequestBytes?.let { "Up to $it bytes" } ?: "Setting accepted; limit untested"
            false -> "Setting unsupported"
            null -> "Not confirmed"
        }

    fun toText(): String = buildString {
        appendLine("Odeeby adapter capability report")
        appendLine("Adapter: ${adapterName ?: "unknown"}")
        appendLine("Device ID: ${deviceId ?: "unknown"}")
        appendLine("Firmware (VTVERS): ${firmwareVersion ?: "not reported"}")
        appendLine("STN firmware (STVR): ${stnFirmware ?: "not reported"}")
        appendLine("STN device (STDI): ${stnDevice ?: "not reported"}")
        appendLine("Battery: ${batteryVoltage ?: "unknown"}")
        appendLine("Protocol: ${protocolDescription ?: "unknown"} (${protocolNumber ?: "?"})")
        appendLine("Long requests: $longRequestSummary")
        appendLine("ST commands supported: ${supportedStCommands.joinToString(", ").ifEmpty { "none" }}")
        appendLine("VT commands supported: ${supportedVtCommands.joinToString(", ").ifEmpty { "none" }}")
        appendLine("VT commands unavailable or skipped: ${unsupportedVtCommands.joinToString(", ").ifEmpty { "none" }}")
        for (n in notes) appendLine("note: $n")
    }
}

/**
 * One physical connection. Operations which temporarily change configuration
 * keep the lock until restoration, not just until the next adapter prompt.
 * The terminal never receives the queue or an unguarded configuration API.
 */
class AdapterSession(
    link: AdapterLink,
    scope: CoroutineScope,
    val rawLog: RawLog = RawLog(),
) {
    val id = nextId.incrementAndGet()
    private val queue = CommandQueue(link, scope, rawLog)
    private val operation = Mutex()
    private val _capabilities = MutableStateFlow<CapabilityReport?>(null)
    val capabilities: StateFlow<CapabilityReport?> = _capabilities.asStateFlow()
    private val _protocol = MutableStateFlow<Protocol?>(null)
    val protocol: StateFlow<Protocol?> = _protocol.asStateFlow()
    private var header: String? = null
    private var receiveFilter: String? = null

    @Volatile
    private var negotiatedSelector: String? = null

    @Volatile
    var activeBus: BusFamily = BusFamily.UNKNOWN
        private set

    @Volatile
    var busDetectionSource: String? = null
        private set

    val isOpen: Boolean get() = queue.isOpen

    fun start() = queue.start()

    fun close() = queue.close()

    internal suspend fun awaitClosed() = queue.awaitClosed()

    internal suspend fun <T> exclusive(block: suspend () -> T): T = operation.withLock { block() }

    /** Final check for all public raw calls, including calls outside the terminal UI. */
    suspend fun sendRaw(text: String, timeoutMs: Long = AdapterCommand.DEFAULT_TIMEOUT_MS): CommandResult = exclusive {
        val command = text.trim().uppercase().replace(" ", "")
        when {
            CommandBlocklist.isBlocked(text) -> refused(text, CommandBlocklist.reasonFor(text))
            CommandBlocklist.isAdapterQuery(command) -> adapterQuery(command, timeoutMs)
            !canRead(command) -> refused(text, PROTOCOL_UNAVAILABLE)
            else -> queue.send(command, timeoutMs)
        }
    }

    private suspend fun adapterQuery(command: String, timeoutMs: Long): CommandResult {
        val result = queue.send(command, timeoutMs)
        // A read-only query can reveal a change made outside this session.
        // Never keep dispatching under the old framing after observing it.
        val preset = _protocol.value
        val expected = when {
            command == "ATDPN" && preset?.id == "elm-0" -> negotiatedSelector?.takeIf(::isAutomaticObd)
            command == "ATDPN" && preset?.source == ProtocolSource.ELM -> preset.preset
            command == "STPRS" && preset?.source == ProtocolSource.STN -> preset.preset
            else -> null
        }
        if (expected != null && result.singleData != expected) close()
        return result
    }

    // An OK to ATSP0 enables just the fixed negotiation probe. It is not
    // evidence that the adapter found an OBD bus (or any bus at all).
    internal val vehicleReadsAvailable: Boolean
        get() {
            val selected = _protocol.value ?: return false
            return selected.supportsObdReads && (selected.id != "elm-0" || isAutomaticObd(negotiatedSelector))
        }

    private fun canRead(command: String): Boolean {
        if (!vehicleReadsAvailable) return false
        return when (command.take(2)) {
            "19", "22" -> activeBus.framing == BusFraming.CAN
            "1A", "21" -> activeBus == BusFamily.KWP2000
            else -> true
        }
    }

    private fun refused(text: String, reason: String) =
        CommandResult(text, emptyList(), 0, timedOut = false, cancelled = true, error = reason)

    /** Keep the framing and any temporary timeout bound to this exact exchange. */
    internal suspend fun readObd(text: String, timeoutMs: Long): ObdReply = exclusive {
        if (!CommandBlocklist.isObdRead(text) || !canRead(text)) return@exclusive notRead(PROTOCOL_UNAVAILABLE)
        val extended = timeoutMs > AdapterCommand.DEFAULT_TIMEOUT_MS
        try {
            if (extended && !queue.send("ATST64").acknowledged) return@exclusive notRead("Could not set legacy timeout")
            ObdReply.parse(queue.send(text, timeoutMs), activeBus)
        } finally {
            // Cancellation may land after the adapter applied the setting but
            // before the caller received OK. Restore even in that case.
            if (extended) {
                withContext(NonCancellable) {
                    if (isOpen && !queue.send("ATST32").acknowledged) close()
                }
            }
        }
    }

    private fun notRead(reason: String) = ObdReply(emptyList(), listOf(ReadIssue(ReadState.NOT_READ, reason)))

    /** Stop before any vehicle traffic if the required setup was refused. */
    suspend fun initialize(): Boolean = exclusive {
        start()
        _capabilities.value = null
        exchange("ATZ", AdapterCommand.LONG_TIMEOUT_MS)
        exchange("ATE0")
        exchange("ATL0")
        exchange("ATS0")
        if (!exchange("ATH1").acknowledged) return@exclusive false
        if (!select(Protocols.elmPresets.first()).acknowledged) return@exclusive false
        if (!exchange("ATCAF1").acknowledged) return@exclusive false

        val ati = query("ATI")
        val deviceId = query("AT@1")
        val firmware = query("VTVERS")
        val st = listOf("STI", "STDI", "STVR", "STIX", "STSN", "STBC").associateWith { query(it) }
        val volts = query("ATRV")?.takeIf { AdapterManager.parseVoltage(it) != null }
        // Auto search only negotiates a protocol AFTER the first request.
        exchange("0100", AdapterCommand.LONG_TIMEOUT_MS)
        val dpn = query("ATDPN")
        recordDetection(dpn)
        val description = query("ATDP")
        val longRead = exchange("ATAL")
        val notes = buildList {
            if (!vehicleReadsAvailable) add(PROTOCOL_UNAVAILABLE)
        }
        _capabilities.value = CapabilityReport(
            adapterName = ati,
            deviceId = deviceId,
            firmwareVersion = firmware ?: st["STI"],
            stnFirmware = st["STVR"],
            stnDevice = st["STDI"],
            batteryVoltage = volts,
            protocolDescription = description,
            protocolNumber = dpn,
            supportedStCommands = st.filterValues { it != null }.keys.toList(),
            supportedVtCommands = if (firmware != null) listOf("VTVERS") else emptyList(),
            unsupportedVtCommands = buildList {
                if (firmware == null) add("VTVERS")
                // Some of these names are selectors or timing changes, not queries.
                for (name in SKIPPED_MACROS) add("$name (not probed)")
            },
            longRequestSupported = when {
                longRead.acknowledged -> true
                longRead.unsupported -> false
                else -> null
            },
            maxLongRequestBytes = null,
            notes = notes,
        )
        isOpen
    }

    private fun recordDetection(dpn: String?) {
        negotiatedSelector = dpn
        activeBus = if (dpn?.startsWith("A") == true) busFamilyOfDpn(dpn) else BusFamily.UNKNOWN
        busDetectionSource = if (isNoProtocol(dpn.orEmpty())) "no protocol reported" else "ATDPN=$dpn"
    }

    // The sweep already owns the operation lock. It can ask for information,
    // a single fixed probe on an eligible preset, or validated OBD captures;
    // it never receives an unchecked send primitive.
    internal suspend fun query(command: String): String? {
        require(CommandBlocklist.isAdapterQuery(command))
        return exchange(command).singleData
    }

    internal suspend fun probe(protocol: Protocol): CommandResult {
        require(Protocols.byId(protocol.id) == protocol && protocol.supportsObdReads)
        return exchange("0100", AdapterCommand.LONG_TIMEOUT_MS)
    }

    internal suspend fun capture(request: String): CommandResult {
        require(CommandBlocklist.isObdRead(request) && canRead(request))
        return exchange(request)
    }

    /** Configuration and sweep operations only. The caller must own [exclusive]. */
    private suspend fun exchange(text: String, timeoutMs: Long = AdapterCommand.DEFAULT_TIMEOUT_MS): CommandResult {
        check(isOpen) { "Adapter disconnected" }
        val result = queue.send(text, timeoutMs)
        check(result.completed && isOpen) { result.error ?: "Adapter disconnected" }
        return result
    }

    // The adapter might already have applied a setting when the caller is
    // cancelled. Without the acknowledgement the previous state is unsafe.
    private suspend fun configure(block: suspend () -> CommandResult): CommandResult = exclusive {
        try {
            block().also { if (!it.acknowledged) close() }
        } catch (cancelled: CancellationException) {
            close()
            throw cancelled
        }
    }

    suspend fun selectProtocol(protocol: Protocol): CommandResult = configure { select(protocol) }

    private suspend fun select(protocol: Protocol): CommandResult {
        val result = selectPreset(protocol)
        if (result.acknowledged) {
            _protocol.value = protocol
            negotiatedSelector = null
            activeBus = protocol.bus
            busDetectionSource = if (activeBus == BusFamily.UNKNOWN) null else "selected protocol ${protocol.id}"
        }
        return result
    }

    internal suspend fun selectPreset(protocol: Protocol): CommandResult {
        require(Protocols.byId(protocol.id) == protocol && protocol.source != ProtocolSource.VT) { "Unverified selector" }
        return exchange(Protocols.selectCommand(protocol))
    }

    suspend fun setHeader(header: String): CommandResult = configure {
        require(ADDRESS.matches(header))
        exchange("ATSH$header").also { if (it.acknowledged) this.header = header }
    }

    suspend fun setReceiveFilter(filter: String?): CommandResult = configure {
        require(filter == null || ADDRESS.matches(filter))
        exchange(if (filter == null) "ATAR" else "ATCRA$filter").also { if (it.acknowledged) receiveFilter = filter }
    }

    /** Never infer the original bit rate, init variant or auto selection from a bus family. */
    internal suspend fun readSelector(original: Protocol, expected: String? = negotiatedSelector): String {
        val selector = if (original.source == ProtocolSource.STN) query("STPRS") else query("ATDPN")
        val matches = if (original.id == "elm-0") {
            isAutomaticObd(selector) && selector == expected
        } else {
            selector == original.preset
        }
        if (!matches) {
            close()
            error("Cannot verify the active protocol. Reconnect the adapter.")
        }
        return requireNotNull(selector)
    }

    internal suspend fun restore(original: Protocol, selector: String) {
        try {
            check(selectPreset(original).acknowledged)
            check(exchange("ATH1").acknowledged)
            check(exchange("ATCAF1").acknowledged)
            header?.let { check(exchange("ATSH$it").acknowledged) }
            receiveFilter?.let { check(exchange("ATCRA$it").acknowledged) }
            if (original.id == "elm-0") exchange("0100", AdapterCommand.LONG_TIMEOUT_MS)
            readSelector(original, selector)
            if (original.id == "elm-0") recordDetection(selector)
        } catch (e: Exception) {
            close()
            throw IllegalStateException("Protocol restoration failed. Reconnect the adapter.", e)
        }
    }

    private companion object {
        const val PROTOCOL_UNAVAILABLE = "No verified protocol for this read. Check the vehicle connection and reconnect."
        val nextId = AtomicLong()
        val ADDRESS = Regex("(?:[0-7][0-9A-F]{2}|[0-9A-F]{6}|[01][0-9A-F]{7})")
        val SKIPPED_MACROS = listOf("VTTOST", "VTVLCW", "VTIMSP", "VTIIAP", "VTISOSI", "VTP291", "VTISO", "VTBR", "VTFACT", "VTBOOT")
    }
}
