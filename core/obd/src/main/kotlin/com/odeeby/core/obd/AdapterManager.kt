package com.odeeby.core.obd

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What the adapter screen needs to draw. */
data class AdapterState(
    val link: LinkState = LinkState.DISCONNECTED,
    val sessionId: Long? = null,
    val identity: AdapterIdentity? = null,
    val capabilities: CapabilityReport? = null,
    val protocol: Protocol? = null,
    val voltage: Double? = null,
    val lastError: String? = null,
    val initialising: Boolean = false,
    val selfTestRunning: Boolean = false,
) {
    /** Use the same 12 V minimum as the workshop checklist. */
    val voltageLow: Boolean get() = voltage != null && voltage < VOLTAGE_WARN

    companion object {
        const val VOLTAGE_WARN = 12.0
        const val VOLTAGE_CRITICAL = 11.0
    }
}

/**
 * Owns one adapter connection for the whole app.
 *
 * Everything here is read-only: it connects, initialises, reads the battery
 * voltage and can run the protocol self-test. No write path exists here, and
 * no [WriteGrant] is ever minted or consumed in this class - the app ships no
 * write feature, so there is nothing for [SafetyGate] to guard yet.
 *
 * Pure Kotlin on purpose, so the entire connect/init/self-test flow is unit
 * tested against the simulated adapter in :core:simulator.
 */
class AdapterManager(
    private val scope: CoroutineScope,
    private val onSessionEnd: (Long) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow(AdapterState())
    val state: StateFlow<AdapterState> = _state.asStateFlow()
    private val lifecycle = Mutex()
    private var monitor: Job? = null
    private var watcher: Job? = null

    @Volatile
    private var owner: AdapterSession? = null

    /** A candidate undergoing setup is never a usable diagnostic session. */
    val currentSession: AdapterSession?
        get() {
            val candidate = owner ?: return null
            val state = _state.value
            return candidate.takeIf { state.sessionId == it.id && state.link == LinkState.CONNECTED && it.isOpen }
        }

    val rawLog: RawLog get() = owner?.rawLog ?: fallbackLog
    private val fallbackLog = RawLog()

    /** Takes ownership of [link], including all failure and cancellation paths. */
    suspend fun connect(link: AdapterLink, identity: AdapterIdentity? = null): Boolean {
        val created = AdapterSession(link, scope)
        try {
            lifecycle.withLock {
                retireLocked(AdapterState())
                owner = created
                _state.value = AdapterState(LinkState.CONNECTING, sessionId = created.id, identity = identity, initialising = true)
                watcher = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    val terminal = link.connectionState.first { it == LinkState.DISCONNECTED || it == LinkState.FAILED }
                    retire(created, terminal, link.failureReason ?: "Adapter connection lost. Reconnect before reading.")
                }
            }
            val initialized = created.isOpen && created.initialize()
            return lifecycle.withLock {
                when {
                    owner !== created -> false
                    !initialized || !created.isOpen -> {
                        val reason = if (created.isOpen) "Adapter refused setup (ATH1/ATSP0/ATCAF1)." else "Adapter disconnected."
                        retireLocked(AdapterState(link = LinkState.FAILED, identity = identity, lastError = reason))
                        false
                    }
                    else -> {
                        publishConnected(created)
                        true
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                retire(created, LinkState.DISCONNECTED, "Connection cancelled.")
                created.close()
                created.awaitClosed()
            }
            throw cancelled
        } catch (e: Exception) {
            retire(created, LinkState.FAILED, e.message ?: "Adapter did not answer")
            created.close()
            return false
        }
    }

    private fun publishConnected(created: AdapterSession) {
        _state.value = _state.value.copy(
            link = LinkState.CONNECTED,
            initialising = false,
            capabilities = created.capabilities.value,
            lastError = if (created.vehicleReadsAvailable) null else "No verified OBD protocol. Check the vehicle and reconnect.",
            protocol = created.protocol.value,
            voltage = parseVoltage(created.capabilities.value?.batteryVoltage),
        )
        monitor = scope.launch {
            while (currentSession === created) {
                delay(VOLTAGE_POLL_MS)
                readVoltage(created)
            }
        }
    }

    /** Dispose only the generation that emitted the event, never its replacement. */
    private suspend fun retire(created: AdapterSession, link: LinkState, message: String) {
        lifecycle.withLock {
            if (owner === created) retireLocked(AdapterState(link = link, identity = _state.value.identity, lastError = message))
        }
    }

    private fun retireLocked(next: AdapterState): AdapterSession? {
        val previous = owner
        owner = null
        monitor?.cancel()
        monitor = null
        watcher?.cancel()
        watcher = null
        if (previous != null) {
            previous.close()
            onSessionEnd(previous.id)
        }
        _state.value = next
        return previous
    }

    suspend fun disconnect() {
        val previous = lifecycle.withLock { retireLocked(AdapterState()) }
        previous?.awaitClosed()
    }

    suspend fun refreshVoltage(): Double? = currentSession?.let { readVoltage(it) }

    private suspend fun readVoltage(created: AdapterSession): Double? {
        val volts = parseVoltage(created.sendRaw("ATRV").singleData)
        updateLive(created) { it.copy(voltage = volts) }
        return volts.takeIf { currentSession === created }
    }

    private fun updateLive(created: AdapterSession, change: (AdapterState) -> AdapterState) {
        _state.update { if (it.sessionId == created.id && currentSession === created) change(it) else it }
    }

    suspend fun runSelfTest(
        protocols: List<Protocol> = Protocols.selfTestPresets,
        onProgress: (Int, Int, SelfTestEntry) -> Unit = { _, _, _ -> },
    ): SelfTestReport? {
        val active = lifecycle.withLock {
            val session = currentSession ?: return null
            if (_state.value.selfTestRunning) return null
            updateLive(session) { it.copy(selfTestRunning = true, lastError = null) }
            session
        }
        return try {
            val report = AdapterSelfTest(active, clock).run(protocols) { done, total, entry ->
                if (currentSession === active) onProgress(done, total, entry)
            }
            updateLive(active) { it.copy(voltage = parseVoltage(report.batteryVoltage)) }
            report.takeIf { currentSession === active }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            updateLive(active) { it.copy(lastError = e.message ?: "Self-test failed") }
            null
        } finally {
            updateLive(active) { it.copy(selfTestRunning = false, protocol = active.protocol.value) }
        }
    }

    suspend fun reportError(message: String) {
        lifecycle.withLock {
            if (owner == null) _state.value = AdapterState(link = LinkState.FAILED, lastError = message)
        }
    }

    fun reportBackgroundFailure(sessionId: Long) {
        _state.update {
            if (it.sessionId == sessionId) it.copy(lastError = "Background monitoring unavailable. Keep the app open.") else it
        }
    }

    companion object {
        const val VOLTAGE_POLL_MS = 5_000L

        private val VOLTAGE = Regex("([0-9]{1,2}(?:[.,][0-9]{1,3})?) ?[Vv]?")

        /** "12.6V", "12.6", "12,6V" -> 12.6. Reject exponents, type suffixes and unrelated digits. */
        fun parseVoltage(text: String?): Double? {
            val number = VOLTAGE.matchEntire(text.orEmpty().trim())?.groupValues?.get(1) ?: return null
            return number.replace(',', '.').toDoubleOrNull()?.takeIf { it in 0.0..30.0 }
        }
    }
}
