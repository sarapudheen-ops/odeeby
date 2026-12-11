package com.odeeby.core.obd

import java.time.Clock
import java.time.Duration
import java.time.Instant

/** The kind of operation a caller wants to perform on the vehicle. */
enum class AccessMode {
    /** Reads: mode 01-09, UDS 22/19/3E, etc. Always allowed. */
    READ,

    /** Clearing DTCs or resetting readiness. Destructive but well understood. */
    CLEAR_DTC,

    /** Routine control / actuator tests. Physical movement is possible. */
    ACTUATOR,

    /** Writing coding, adaptations or DIDs. */
    WRITE_CODING,

    /** Explicit ECU reset. */
    ECU_RESET,
}

/**
 * Commands that can break the link, alter the adapter, or leave the vehicle in
 * an unsafe state. Blocked in the app regardless of any grant.
 *
 * Keep this list conservative: a false positive costs an expert a terminal
 * command, a false negative can brick an adapter or an ECU.
 */
object CommandBlocklist {

    private val exact = setOf(
        // Adapter reset / defaults / bootloader-adjacent commands.
        "ATZ", "ATD", "ATD0", "ATD1", "ATWS", "ATFE", "ATSP00",
        "ATBR0", "ATBR1", "ATBR2", "ATBR3", "ATBR4", "ATBR5",
        "AT@2", "AT@3", "AT1", "AT2", "ATSR", "ATTA",
        "ATCS", "ATPC", "ATV",
        // STN link- or adapter-altering commands.
        "STBR", "STBRT", "STPO", "STPC", "STSL", "STSLEEP", "STWBR",
        "STPR", "STPR0", "STPR1", "STPR2",
        // Vgate vendor commands that alter the adapter.
        "VTFACT", "VTBOOT", "VTBR", "VTISO",
        // Programmable parameters.
        "ATPP", "ATPP2E", "ATPP2F", "ATPPFF", "ATPPFFON", "ATPPFFOFF",
        // CAN formatting that can make the bus unreadable.
        "ATCAF0", "ATCFC0", "ATCFC1",
        // Adapter buffer-dump / wake-up and baud probing. ATBD dumps the UART
        // buffer and can stall the adapter; the STN baud-rate probes are
        // covered by the ATBR/STBR fragments below.
        "ATBD", "ATBD96", "ATBD38", "ATBD19",
    )

    /**
     * Substrings that are never allowed through the terminal, whatever prefix
     * allowance would otherwise match them. These are the entries that a
     * broad "STP" or "ATB" allowance would let through by accident.
     */
    private val fragments = listOf(
        "ATPP", "ATBR", "STSL", "STWBR", "VTFACT", "VTBOOT",
        // STN baud-rate / baud-probe commands: STPBR sets the UART speed,
        // STPBRR only reports it, but the pair is safer to block together.
        "STPBR", "STBR", "ATBD", "ATIB", "ATWM", "ATKW", "ATSW",
        // Flow-control frames the user dictates: ATFCSD sets the DATA bytes the
        // adapter puts on the bus and ATFCSM2/3 make it transmit frames
        // unprompted. The app configures flow control itself for multi-frame
        // reads (AdapterSession.setFlowControl) from known-good constants, and
        // never routes it through the terminal; a user typing arbitrary bytes
        // into the terminal is a different thing and is refused.
        "ATFCS",
        // VT vendor macros that change the adapter's serial or init timing.
        "VTIMSP", "VTIIAP", "VTISOSI", "VTP291", "VTISO", "VTBR",
    )

