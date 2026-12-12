package com.odeeby.core.obd

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** The kind of operation a caller wants to perform on the vehicle. */
enum class AccessMode {
    /** Passive diagnostic reads only. */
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

    // Full-line, bounded grammars. A prefix is not an authorization: e.g. an
    // extra byte could be another parameter, or could turn a query into a setter.
    private val queries = setOf("ATRV", "ATDP", "ATDPN", "ATI", "AT@1", "STI", "STVR", "STDI", "STIX", "STSN", "STBC", "STPRS", "VTVERS")
    private val obd = Regex("(?:(?:01|06|09)[0-9A-F]{2}|02[0-9A-F]{4}|03|07|0A)")
    private val extended = Regex("(?:22[0-9A-F]{4}|19(?:01|02)[0-9A-F]{2}|(?:1A|21)[0-9A-F]{2})")
    private val services = setOf("01", "02", "03", "06", "07", "09", "0A", "19", "22", "1A", "21")

    internal fun isAdapterQuery(command: String): Boolean = command in queries

    internal fun isObdRead(command: String): Boolean = obd.matches(command)

    fun isBlocked(rawCommand: String): Boolean {
        if (rawCommand.length > 32 || !Hex.isPrintableAscii(rawCommand)) return true
        val compact = rawCommand.uppercase().replace(" ", "")
        return !isAdapterQuery(compact) && !isAllowedServicePayload(compact)
    }

    fun isReadOnlyService(service: String): Boolean = service.trim().uppercase() in services

    fun isAllowedServicePayload(cmd: String): Boolean {
        val compact = cmd.uppercase().replace(" ", "")
        return isObdRead(compact) || extended.matches(compact)
    }

    /** Human-readable explanation for the terminal when a command is refused. */
    fun reasonFor(rawCommand: String): String {
        val cmd = rawCommand.trim().uppercase().replace(" ", "")
        return when {
            cmd.startsWith("10") || cmd.startsWith("3E") -> "Changing or extending a diagnostic session is not a passive read."
            cmd.startsWith("ATSP") || cmd.startsWith("ATSH") || cmd.startsWith("STP") && !cmd.startsWith("STPBR") ->
                "Protocol and routing changes are not allowed from the terminal."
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
            else -> "Only supported adapter queries and complete, read-only diagnostic requests are allowed."
        }
    }
}

/** A session generation, vehicle and exact routing observed by the session owner, not the caller. */
data class WriteContext(val sessionId: Long, val vehicleId: String, val ecuId: String, val protocolId: String) {
    init {
        require(sessionId > 0 && vehicleId.isNotBlank() && ecuId.isNotBlank() && protocolId.isNotBlank())
    }
}

/**
 * Receipt for an evaluated operation. There is no public registration path.
 * A receipt is not a dispatch authorization: the owner must still consume it.
 */
