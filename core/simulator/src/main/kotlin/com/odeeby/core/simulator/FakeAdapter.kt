package com.odeeby.core.simulator

import com.odeeby.core.obd.AdapterLink
import com.odeeby.core.obd.LinkState
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A software vLinker MC+.
 *
 * Implements the AT/ST/VT command surface the app uses, keeps protocol state,
 * and routes diagnostic payloads to whichever [SimulatedEcu] answers on the
 * currently selected protocol. Records every byte written so tests can assert
 * that no write reached the "bus" without a grant.
 *
 * This is deliberately an honest fake: it models ELM prompt framing, "?" for
 * unknown commands, "NO DATA" for silence, and the MC+ 2 KB UART limit.
 */
class FakeAdapter(
    private val firmware: String = "vLinker MC+ FW 2.2.92",
    private val deviceId: String = "vLinker MC+",
    private val supportedVtCommands: Set<String> = setOf("VTVERS", "VTTOST", "VTVLCW"),
    /**
     * The ECUs on the simulated vehicle, rebuilt whenever the bus changes.
     * The default is a two-ECU car: engine on 7E8 and transmission on 7E9.
     */
    private val ecuFactory: (ProtocolSelection) -> List<SimulatedEcu> = { selection ->
        val extended = selection.atSp == "7" || selection.atSp == "9"
        val id = "elm-${selection.atSp.lowercase()}"
        listOf(
            ObdEcu(protocolId = id, name = "Engine", canResponseId = if (extended) "18DAF110" else "7E8"),
            ObdEcu(protocolId = id, name = "Transmission", canResponseId = if (extended) "18DAF118" else "7E9"),
        )
    },
) : AdapterLink {

    data class ProtocolSelection(
        val atSp: String = "0",
        val stPreset: String? = null,
        val vtPreset: String? = null,
        val header: String? = null,
        val canPriority: String? = null,
        val receiveFilter: String? = null,
        val flowControlHeader: String? = null,
        val flowControlData: String? = null,
        val flowControlMode: String? = null,
        val extendedAddressing: String? = null,
        val canAutoFormat: Boolean = true,
        val canFlowControl: Boolean = true,
        val allowLong: Boolean = false,
        val adaptiveTiming: String = "1",
        val timeoutMs: Int = 200,
        val wakeupMs: Int = 0,
    )

    private val linkStateFlow = MutableStateFlow(LinkState.DISCONNECTED)
    override val connectionState: Flow<LinkState> = linkStateFlow.asStateFlow()

    private val incomingFlow = MutableSharedFlow<ByteArray>(
        extraBufferCapacity = 1024,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    override val isConnected: Boolean get() = linkStateFlow.value == LinkState.CONNECTED

    /** Every payload written to the adapter, in order, for test assertions. */
    val written = mutableListOf<String>()
    val busWrites = mutableListOf<String>()

    @Volatile
    var state: ProtocolSelection = ProtocolSelection()
        private set

    private var echo = true
    private var linefeed = false
    private var spaces = true
    private var headers = true
    private var protocolAuto = true

    /**
     * The protocol the adapter reports once it has found the bus, e.g. "6".
     * Null while nothing has answered yet, which is what a real adapter
     * prints as "A0" under ATDPN.
     */
    private var detectedProtocol: String? = null
    private val ecus = mutableListOf<SimulatedEcu>()

    fun connect() {
        linkStateFlow.value = LinkState.CONNECTED
        ecus.clear()
        ecus.addAll(ecuFactory(state))
    }

    fun dropLink() {
        linkStateFlow.value = LinkState.DISCONNECTED
    }

    override suspend fun write(bytes: ByteArray) {
        if (!isConnected) error("Fake adapter is not connected")
        val text = String(bytes, Charsets.US_ASCII)
        synchronized(written) { written.add(text.trim()) }
        for (raw in text.split("\r", "\n")) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (echo) emitRaw(line)
            respond(line)
        }
        emitPrompt()
    }

    private fun emitRaw(line: String) {
        incomingFlow.tryEmit((line + "\r").toByteArray(Charsets.US_ASCII))
    }

    override fun incoming(): Flow<ByteArray> = incomingFlow.asSharedFlow()

    override suspend fun close() {
        linkStateFlow.value = LinkState.DISCONNECTED
    }

    private fun emit(line: String) {
        if (line.isEmpty()) return
        val framed = buildString {
            append(line).append("\r")
            if (linefeed) append("\n")
        }
        incomingFlow.tryEmit(framed.toByteArray(Charsets.US_ASCII))
    }

    private fun emitPrompt() {
        incomingFlow.tryEmit(">".toByteArray(Charsets.US_ASCII))
    }

    private fun respond(line: String) {
        val upper = line.uppercase()
        when {
            handleSystemCommand(upper) -> Unit
            handleProtocolCommand(upper) -> Unit
            handleRoutingCommand(upper) -> Unit
            upper.startsWith("ST") -> handleSt(upper)
            upper.startsWith("VT") -> handleVt(upper)
            else -> handlePayload(line)
        }
    }

    private fun handleSystemCommand(upper: String): Boolean {
        when (upper) {
            "ATZ", "ATD", "ATWS" -> {
                resetToDefaults()
                emit("ELM327 v1.5")
            }
            "ATE0" -> {
                echo = false
                emit("OK")
            }
            "ATE1" -> {
                echo = true
                emit("OK")
            }
            "ATL0", "ATL1" -> {
                linefeed = upper == "ATL1"
                emit("OK")
            }
            "ATST", "ATCM" -> emit("OK")
            "ATS0" -> {
                spaces = false
                emit("OK")
            }
            "ATS1" -> {
                spaces = true
                emit("OK")
            }
            "ATH0" -> {
                headers = false
                emit("OK")
            }
            "ATH1" -> {
                headers = true
                emit("OK")
            }
            "ATAL" -> {
                state = state.copy(allowLong = true)
                emit("OK")
            }
            "ATCAF0" -> {
                state = state.copy(canAutoFormat = false)
                emit("OK")
            }
            "ATCAF1" -> {
                state = state.copy(canAutoFormat = true)
                emit("OK")
            }
            "ATCFC0" -> {
                state = state.copy(canFlowControl = false)
                emit("OK")
            }
            "ATCFC1" -> {
                state = state.copy(canFlowControl = true)
                emit("OK")
            }
            "ATI" -> emit(deviceId)
            "AT@1" -> emit("OBDII to RS232 Interpreter")
            "AT@2" -> emit("Odeeby")
            "ATRV", "ATV" -> emit("12.6V")
            else -> return false
        }
        return true
    }

    private fun handleProtocolCommand(upper: String): Boolean {
        when {
            upper == "ATSP0" || upper == "ATSP00" -> selectAtProtocol("0")
            upper == "ATSPA0" -> emit("?")
            upper.startsWith("ATSP") -> {
                val p = upper.removePrefix("ATSP")
                if (p.length == 1 && p[0] in "0123456789ABC") {
                    selectAtProtocol(p)
                } else {
                    emit("?")
                }
            }
            upper == "ATDP" -> emit(describeProtocol(false))
            upper == "ATDPN" -> emit(describeProtocol(true))
            upper.startsWith("ATAT") -> {
                state = state.copy(adaptiveTiming = upper.last().toString())
                emit("OK")
            }
            upper.startsWith("ATST") -> updateInt(upper.removePrefix("ATST")) { v -> state.copy(timeoutMs = v * 4) }
            upper.startsWith("ATSW") -> updateInt(upper.removePrefix("ATSW")) { v -> state.copy(wakeupMs = v * 20) }
            else -> return false
        }
        return true
    }

    private fun handleRoutingCommand(upper: String): Boolean {
        when {
            upper.startsWith("ATSH") -> {
                val arg = upper.removePrefix("ATSH")
                if (arg.length in 3..8 && arg.all { it in '0'..'9' || it in 'A'..'F' }) {
                    state = state.copy(header = arg)
                    emit("OK")
                } else {
                    emit("?")
                }
            }
            upper.startsWith("ATCP") -> {
                state = state.copy(canPriority = upper.removePrefix("ATCP"))
                emit("OK")
            }
            upper == "ATAR" -> {
                state = state.copy(receiveFilter = null)
                emit("OK")
            }
            upper.startsWith("ATCRA") -> {
                val arg = upper.removePrefix("ATCRA")
                state = state.copy(receiveFilter = arg.ifEmpty { null })
                emit("OK")
            }
            upper.startsWith("ATCF") -> {
                state = state.copy(receiveFilter = upper.removePrefix("ATCF"))
                emit("OK")
            }
            upper.startsWith("ATFCSH") -> {
                state = state.copy(flowControlHeader = upper.removePrefix("ATFCSH"))
                emit("OK")
            }
            upper.startsWith("ATFCSD") -> {
                state = state.copy(flowControlData = upper.removePrefix("ATFCSD"))
                emit("OK")
            }
            upper.startsWith("ATFCSM") -> {
                state = state.copy(flowControlMode = upper.removePrefix("ATFCSM"))
                emit("OK")
            }
            upper.startsWith("ATCEA") -> {
                state = state.copy(extendedAddressing = upper.removePrefix("ATCEA"))
                emit("OK")
            }
            upper.startsWith("ATIIA") || upper.startsWith("ATIB") || upper.startsWith("ATFI") ||
                upper.startsWith("ATWM") || upper.startsWith("ATBD") || upper.startsWith("ATKW") ||
                upper.startsWith("ATPP") -> emit("OK")
            else -> return false
        }
        return true
    }

    private fun selectAtProtocol(p: String) {
        protocolAuto = p == "0"
        detectedProtocol = null
        // An ATSP selection replaces a preset picked earlier; a real adapter
        // keeps only the protocol in force, so STPRS must not outlive it.
        state = state.copy(atSp = p, stPreset = null, vtPreset = null)
        ecus.clear()
        ecus.addAll(ecuFactory(state))
        emit("OK")
    }

    private fun updateInt(value: String, update: (Int) -> ProtocolSelection) {
        val v = value.toIntOrNull(16)
        if (v != null) {
            state = update(v)
            emit("OK")
        } else {
            emit("?")
        }
    }

    private fun handleSt(upper: String) {
        when {
            upper == "STPO" -> emit("OK")
            upper == "STPC" -> emit("OK")
            upper == "STPRS" -> emit(state.stPreset ?: "00")
            upper == "STPR" -> emit("OK")
            upper == "STPX" -> emit("OK")
            upper == "STDI" -> emit("STN2100")
            upper == "STI" -> emit(firmware)
            upper == "STVR" -> emit("5.6.20")
            upper == "STSN" -> emit("MC+")
            upper == "STBC" -> emit("0")
            upper == "STCAF" -> emit("OK")
            upper == "STCTR" -> emit("OK")
            upper.startsWith("STPBR") -> emit("OK")
            upper.startsWith("STPTO") -> emit("OK")
            upper.startsWith("STPTRQ") -> emit("OK")
            upper.startsWith("STP") -> {
                val preset = upper.removePrefix("STP")
                if (preset.toIntOrNull() != null) {
                    // An STN selector supersedes the previous ELM selection.
                    selectPreset(st = preset)
                } else {
                    emit("?")
                }
            }
            else -> emit("?")
        }
    }

    private fun selectPreset(st: String? = null, vt: String? = null) {
        state = state.copy(atSp = "0", stPreset = st, vtPreset = vt)
        protocolAuto = false
        detectedProtocol = null
        ecus.clear()
        ecus.addAll(ecuFactory(state))
        emit("OK")
    }

    private fun handleVt(upper: String) {
        val name = upper.takeWhile { !it.isDigit() }
        when {
            upper !in supportedVtCommands && name !in supportedVtCommands -> emit("?")
            upper == "VTVERS" -> emit(firmware)
            name == "VTP" -> {
                val preset = upper.removePrefix(name)
                if (preset.toIntOrNull() == null) emit("?") else selectPreset(vt = preset)
            }
            else -> emit("OK")
        }
    }

    private fun handlePayload(line: String) {
        val hex = line.replace(" ", "").uppercase()
        if (hex.isEmpty() || !hex.all { it in '0'..'9' || it in 'A'..'F' }) {
            emit("?")
            return
        }
        val data = try {
            com.odeeby.core.obd.Hex.decode(hex)
        } catch (_: IllegalArgumentException) {
            emit("?")
            return
        }
        // Record every diagnostic payload that would reach the vehicle bus.
        // Tests assert that only read-only payloads appear here.
        synchronized(busWrites) { busWrites.add(hex) }
        val responding = ecus.filter { it.protocolId == activeProtocolId() && it.accepts(state.header) }
        // Do not fabricate ISO-TP replies on vendor macros or raw/J1939 buses.
        if (responding.isEmpty() || state.vtPreset != null || state.atSp in setOf("A", "B", "C")) {
            emit("NO DATA")
            return
        }
        var received = false
        for (ecu in responding) {
            val response = ecu.handle(data, state.header) ?: continue
            if (protocolAuto) detectedProtocol = ELM_NUMBER_FOR_PROTOCOL
            emitResponse(ecu, response)
            received = true
        }
        if (!received) emit("NO DATA")
    }

    /**
     * Prints an ECU answer the way a real MC+ does for this protocol and
     * header setting: ISO-TP frames with padding on CAN, STN length line plus
     * numbered segments when auto-formatting is on, and legacy frames with
     * their check byte.
     */
    private fun emitResponse(ecu: SimulatedEcu, payload: ByteArray) {
        val protocol = currentProtocol()
        if (AdapterFraming.isCan(protocol)) emitCan(ecu, payload) else emitLegacy(ecu, protocol, payload)
    }

    private fun emitCan(ecu: SimulatedEcu, payload: ByteArray) {
        val id = ecu.responseHeader(state.header)
        val frames = AdapterFraming.canFrames(payload)
        if (!state.canAutoFormat) {
            frames.forEach { emit(body(it)) }
            return
        }
        if (!headers) {
            if (frames.size == 1) {
                emit(body(frames[0]))
            } else {
                AdapterFraming.stnSegments(payload).forEach { emit(it) }
            }
            return
        }
        frames.forEach { emit("$id ${body(it)}") }
    }

    private fun emitLegacy(ecu: SimulatedEcu, protocol: String, payload: ByteArray) {
        val messages = if (payload.isNotEmpty() && payload[0].toInt() and 0xFF == 0x49) {
            ObdEcu.splitMessages(payload)
        } else {
            listOf(payload)
        }
        val address = legacyAddressOf(ecu)
        for (message in messages) {
            val frame = AdapterFraming.legacyFrame(protocol, address, message)
            if (headers) {
                val headerText = frame.take(3).joinToString("") { "%02X".format(it.toInt() and 0xFF) }
                emit("$headerText ${body(frame.drop(3).toByteArray())}")
            } else {
                emit(body(message))
            }
        }
    }

    /**
     * The source address used in the legacy header. On a legacy bus the first
     * ECU answers as 0x10 and the second as 0x18, the addresses a real K-line
     * car uses, so the two can be told apart there exactly as on CAN.
     */
    private fun legacyAddressOf(ecu: SimulatedEcu): Int = if (ecus.indexOf(ecu) == 1) 0x18 else 0x10

    /** The protocol number the adapter is actually speaking. */
    private fun currentProtocol(): String =
        if (protocolAuto) detectedProtocol ?: ELM_NUMBER_FOR_PROTOCOL else state.stPreset ?: state.atSp

    private fun body(bytes: ByteArray): String =
        if (spaces) bytes.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) } else com.odeeby.core.obd.Hex.encode(bytes)

    companion object {
        /** Protocol number an ISO 15765 11-bit/500 vehicle reports under ATSP0. */
        const val ELM_NUMBER_FOR_PROTOCOL = "6"
    }

    private fun activeProtocolId(): String = when {
        state.vtPreset != null -> "vt-${state.vtPreset}"
        state.stPreset != null -> "stn-${state.stPreset}"
        else -> "elm-${state.atSp.lowercase()}"
    }

    private fun describeProtocol(numeric: Boolean): String =
        AdapterFraming.dpn(protocolAuto, detectedProtocol, state.vtPreset ?: state.stPreset ?: state.atSp, numeric)

    private fun resetToDefaults() {
        detectedProtocol = null
        echo = true
        linefeed = false
        spaces = true
        headers = true
        protocolAuto = true
        state = ProtocolSelection()
        ecus.clear()
        ecus.addAll(ecuFactory(state))
    }
}