    /**
     * Read-only command prefixes that are always allowed through the
     * terminal, even when an argument makes the full line differ from the
     * exact token (for example ATSH7E0 or ATCRA7E8).
     */
    private val allowedReadPrefixes = listOf(
        // Show the adapter's own state.
        "ATRV", "ATDP", "ATI", "AT@1", "AT@2",
        // CAN addressing: changing these changes routing, not the vehicle, and
        // a mechanic needs them to talk to one module. What is deliberately not
        // here: ATFCS* (frame authoring, blocked above), and the ATCF family -
        // ATCFhhh/ATCFC hhh take arbitrary filter bytes and ATCFC0/1 toggle
        // automatic flow control, none of which is a read. The session sends
        // ATCFC1 itself in restoreNeutralState(); the terminal does not need it.
        "ATSH", "ATCP", "ATCRA", "ATCM", "ATCEA", "ATAR",
        // Timing and formatting that only affects how answers are printed.
        "ATST", "ATAT", "ATAL", "ATCAF",
        // ELM protocol selection (ATSP0..C); the reset forms are blocked above.
        "ATSP",
        // STN read-only queries.
        "STVR", "STDI", "STI", "STIX", "STSN", "STBC", "STCAF",
        "STCFCPA", "STCFCP", "STCSEGR", "STCSEGT", "STCSWM", "STCTR",
        "STFA", "STPX", "STPTO", "STPTRQ", "STPRS",
        // Explicit STN protocol preset selection: "STP" followed by digits.
        "STP3", "STP4", "STP5", "STP6", "STP7", "STP8",
        // Vgate read-only version and test-state queries.
        "VTVERS", "VTTOST", "VTVLCW",
    )

    /**
     * True when a raw command line must not be sent from the terminal.
     *
     * Read-only diagnostic requests (a bare hex payload such as "0100" or
     * "22F190") are always allowed — they are the whole point of the tool.
     */
    fun isBlocked(rawCommand: String): Boolean {
        val cmd = rawCommand.trim().uppercase().replace(" ", "")
        if (cmd.isEmpty()) return false
        // Explicit block wins over any read-prefix allowance.
        if (cmd in exact) return true
        if (fragments.any { cmd.contains(it.replace(" ", "")) }) return true
        // Unknown AT/ST/VT commands are refused: the terminal is a diagnostic
        // tool, not a general adapter console. Bare read-only payloads pass.
        if (cmd.startsWith("AT") || cmd.startsWith("ST") || cmd.startsWith("VT")) {
            return allowedReadPrefixes.none { cmd == it || cmd.startsWith(it) }
        }
        return !isDiagnosticPayload(cmd)
    }

    /**
     * True when the payload's OBD/UDS/KWP service is one the terminal may send
     * without a grant. Unknown services are not read-only.
     */
    fun isReadOnlyService(service: String): Boolean =
        service.trim().uppercase() in READ_ONLY_SERVICES

    /** Bare hex diagnostic payloads: read-only services only. */
    private fun isDiagnosticPayload(cmd: String): Boolean {
        if (cmd.isEmpty() || !cmd.all { it in '0'..'9' || it in 'A'..'F' }) return false
        val service = cmd.take(2)
        return service in READ_ONLY_SERVICES && isAllowedServicePayload(cmd)
    }

    /**
     * Services the raw terminal may send without a grant. Everything that can
     * change state is excluded: OBD 04/08, UDS 11/14/27/28/2E/2F/31/34-37/
     * 3D/85 and KWP 3B. A mechanic who needs those uses a named, gated feature.
     */
    private val READ_ONLY_SERVICES = setOf(
        // OBD-II read modes.
        "01", "02", "03", "05", "06", "07", "09", "0A",
        // UDS reads, session control and keep-alive. Session control is
        // further restricted by [isAllowedServicePayload] to 1001/1003.
        "10", "19", "22", "23", "24", "3E",
        // KWP2000 reads. 0x32 (StopRoutineByLocalIdentifier) is a write and
        // is deliberately absent; 0x31 routine control is a write too.
        "1A", "21",
    )

    /**
     * Sub-function guard for services that are read-only only in part.
     *
     * UDS 0x10 is a session switch: default (1001) and extended (1003) are
     * read-context sessions a mechanic may need, while programming (1002) lets
     * an ECU accept new software and is always refused. Every other
     * sub-function is refused rather than guessed at.
     */
    fun isAllowedServicePayload(cmd: String): Boolean {
        val compact = cmd.trim().uppercase().replace(" ", "")
        if (!compact.startsWith("10")) return true
        return compact == "10" || compact == "1001" || compact == "1003"
    }

