package com.odeeby.core.obd

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the adapter screen needs to draw. */
data class AdapterState(
    val link: LinkState = LinkState.DISCONNECTED,
    val identity: AdapterIdentity? = null,
    val capabilities: CapabilityReport? = null,
    /** The selected protocol; "Automatic" stays the selection after a bus is found. */
    val protocol: Protocol? = null,
    /** What automatic search found on this car, or null. */
    val detectedProtocol: Protocol? = null,
    val voltage: Double? = null,
    val lastError: String? = null,
    val initialising: Boolean = false,
    val selfTestRunning: Boolean = false,
) {
    /** Low-voltage warning threshold from the manual (12 V system). */
    val voltageLow: Boolean get() = voltage != null && voltage < VOLTAGE_WARN

    /** The protocol as a mechanic needs to read it: the real bus, not the word "Automatic". */
    val protocolLabel: String?
        get() = when {
            protocol == null -> null
            protocol.bus != BusFamily.UNKNOWN -> protocol.displayName
            detectedProtocol != null -> "${detectedProtocol.displayName} (automatic)"
            else -> "Automatic, no car found yet"
        }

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

    /**
     * Guards [session] together with the state that describes it. A link can
     * drop on the transport's thread while [connect] is finishing on another,
     * and without this the drop was overwritten with CONNECTED.
     */
    private val lock = Any()

    @Volatile
    private var session: AdapterSession? = null
    private var monitorJob: Job? = null
    private var linkStateJob: Job? = null
    private var protocolJob: Job? = null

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
        } catch (e: CancellationException) {
            // The caller gave up. Leave nothing half open, and stay cancelled.
            abandon(created, AdapterState())
            throw e
        } catch (e: Exception) {
            return failSetup(created, e.message ?: "Adapter did not answer")
        }
        if (created.closedState.value) return failSetup(created, "The adapter stopped answering during setup.")
        if (!ok) return failSetup(created, "Adapter refused the required setup commands (ATH1/ATSP0).")
        val live = synchronized(lock) {
            // The link may have dropped while the last setup command ran.
            val current = session === created && !created.closedState.value && link.isConnected
            if (current) {
                _state.update {
                    it.copy(
                        link = LinkState.CONNECTED,
                        initialising = false,
                        capabilities = created.capabilities.value,
                        protocol = created.protocol.value,
                        detectedProtocol = created.detectedProtocol.value,
                        voltage = parseVoltage(created.capabilities.value?.batteryVoltage),
                    )
                }
                watchProtocol(created)
                startVoltageMonitor()
            }
            current
        }
        if (!live) return failSetup(created, "The adapter link dropped during setup. Move closer and try again.")
        return true
    }

    private fun failSetup(created: AdapterSession, message: String): Boolean {
        val identity = _state.value.identity
        abandon(created, AdapterState(link = LinkState.FAILED, identity = identity, lastError = message))
        return false
    }

    /** Drops a session that never became usable and shows [state] instead. */
    private fun abandon(created: AdapterSession, state: AdapterState) {
        synchronized(lock) {
            // When disconnect() or a newer connect() took over, the state and
            // the watcher are theirs.
            if (session === created) {
                linkStateJob?.cancel()
                linkStateJob = null
                session = null
                _state.value = state
            }
        }
        runCatching { created.close() }
    }

    /**
     * Mirrors the physical link state into [state]. Without this, an SPP or
     * BLE drop only updated the transport and the app kept showing Connected
     * while every read timed out.
     */
    private fun watchLink(link: AdapterLink, created: AdapterSession) {
        linkStateJob?.cancel()
        linkStateJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // The socket can stay open while the adapter behind it is dead, for
            // example after it was pulled out of the OBD socket. The queue then
            // closes itself, and that is just as much a lost connection.
            launch(start = CoroutineStart.UNDISPATCHED) {
                created.closedState.collect { closed ->
                    if (closed) handleLinkLost(created, LinkState.FAILED, STOPPED_ANSWERING)
                }
            }
            // A new connection can be created while the transport still
            // reports DISCONNECTED. Only treat a loss after the link has
            // actually been seen as connected.
            var sawConnected = false
            link.connectionState.collect { state ->
                if (state == LinkState.CONNECTED) sawConnected = true
                if (sawConnected && (state == LinkState.DISCONNECTED || state == LinkState.FAILED)) {
                    handleLinkLost(created, state, LINK_DROPPED)
                }
            }
        }
    }

    private fun handleLinkLost(created: AdapterSession, state: LinkState, message: String): Unit = synchronized(lock) {
        // While setup is still running, connect() reports the failure itself.
        if (session !== created || _state.value.initialising) return
        monitorJob?.cancel()
        monitorJob = null
        protocolJob?.cancel()
        protocolJob = null
        linkStateJob?.cancel()
        linkStateJob = null
        session = null
        runCatching { created.close() }
        _state.update {
            it.copy(link = state, initialising = false, selfTestRunning = false, lastError = message)
        }
    }

    /** The bus can be found long after connecting, when the ignition is turned on. */
    private fun watchProtocol(created: AdapterSession) {
        protocolJob?.cancel()
        protocolJob = scope.launch {
            combine(created.protocol, created.detectedProtocol, ::Pair).collect { (selected, detected) ->
                synchronized(lock) {
                    if (session === created) {
                        _state.update { it.copy(protocol = selected, detectedProtocol = detected) }
                    }
                }
            }
        }
    }

    private fun startVoltageMonitor() {
        monitorJob?.cancel()
        val active = session ?: return
        monitorJob = scope.launch {
            while (true) {
                val reading = runCatching { active.sendRaw("ATRV") }.getOrNull()
                val volts = parseVoltage(reading?.firstLine)
                if (volts != null) _state.update { it.copy(voltage = volts) }
                kotlinx.coroutines.delay(VOLTAGE_POLL_MS)
            }
        }
    }

    suspend fun disconnect() = synchronized(lock) {
        monitorJob?.cancel()
        monitorJob = null
        protocolJob?.cancel()
        protocolJob = null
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
        if (volts != null) _state.update { it.copy(voltage = volts) }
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
        _state.update { it.copy(selfTestRunning = true, lastError = null) }
        return try {
            active.withExclusiveAccess {
                active.restoreTerminalStateIfNeeded()
                AdapterSelfTest(active, clock).run(protocols, onProgress)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(lastError = e.message ?: "Self-test failed") }
            null
        } finally {
            _state.update { it.copy(selfTestRunning = false) }
        }
    }

    /** Records a connection problem the screen should show verbatim. */
    fun reportError(message: String) {
        _state.update { it.copy(link = LinkState.FAILED, lastError = message) }
    }

    companion object {
        const val VOLTAGE_POLL_MS = 5_000L

        private const val LINK_DROPPED = "The Bluetooth link to the adapter dropped. Connect again."
        private const val STOPPED_ANSWERING =
            "The adapter stopped answering. Check it is firmly in the OBD socket, then connect again."

        /** "12.6V", "12.6", "12,6V" -> 12.6. Never guesses. */
        fun parseVoltage(text: String?): Double? {
            if (text == null) return null
            val cleaned = text.trim().replace(',', '.').removeSuffix("V").removeSuffix("v").trim()
            val value = cleaned.toDoubleOrNull() ?: return null
            return value.takeIf { it in 0.0..30.0 }
        }
    }
}
