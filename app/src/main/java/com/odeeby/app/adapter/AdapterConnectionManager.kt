package com.odeeby.app.adapter

import android.content.Context
import com.odeeby.app.service.AdapterService
import com.odeeby.core.obd.AdapterIdentity
import com.odeeby.core.obd.AdapterLink
import com.odeeby.core.obd.AdapterManager
import com.odeeby.core.obd.LinkState
import com.odeeby.core.obd.SelfTestEntry
import com.odeeby.core.obd.SelfTestReport
import com.odeeby.core.obd.Transport
import com.odeeby.core.obd.isDown
import com.odeeby.core.transportbt.BleTransport
import com.odeeby.core.transportbt.SppTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Turns a chosen Bluetooth device into a live [AdapterManager] session.
 *
 * SPP is used whenever the device is paired; BLE is the fallback because its
 * address rotates and GATT links are slower to set up. Only one connection is
 * ever open: a second connect closes the first. The application creates one of
 * these and every screen and service uses that same instance.
 */
class AdapterConnectionManager(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectMutex = Mutex()

    val adapter: AdapterManager = AdapterManager(scope)

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private var activeLink: AdapterLink? = null

    init {
        // The link is owned here, while the session/protocol state is owned by
        // AdapterManager. Mirror a reported link loss into the transport so a
        // dropped socket does not stay open until the next connect.
        scope.launch {
            adapter.state.collect { state ->
                if (state.link.isDown) {
                    connectMutex.withLock {
                        // connect() reports DISCONNECTED first and opens the new
                        // link right after. Judged by the old state, this closed
                        // the link that had only just been opened.
                        if (adapter.state.value.link.isDown) {
                            activeLink?.let { link -> runCatching { link.close() } }
                            activeLink = null
                        }
                    }
                }
            }
        }
    }

    /**
     * Connects to a Bluetooth address. Returns true only when the adapter
     * answered init. Any failure leaves the manager disconnected with a plain
     * message the screen can show.
     */
    suspend fun connect(address: String, name: String, transport: Transport): Boolean =
        connectMutex.withLock {
            _busy.value = true
            try {
                disconnectLocked()
                val link = createLink(address, transport) ?: run {
                    adapter.reportError("This phone could not open a ${transport.name} link to $name.")
                    return@withLock false
                }
                activeLink = link
                val opened = withContext(Dispatchers.IO) {
                    when (link) {
                        is SppTransport -> link.connect()
                        is BleTransport -> link.connect()
                        else -> false
                    }
                }
                if (!opened) {
                    adapter.reportError(
                        if (transport == Transport.SPP) {
                            "Could not open the Bluetooth Classic link. Check the adapter is on and paired."
                        } else {
                            "Could not open the BLE link. Move closer to the adapter and try again."
                        },
                    )
                    runCatching { link.close() }
                    activeLink = null
                    return@withLock false
                }
                val identity = AdapterIdentity(transport = transport, name = name, address = address)
                val ok = adapter.connect(link, identity)
                if (ok) {
                    // Keep the link alive when the screen goes off. The service
                    // only observes this manager; it never opens a link.
                    runCatching {
                        context.startForegroundService(AdapterService.startIntent(context))
                    }
                } else {
                    runCatching { link.close() }
                    activeLink = null
                }
                ok
            } catch (e: CancellationException) {
                withContext(NonCancellable) { runCatching { disconnectLocked() } }
                throw e
            } catch (e: Exception) {
                runCatching { disconnectLocked() }
                adapter.reportError("Could not connect to $name: ${e.message ?: e::class.simpleName}")
                false
            } finally {
                _busy.value = false
            }
        }

    private fun createLink(address: String, transport: Transport): AdapterLink? {
        val device = BluetoothDiscovery(context).device(address) ?: return null
        return when (transport) {
            Transport.SPP -> SppTransport(device, scope)
            Transport.BLE -> BleTransport(context, device)
        }
    }

    suspend fun disconnect() = connectMutex.withLock { disconnectLocked() }

    /** Disconnects without tying the work to a caller that may stop half way. */
    fun requestDisconnect() {
        scope.launch { disconnect() }
    }

    private suspend fun disconnectLocked() {
        val wasOpen = activeLink != null || adapter.state.value.link != LinkState.DISCONNECTED
        adapter.disconnect()
        runCatching { activeLink?.close() }
        activeLink = null
        if (wasOpen) {
            // The service stops itself once it sees the disconnect; telling it
            // explicitly also covers a service that was never started.
            runCatching { context.stopService(AdapterService.startIntent(context)) }
        }
    }

    suspend fun runSelfTest(onProgress: (Int, Int, SelfTestEntry) -> Unit): SelfTestReport? =
        adapter.runSelfTest(onProgress = onProgress)

    /** Restarts the link after a dropped connection, once. Never retries writes. */
    suspend fun reconnect(): Boolean {
        val identity = adapter.state.value.identity ?: return false
        val address = identity.address ?: return false
        return connect(address, identity.name, identity.transport)
    }

    fun launchReconnectIfNeeded(onResult: (Boolean) -> Unit = {}) {
        scope.launch { onResult(reconnect()) }
    }
}