    /** Human-readable explanation for the terminal when a command is refused. */
    fun reasonFor(rawCommand: String): String {
        val cmd = rawCommand.trim().uppercase().replace(" ", "")
        return when {
            cmd.startsWith("10") ->
                "Only session 1001 (default) or 1003 (extended) may be typed; " +
                    "a programming session (1002) lets an ECU accept new software."
            cmd.startsWith("32") -> "0x32 stops a running routine and changes the vehicle state."
            cmd.contains("ATBD") -> "ATBD dumps the adapter's buffer and can stall the link."
            cmd.contains("ATFCS") ->
                "Flow-control commands set the bytes the adapter transmits. Read-only queries only."
            cmd.contains("STPBR") || cmd.contains("STBR") -> "Baud-rate commands can make the adapter unreachable until a power cycle."
            cmd.contains("ATPP") -> "Programmable parameter writes can change adapter protocol behaviour."
            cmd.contains("STSL") || cmd.contains("STSLEEP") ->
                "Sleep/low-power commands can drop the link. Wake the adapter and reconnect instead."
            cmd.contains("VTFACT") || cmd.contains("VTBOOT") ->
                "Factory reset / bootloader commands are never sent by the app. Use Vgate's updater."
            cmd.contains("ATBR") || cmd.contains("STBR") ->
                "Baud-rate changes can make the adapter unreachable until a power cycle."
            cmd.contains("ATZ") || cmd.contains("ATD") || cmd.contains("ATWS") ->
                "Adapter reset/defaults can clear the active protocol. Use the connection controls."
            else -> "This command is blocked because it can alter the adapter or the vehicle."
        }
    }
}

/**
 * A one-shot authorisation to perform one exact write, bound to one exact
 * request and ECU, valid for 60 seconds.
 *
 * Grants are created only after expert mode, an explicit confirmation and
 * fresh preconditions. They are consumed by the safety gate on first use.
 */
data class WriteGrant(
    val id: String,
    val mode: AccessMode,
    val ecuId: String,
    val request: ByteArray,
    val protocolId: String,
    val createdAt: Instant,
    val expiresAt: Instant,
    val preconditions: Preconditions,
    val reason: String,
) {
    fun matches(mode: AccessMode, ecuId: String, request: ByteArray, protocolId: String): Boolean =
        this.mode == mode &&
            this.ecuId == ecuId &&
            this.protocolId == protocolId &&
            this.request.contentEquals(request)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WriteGrant) return false
        return id == other.id &&
            mode == other.mode &&
            ecuId == other.ecuId &&
            request.contentEquals(other.request) &&
            protocolId == other.protocolId &&
            createdAt == other.createdAt &&
            expiresAt == other.expiresAt &&
            preconditions == other.preconditions &&
            reason == other.reason
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + mode.hashCode()
        result = 31 * result + ecuId.hashCode()
        result = 31 * result + request.contentHashCode()
        result = 31 * result + protocolId.hashCode()
        result = 31 * result + createdAt.hashCode()
        result = 31 * result + expiresAt.hashCode()
        result = 31 * result + preconditions.hashCode()
        result = 31 * result + reason.hashCode()
        return result
    }
}

/**
 * Snapshot of vehicle state taken immediately before a write.
 *
 * Unknown values are represented by null and always count as a failure:
 * "we could not tell" is never treated as "safe".
 */
data class Preconditions(
    val batteryVoltage: Double?,
    val ignitionOn: Boolean?,
    val engineRunning: Boolean?,
    val vehicleStationary: Boolean?,
    val capturedAt: Instant,
) {
    fun isFresh(now: Instant, maxAge: Duration = Duration.ofSeconds(10)): Boolean =
        !capturedAt.isAfter(now) && Duration.between(capturedAt, now) <= maxAge

    companion object {
        /** All-unknown preconditions: every gate that needs them fails. */
        fun unknown(now: Instant) = Preconditions(null, null, null, null, now)
    }
}

sealed interface WriteRequest {
    data class ClearDtc(
        val ecuId: String,
        val protocolId: String,
        val payload: ByteArray,
    ) : WriteRequest

    data class Actuator(
        val ecuId: String,
        val protocolId: String,
        val payload: ByteArray,
        val maxDurationSeconds: Int,
    ) : WriteRequest

