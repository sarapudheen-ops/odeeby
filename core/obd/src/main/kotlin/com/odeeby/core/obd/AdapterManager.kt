package com.odeeby.core.obd

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the adapter screen needs to draw. */
data class AdapterState(
    val link: LinkState = LinkState.DISCONNECTED,
    val identity: AdapterIdentity? = null,
    val capabilities: CapabilityReport? = null,
    val protocol: Protocol? = null,
    val voltage: Double? = null,
    val lastError: String? = null,
    val initialising: Boolean = false,
    val selfTestRunning: Boolean = false,
) {
    /** Low-voltage warning threshold from the manual (12 V system). */
    val voltageLow: Boolean get() = voltage != null && voltage < VOLTAGE_WARN

    companion object {
        const val VOLTAGE_WARN = 11.8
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
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow(AdapterState())
    val state: StateFlow<AdapterState> = _state.asStateFlow()

    private var session: AdapterSession? = null
    private var monitorJob: Job? = null
    private var linkStateJob: Job? = null

    /** Live session, or null when disconnected. Used by M2+ features. */
    val currentSession: AdapterSession? get() = session

    val rawLog: RawLog get() = session?.rawLog ?: fallbackLog
    private val fallbackLog = RawLog()

    /**
     * Connects, runs init and builds the capability report.
     * Returns true only when init succeeded (ATH1 and ATSP0 answered).
     */
    suspend fun connect(link: AdapterLink, identity: AdapterIdentity? = null): Boolean {
        disconnect()
        _state.value = AdapterState(link = LinkState.CONNECTING, identity = identity, initialising = true)
        val created = AdapterSession(link, scope)
        session = created
        created.start()
        watchLink(link, created)
        val ok = try {
            created.initialize()
        } catch (e: Exception) {
            _state.value = _state.value.copy(
                link = LinkState.FAILED,
                initialising = false,
                lastError = e.message ?: "Adapter did not answer",
            )
            runCatching { created.close() }
            session = null
            return false
        }
        if (!ok) {
            _state.value = _state.value.copy(
                link = LinkState.FAILED,
                initialising = false,
                lastError = "Adapter refused the required setup commands (ATH1/ATSP0).",
            )
            runCatching { created.close() }
            session = null
            return false
        }
        _state.value = _state.value.copy(
            link = LinkState.CONNECTED,
            initialising = false,
            capabilities = created.capabilities.value,
            protocol = created.protocol.value,
            voltage = parseVoltage(created.capabilities.value?.batteryVoltage),
        )
        startVoltageMonitor()
        return true
    }

    /**
     * Mirrors the physical link state into [state]. Without this, an SPP or
     * BLE drop only updated the transport and the app kept showing Connected
     * while every read timed out.
     */
    private fun watchLink(link: AdapterLink, created: AdapterSession) {
        linkStateJob?.cancel()
        linkStateJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // A new connection can be created while the transport still
            // reports DISCONNECTED. Only treat a loss after the link has
            // actually been seen as connected.
            var sawConnected = false
            link.connectionState.collect { state ->
                if (state == LinkState.CONNECTED) sawConnected = true
                if (sawConnected && (state == LinkState.DISCONNECTED || state == LinkState.FAILED)) {
                    handleLinkLost(created, state)
                }
            }
        }
    }

    private suspend fun handleLinkLost(created: AdapterSession, state: LinkState) {
        if (session !== created) return
        monitorJob?.cancel()
        monitorJob = null
        linkStateJob?.cancel()
        linkStateJob = null
        session = null
        runCatching { created.close() }
        _state.value = _state.value.copy(
            link = state,
            initialising = false,
            selfTestRunning = false,
        )
    }

    private fun startVoltageMonitor() {
        monitorJob?.cancel()
        val active = session ?: return
        monitorJob = scope.launch {
            while (true) {
                val reading = runCatching { active.sendRaw("ATRV") }.getOrNull()
                val volts = parseVoltage(reading?.firstLine)
                if (volts != null) _state.value = _state.value.copy(voltage = volts)
                kotlinx.coroutines.delay(VOLTAGE_POLL_MS)
            }
        }
    }

    suspend fun disconnect() {
        monitorJob?.cancel()
        monitorJob = null
        linkStateJob?.cancel()
        linkStateJob = null
        val active = session
        session = null
        runCatching { active?.close() }
        _state.value = AdapterState()
    }

    /** Reads the battery voltage once, on demand. */
    suspend fun refreshVoltage(): Double? {
        val active = session ?: return null
        val reading = runCatching { active.sendRaw("ATRV") }.getOrNull()
        val volts = parseVoltage(reading?.firstLine)
        if (volts != null) _state.value = _state.value.copy(voltage = volts)
        return volts
    }

    /**
     * Runs the read-only protocol self-test over the given protocol list.
     * Both disputed STN maps are covered by [Protocols.selfTestPresets].
     */
    suspend fun runSelfTest(
        protocols: List<Protocol> = Protocols.selfTestPresets,
        onProgress: (Int, Int, SelfTestEntry) -> Unit = { _, _, _ -> },
    ): SelfTestReport? {
        val active = session ?: return null
        _state.value = _state.value.copy(selfTestRunning = true, lastError = null)
        return try {
            active.withExclusiveAccess {
                active.restoreTerminalStateIfNeeded()
                AdapterSelfTest(active, clock).run(protocols, onProgress)
            }
        } catch (e: Exception) {
            _state.value = _state.value.copy(lastError = e.message ?: "Self-test failed")
            null
        } finally {
            _state.value = _state.value.copy(selfTestRunning = false)
            _state.value = _state.value.copy(protocol = active.protocol.value)
        }
    }

    /** Records a connection problem the screen should show verbatim. */
    fun reportError(message: String) {
        _state.value = _state.value.copy(link = LinkState.FAILED, lastError = message)
    }

    /** Records a recovered adapter protocol, so later starts can prefer it. */
    fun adoptProtocol(protocol: Protocol) {
        _state.value = _state.value.copy(protocol = protocol)
    }

    companion object {
        const val VOLTAGE_POLL_MS = 5_000L

        /** "12.6V", "12.6", "12,6V" -> 12.6. Never guesses. */
        fun parseVoltage(text: String?): Double? {
            if (text == null) return null
            val cleaned = text.trim().replace(',', '.').removeSuffix("V").removeSuffix("v").trim()
            val value = cleaned.toDoubleOrNull() ?: return null
            return value.takeIf { it in 0.0..30.0 }
        }
    }
}
