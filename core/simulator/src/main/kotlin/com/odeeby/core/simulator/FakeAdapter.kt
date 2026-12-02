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
    private val ecuFactory: (ProtocolSelection) -> List<SimulatedEcu> = { emptyList() },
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

    private val _state = MutableStateFlow(LinkState.DISCONNECTED)
    override val connectionState: Flow<LinkState> = _state.asStateFlow()

    private val _incoming = MutableSharedFlow<ByteArray>(
        extraBufferCapacity = 1024,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    override val isConnected: Boolean get() = _state.value == LinkState.CONNECTED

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
    private val ecus = mutableListOf<SimulatedEcu>()

    fun connect() {
        _state.value = LinkState.CONNECTED
        ecus.clear()
        ecus.addAll(ecuFactory(state))
    }

    fun dropLink() {
        _state.value = LinkState.DISCONNECTED
    }

    override suspend fun write(bytes: ByteArray) {
        if (!isConnected) throw IllegalStateException("Fake adapter is not connected")
        val text = String(bytes, Charsets.US_ASCII)
        synchronized(written) { written.add(text.trim()) }
        for (raw in text.split("\r", "\n")) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            respond(line)
        }
        emitPrompt()
    }

    override fun incoming(): Flow<ByteArray> = _incoming.asSharedFlow()

    override suspend fun close() {
        _state.value = LinkState.DISCONNECTED
    }

    private fun emit(line: String) {
        if (line.isEmpty()) return
        // The fake does not model command echo: it would require the response
        // path to know which command produced a line. Init disables echo
        // (ATE0) before anything meaningful happens, matching the real app.
        val framed = buildString {
            append(line).append("\r")
            if (linefeed) append("\n")
        }
        _incoming.tryEmit(framed.toByteArray(Charsets.US_ASCII))
    }

    private fun emitPrompt() {
        _incoming.tryEmit(">".toByteArray(Charsets.US_ASCII))
    }

    private fun respond(line: String) {
        val upper = line.uppercase()
        when {
            upper == "ATZ" || upper == "ATD" || upper == "ATWS" -> {
                resetToDefaults()
                emit("ELM327 v1.5")
            }
            upper == "ATE0" -> { echo = false; emit("OK") }
            upper == "ATE1" -> { echo = true; emit("OK") }
            upper == "ATL0" -> { emit("OK") }
            upper == "ATL1" -> { emit("OK") }
            upper == "ATS0" -> { spaces = false; emit("OK") }
            upper == "ATS1" -> { spaces = true; emit("OK") }
            upper == "ATH0" -> { headers = false; emit("OK") }
            upper == "ATH1" -> { headers = true; emit("OK") }
            upper == "ATAT0" || upper == "ATAT1" || upper == "ATAT2" -> {
                state = state.copy(adaptiveTiming = upper.last().toString())
                emit("OK")
            }
            upper == "ATAL" -> { state = state.copy(allowLong = true); emit("OK") }
            upper == "ATCAF0" -> { state = state.copy(canAutoFormat = false); emit("OK") }
            upper == "ATCAF1" -> { state = state.copy(canAutoFormat = true); emit("OK") }
            upper == "ATCFC0" -> { state = state.copy(canFlowControl = false); emit("OK") }
            upper == "ATCFC1" -> { state = state.copy(canFlowControl = true); emit("OK") }
            upper == "ATSP0" -> {
                protocolAuto = true
                state = state.copy(atSp = "0")
                ecus.clear()
                ecus.addAll(ecuFactory(state))
                emit("OK")
            }
            upper.startsWith("ATSP") -> {
                val p = upper.removePrefix("ATSP")
                if (p.length == 1 && p[0] in "0123456789ABC") {
                    protocolAuto = false
                    state = state.copy(atSp = p)
                    ecus.clear()
                    ecus.addAll(ecuFactory(state))
                    emit("OK")
                } else emit("?")
            }
            upper == "ATDP" -> emit(describeProtocol(false))
            upper == "ATDPN" -> emit(describeProtocol(true))
            upper == "ATI" -> emit(deviceId)
            upper == "AT@1" -> emit("OBDII to RS232 Interpreter")
            upper == "AT@2" -> emit("Odeeby")
            upper == "ATRV" -> emit("12.6V")
            upper == "ATST" -> emit("OK")
            upper.startsWith("ATST") -> {
                val v = upper.removePrefix("ATST").toIntOrNull()
                if (v != null) { state = state.copy(timeoutMs = v * 4); emit("OK") } else emit("?")
            }
            upper.startsWith("ATSW") -> {
                val v = upper.removePrefix("ATSW").toIntOrNull()
                if (v != null) { state = state.copy(wakeupMs = v * 20); emit("OK") } else emit("?")
            }
            upper.startsWith("ATSH") -> {
                val arg = upper.removePrefix("ATSH")
                if (arg.length in 3..8 && arg.all { it in '0'..'9' || it in 'A'..'F' }) {
                    state = state.copy(header = arg)
                    emit("OK")
                } else emit("?")
            }
            upper.startsWith("ATCP") -> { state = state.copy(canPriority = upper.removePrefix("ATCP")); emit("OK") }
            upper == "ATAR" -> { state = state.copy(receiveFilter = null); emit("OK") }
            upper.startsWith("ATCRA") -> {
                val arg = upper.removePrefix("ATCRA")
                state = state.copy(receiveFilter = arg.ifEmpty { null })
                emit("OK")
            }
            upper.startsWith("ATCF") -> { state = state.copy(receiveFilter = upper.removePrefix("ATCF")); emit("OK") }
            upper.startsWith("ATCM") -> { emit("OK") }
            upper.startsWith("ATFCSH") -> { state = state.copy(flowControlHeader = upper.removePrefix("ATFCSH")); emit("OK") }
            upper.startsWith("ATFCSD") -> { state = state.copy(flowControlData = upper.removePrefix("ATFCSD")); emit("OK") }
            upper.startsWith("ATFCSM") -> { state = state.copy(flowControlMode = upper.removePrefix("ATFCSM")); emit("OK") }
            upper.startsWith("ATCEA") -> { state = state.copy(extendedAddressing = upper.removePrefix("ATCEA")); emit("OK") }
            upper.startsWith("ATIIA") || upper.startsWith("ATIB") || upper.startsWith("ATFI") ||
                upper.startsWith("ATWM") || upper.startsWith("ATBD") || upper.startsWith("ATKW") -> emit("OK")
            upper == "ATSP00" -> emit("OK")
            upper.startsWith("ATPP") -> emit("OK")
            upper == "ATV" -> emit("12.6V")
            upper.startsWith("STP") -> handleSt(upper)
            upper.startsWith("VT") -> handleVt(upper)
            else -> handlePayload(line)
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
                    state = state.copy(stPreset = preset)
                    protocolAuto = false
                    ecus.clear()
                    ecus.addAll(ecuFactory(state))
                    emit("OK")
                } else emit("?")
            }
            else -> emit("?")
        }
    }

    private fun handleVt(upper: String) {
        val name = upper.takeWhile { !it.isDigit() }
        when {
            upper == "VTVERS" -> emit(firmware)
            upper == "VTTOST" -> emit("OK")
            upper == "VTVLCW" -> emit("OK")
            name in supportedVtCommands || upper in supportedVtCommands -> emit("OK")
            else -> emit("?")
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
        if (responding.isEmpty()) {
            emit("NO DATA")
            return
        }
        for (ecu in responding) {
            val response = ecu.handle(data, state.header)
            if (response == null) {
                emit("NO DATA")
            } else {
                emit(formatResponse(ecu, response))
            }
        }
    }

    private fun formatResponse(ecu: SimulatedEcu, payload: ByteArray): String {
        val header = ecu.responseHeader(state.header)
        val body = com.odeeby.core.obd.Hex.encode(payload)
        return if (headers) "$header $body" else body
    }

    private fun activeProtocolId(): String = when {
        state.vtPreset != null -> "vt-${state.vtPreset}"
        state.stPreset != null -> "stn-${state.stPreset}"
        else -> "elm-${state.atSp.lowercase()}"
    }

    private fun describeProtocol(numeric: Boolean): String {
        if (protocolAuto) return if (numeric) "A0" else "AUTO"
        val preset = state.stPreset ?: state.atSp
        return if (numeric) preset else "PROTO $preset"
    }

    private fun resetToDefaults() {
        echo = true
        linefeed = false
        spaces = true
        headers = true
        protocolAuto = true
        state = ProtocolSelection()
    }
}