    data class Coding(
        val ecuId: String,
        val protocolId: String,
        val did: Int,
        val payload: ByteArray,
        val backupRef: String,
    ) : WriteRequest

    data class EcuReset(
        val ecuId: String,
        val protocolId: String,
        val resetType: Int,
    ) : WriteRequest
}

sealed interface GateDecision {
    data class Allowed(val grant: WriteGrant) : GateDecision
    data class Denied(val reason: String) : GateDecision
}

/**
 * Supplies fresh vehicle state for write preconditions. Implementations read
 * ATRV, RPM and speed immediately before a write. A value that cannot be read
 * is null and therefore fails the gate.
 */
fun interface PreconditionProvider {
    suspend fun snapshot(): Preconditions
}

/**
 * The single choke point a write must pass: [evaluate] returns a
 * [GateDecision.Allowed] only after expert mode, fresh and safe preconditions,
 * an explicit confirmation and a request-bound [WriteGrant].
 *
 * NOT YET WIRED. No production code calls [evaluate]; the only callers are
 * tests. The app ships no write feature at all, so nothing can reach the bus
 * through a missing gate today. M6 is what connects this class to the session
 * layer, and until that happens this KDoc must not be read as proof that
 * writes are enforced.
 *
 * When it is wired, the raw terminal still has no path to a grant: [evaluate]
 * only accepts a [WriteRequest] built by a named feature with its own
 * preconditions.
 */