class WriteGrant internal constructor(
    val context: WriteContext,
    val mode: AccessMode,
    request: ByteArray,
    val createdAt: Instant,
    val expiresAt: Instant,
    val preconditions: Preconditions,
    val maxDurationSeconds: Int? = null,
    val backupRef: String? = null,
) {
    val id: String = UUID.randomUUID().toString()
    val ecuId: String get() = context.ecuId
    val protocolId: String get() = context.protocolId
    private val bytes = request.copyOf()
    val request: ByteArray get() = bytes.copyOf()

    internal fun matches(mode: AccessMode, ecuId: String, request: ByteArray, protocolId: String): Boolean =
        this.mode == mode && this.ecuId == ecuId && this.protocolId == protocolId && bytes.contentEquals(request)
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
    val ecuId: String
    val protocolId: String

    data class ClearDtc(
        override val ecuId: String,
        override val protocolId: String,
        val payload: ByteArray,
    ) : WriteRequest

    data class Actuator(
        override val ecuId: String,
        override val protocolId: String,
        val payload: ByteArray,
        val maxDurationSeconds: Int,
    ) : WriteRequest

    data class Coding(
        override val ecuId: String,
        override val protocolId: String,
        val did: Int,
        val payload: ByteArray,
        val backupRef: String,
    ) : WriteRequest

    data class EcuReset(
        override val ecuId: String,
        override val protocolId: String,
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
 * Isolated policy model, not a write transport. No production code calls this gate.
 * A missing session provider always denies. The future session owner must revoke
 * on any change (including disconnect), and perform final checks and dispatch
 * inside its exclusive operation. The terminal has no route to this API.
 */
class SafetyGate(
    private val clock: Clock = Clock.systemUTC(),
    private val expertMode: () -> Boolean = { false },
    private val preconditionProvider: PreconditionProvider = PreconditionProvider {
        Preconditions.unknown(Instant.now(clock))
    },
    private val currentContext: () -> WriteContext? = { null },
) {
    private class Binding(val target: WriteContext)

    private val grants = mutableMapOf<String, WriteGrant>()
    private var binding: Binding? = null

    @Volatile
    private var confirmationHandler: (suspend (WriteRequest) -> Boolean)? = null

    @Synchronized
    fun setConfirmationHandler(handler: suspend (WriteRequest) -> Boolean) {
        revokeAll()
        confirmationHandler = handler
    }

    @Synchronized
    fun revoke(grantId: String) {
        grants.remove(grantId)
    }

    /** Also invalidates confirmations still waiting for a decision or measurement. */
    @Synchronized
    fun revokeAll() {
        binding = null
        grants.clear()
    }

    @Synchronized
    private fun current(): Binding? {
        val target = if (expertMode()) currentContext() else null
        if (binding?.target != target) {
            grants.clear()
            binding = target?.let(::Binding)
        }
        val now = clock.instant()
        grants.values.removeAll { now < it.createdAt || now >= it.expiresAt }
        return binding
    }

    @Synchronized
    fun activeGrants(): List<WriteGrant> {
        current()
        return grants.values.sortedBy { it.createdAt }
    }

    suspend fun evaluate(request: WriteRequest): GateDecision {
        val owner = current() ?: return GateDecision.Denied("Expert mode and a live vehicle session are required.")
        // No caller-owned bytes may cross a suspension point into the registry.
        val frozen = request.detached()
        validationError(frozen, owner.target)?.let { return GateDecision.Denied(it) }
        checkPreconditions(preconditionProvider.snapshot())?.let { return GateDecision.Denied(it) }
        val shown = frozen.detached()
        if (!confirm(owner, shown)) {
            return GateDecision.Denied("Operation was not confirmed on the current connection.")
        }
        val confirmedAt = clock.instant()
        val snapshot = preconditionProvider.snapshot()
        checkPreconditions(snapshot, confirmedAt)?.let { return GateDecision.Denied(it) }
        if (!frozen.bytes().contentEquals(shown.bytes()) || !frozen.bytes().contentEquals(request.bytes())) {
            return GateDecision.Denied("Request changed during confirmation.")
        }
        return issue(owner, frozen, snapshot)
    }

    private suspend fun confirm(owner: Binding, shown: WriteRequest): Boolean {
        if (current() !== owner) return false
        val confirmed = confirmationHandler?.invoke(shown) == true
        return confirmed && current() === owner
    }

    @Synchronized
    private fun issue(owner: Binding, request: WriteRequest, snapshot: Preconditions): GateDecision {
        if (current() !== owner) return GateDecision.Denied("Vehicle or expert state changed.")
        val now = clock.instant()
        val grant = WriteGrant(
            context = owner.target,
            mode = request.mode(),
            request = request.bytes(),
            createdAt = now,
            expiresAt = now.plus(GRANT_TTL),
            preconditions = snapshot,
            maxDurationSeconds = (request as? WriteRequest.Actuator)?.maxDurationSeconds,
            backupRef = (request as? WriteRequest.Coding)?.backupRef,
        )
        grants[grant.id] = grant
        return GateDecision.Allowed(grant)
    }

    /**
     * Check fresh evidence without holding the monitor across a suspension.
     * Only the caller that removes this very receipt may use its immutable data.
     * A failed, cancelled or revoked attempt cannot be retried with stale evidence.
     */
    suspend fun consume(
        grantId: String,
        mode: AccessMode,
        ecuId: String,
        request: ByteArray,
        protocolId: String,
    ): WriteGrant? {
        val candidate = synchronized(this) {
            current()
            grants[grantId]
        } ?: return null
        try {
            if (!candidate.matches(mode, ecuId, request, protocolId)) return null
            val requestedAt = clock.instant()
            val snapshot = preconditionProvider.snapshot()
            return synchronized(this) {
                current()
                val claimed = grants.remove(grantId)
                claimed?.takeIf {
                    it === candidate && it.matches(mode, ecuId, request, protocolId) &&
                        checkPreconditions(snapshot, requestedAt) == null
                }
            }
        } finally {
            revoke(grantId)
        }
    }

    private fun validationError(request: WriteRequest, context: WriteContext): String? {
        if (context.protocolId != request.protocolId || context.ecuId != request.ecuId) return "Wrong target."
        val payload = request.bytes()
        if (payload.size !in 1..IsoTpCodec.MAX_CLASSIC_PAYLOAD) return "Invalid request length."
        val valid = when (request) {
            is WriteRequest.ClearDtc -> payload.contentEquals(byteArrayOf(0x04))
            is WriteRequest.Actuator -> payload.size >= 4 && payload[0].toInt() == 0x2F &&
                request.maxDurationSeconds in 1..MAX_ACTUATOR_SECONDS
            is WriteRequest.Coding -> validCoding(request)
            is WriteRequest.EcuReset -> request.resetType in 1..3
        }
        return if (valid) null else "Invalid or protected operation."
    }

    private fun validCoding(request: WriteRequest.Coding): Boolean {
        val bytes = request.payload
        if (request.backupRef.isBlank() || bytes.size < 4 || bytes[0].toInt() != 0x2E) return false
        val encoded = ((bytes[1].toInt() and 0xFF) shl 8) or (bytes[2].toInt() and 0xFF)
        if (request.did != encoded) return false
        return encoded !in IDENTIFICATION_DIDS || encoded == 0xF198 || encoded == 0xF199
    }

    private fun checkPreconditions(p: Preconditions, notBefore: Instant? = null): String? {
        val voltage = p.batteryVoltage
        return when {
            !p.isFresh(clock.instant()) || (notBefore != null && p.capturedAt < notBefore) -> "Vehicle state is stale."
            voltage == null || !voltage.isFinite() -> "Battery voltage is unknown."
            voltage < MIN_WRITE_VOLTAGE -> "Battery voltage is below $MIN_WRITE_VOLTAGE V."
            p.ignitionOn != true -> "Ignition state is unknown or off."
            p.vehicleStationary != true -> "Vehicle must be stationary (speed unknown counts as a failure)."
            p.engineRunning != false -> "Engine must be off (running or unknown is not allowed)."
            else -> null
        }
    }

    companion object {
        val GRANT_TTL: Duration = Duration.ofSeconds(60)
        const val MIN_WRITE_VOLTAGE = 11.5
        val IDENTIFICATION_DIDS: IntRange = 0xF180..0xF19F
        const val MAX_ACTUATOR_SECONDS = 120
    }
}

private fun WriteRequest.detached(): WriteRequest = when (this) {
    is WriteRequest.ClearDtc -> copy(payload = payload.copyOf())
    is WriteRequest.Actuator -> copy(payload = payload.copyOf())
    is WriteRequest.Coding -> copy(payload = payload.copyOf())
    is WriteRequest.EcuReset -> this
}

private fun WriteRequest.mode(): AccessMode = when (this) {
    is WriteRequest.ClearDtc -> AccessMode.CLEAR_DTC
    is WriteRequest.Actuator -> AccessMode.ACTUATOR
    is WriteRequest.Coding -> AccessMode.WRITE_CODING
    is WriteRequest.EcuReset -> AccessMode.ECU_RESET
}

private fun WriteRequest.bytes(): ByteArray = when (this) {
    is WriteRequest.ClearDtc -> payload
    is WriteRequest.Actuator -> payload
    is WriteRequest.Coding -> payload
    is WriteRequest.EcuReset -> byteArrayOf(0x11, resetType.toByte())
}