class SafetyGate(
    private val clock: Clock = Clock.systemUTC(),
    private val expertMode: () -> Boolean = { false },
    private val preconditionProvider: PreconditionProvider = PreconditionProvider {
        Preconditions.unknown(Instant.now(clock))
    },
) {
    private val grants = mutableMapOf<String, WriteGrant>()

    @Volatile
    private var confirmationHandler: (suspend (WriteRequest) -> Boolean)? = null

    fun setConfirmationHandler(handler: suspend (WriteRequest) -> Boolean) {
        confirmationHandler = handler
    }

    /**
     * Registers a grant that was created by a feature after its own explicit
     * confirmation. Used by the coding/service layers in M6.
     */
    fun register(grant: WriteGrant) {
        require(grant.mode != AccessMode.READ) { "Read requests do not need a grant" }
        grants[grant.id] = grant
    }

    fun revoke(grantId: String) {
        grants.remove(grantId)
    }

    fun activeGrants(): List<WriteGrant> = grants.values.sortedBy { it.createdAt }

    suspend fun evaluate(request: WriteRequest): GateDecision {
        if (!expertMode()) {
            return GateDecision.Denied("Expert mode is required for any write.")
        }
        return when (request) {
            is WriteRequest.ClearDtc -> evaluateClear(request)
            is WriteRequest.Actuator -> evaluateActuator(request)
            is WriteRequest.Coding -> evaluateCoding(request)
            is WriteRequest.EcuReset -> evaluateReset(request)
        }
    }

    /**
     * Consumes a grant for [request]. Returns the grant exactly once; a second
     * call for the same bytes returns null, so writes are never replayed.
     */
    fun consume(
        grantId: String,
        mode: AccessMode,
        ecuId: String,
        request: ByteArray,
        protocolId: String,
    ): WriteGrant? {
        val grant = grants[grantId] ?: return null
        val now = Instant.now(clock)
        if (now.isAfter(grant.expiresAt)) {
            grants.remove(grantId)
            return null
        }
        if (!grant.matches(mode, ecuId, request, protocolId)) return null
        grants.remove(grantId)
        return grant
    }

    private suspend fun evaluateClear(request: WriteRequest.ClearDtc): GateDecision {
        val preconditions = preconditionProvider.snapshot()
        checkPreconditions(preconditions, WriteRequirement.EngineOff)?.let { return GateDecision.Denied(it) }
        if (!confirm(request)) return GateDecision.Denied("Clearing codes was not confirmed.")
        return GateDecision.Allowed(
            newGrant(AccessMode.CLEAR_DTC, request.ecuId, request.payload, request.protocolId, preconditions),
        )
    }

    private suspend fun evaluateActuator(request: WriteRequest.Actuator): GateDecision {
        if (request.maxDurationSeconds !in 1..MAX_ACTUATOR_SECONDS) {
            return GateDecision.Denied("Actuator test duration must be 1-$MAX_ACTUATOR_SECONDS seconds.")
        }
        val preconditions = preconditionProvider.snapshot()
        checkPreconditions(preconditions, WriteRequirement.EngineOff)?.let { return GateDecision.Denied(it) }
        if (!confirm(request)) return GateDecision.Denied("Actuator test was not confirmed.")
        return GateDecision.Allowed(
            newGrant(AccessMode.ACTUATOR, request.ecuId, request.payload, request.protocolId, preconditions),
        )
    }

    private suspend fun evaluateCoding(request: WriteRequest.Coding): GateDecision {
        if (request.did in IDENTIFICATION_DIDS && request.did != 0xF198 && request.did != 0xF199) {
            return GateDecision.Denied(
                "Identification DID ${Integer.toHexString(request.did)} is read-only. Only F198/F199 may be written.",
            )
        }
        val preconditions = preconditionProvider.snapshot()
        checkPreconditions(preconditions, WriteRequirement.EngineOff)?.let { return GateDecision.Denied(it) }
        if (!confirm(request)) return GateDecision.Denied("Coding write was not confirmed.")
        return GateDecision.Allowed(
            newGrant(AccessMode.WRITE_CODING, request.ecuId, request.payload, request.protocolId, preconditions),
        )
    }

    private suspend fun evaluateReset(request: WriteRequest.EcuReset): GateDecision {
        val preconditions = preconditionProvider.snapshot()
        checkPreconditions(preconditions, WriteRequirement.EngineOff)?.let { return GateDecision.Denied(it) }
        if (!confirm(request)) return GateDecision.Denied("ECU reset was not confirmed.")
        return GateDecision.Allowed(
            newGrant(
                AccessMode.ECU_RESET,
                request.ecuId,
                byteArrayOf(0x11, request.resetType.toByte()),
                request.protocolId,
                preconditions,
            ),
        )
    }

    private fun checkPreconditions(p: Preconditions, requirement: WriteRequirement): String? {
        val now = Instant.now(clock)
        val voltage = p.batteryVoltage
        return when {
            !p.isFresh(now) -> "Vehicle state is stale. Re-read voltage and engine state."
            voltage == null -> "Battery voltage is unknown. Start the engine or charge the battery."
            voltage < MIN_WRITE_VOLTAGE ->
                "Battery voltage ${"%.1f".format(voltage)} V is below ${MIN_WRITE_VOLTAGE} V."
            p.ignitionOn != true -> "Ignition state is unknown or off."
            p.vehicleStationary != true -> "Vehicle must be stationary (speed unknown counts as a failure)."
            requirement == WriteRequirement.EngineOff && p.engineRunning != false ->
                "Engine must be off (running or unknown is not allowed)."
            requirement == WriteRequirement.EngineRunning && p.engineRunning != true ->
                "Engine must be running (off or unknown is not allowed)."
            else -> null
        }
    }

    private suspend fun confirm(request: WriteRequest): Boolean {
        val handler = confirmationHandler ?: return false
        return handler(request)
    }

    private fun newGrant(
        mode: AccessMode,
        ecuId: String,
        payload: ByteArray,
        protocolId: String,
        preconditions: Preconditions,
    ): WriteGrant {
        val now = Instant.now(clock)
        val grant = WriteGrant(
            id = java.util.UUID.randomUUID().toString(),
            mode = mode,
            ecuId = ecuId,
            request = payload.copyOf(),
            protocolId = protocolId,
            createdAt = now,
            expiresAt = now.plus(GRANT_TTL),
            preconditions = preconditions,
            reason = "Confirmed by user",
        )
        grants[grant.id] = grant
        return grant
    }

    enum class WriteRequirement { EngineOff, EngineRunning, Either }

    companion object {
        val GRANT_TTL: Duration = Duration.ofSeconds(60)
        const val MIN_WRITE_VOLTAGE = 11.5
        val IDENTIFICATION_DIDS: IntRange = 0xF180..0xF19F
        const val MAX_ACTUATOR_SECONDS = 120
    }
}
