package com.odeeby.app.adapter

import android.content.Context
import com.odeeby.app.service.AdapterService
import com.odeeby.core.obd.AdapterIdentity
import com.odeeby.core.obd.AdapterLink
import com.odeeby.core.obd.AdapterManager
import com.odeeby.core.obd.SelfTestEntry
import com.odeeby.core.obd.SelfTestReport
import com.odeeby.core.obd.Transport
import com.odeeby.core.transportbt.BleTransport
import com.odeeby.core.transportbt.BluetoothSupport
import com.odeeby.core.transportbt.SppTransport
import com.odeeby.core.transportbt.VgateNames
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Owns a pending Bluetooth open only. On hand-off [AdapterManager] owns that
 * exact transport for the rest of its life; a state collector must never
 * dispose whichever link happens to be current when a stale event arrives.
 */
class AdapterConnectionManager(private val context: Context, onSessionEnd: (Long) -> Unit) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectMutex = Mutex()
    val adapter = AdapterManager(scope, onSessionEnd = onSessionEnd)
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    @Volatile
    private var opening: Job? = null

    suspend fun connect(address: String, name: String, transport: Transport): Boolean = connectMutex.withLock {
        // Replacing a running session requires an explicit disconnect.
        if (adapter.currentSession != null) return@withLock false
        coroutineScope {
            opening = currentCoroutineContext()[Job]
            _busy.value = true
            var pending: AdapterLink? = null
            try {
                val link = withContext(Dispatchers.IO) { createLink(address, name, transport) }
                pending = link
                if (link == null || !open(link)) {
                    val cause = link?.failureReason
                    adapter.reportError(cause ?: "Could not open ${transport.name} to $name. Check Bluetooth, permissions and pairing.")
                    return@coroutineScope false
                }
                pending = null
                if (!adapter.connect(link, AdapterIdentity(transport, name, address))) return@coroutineScope false
                val session = adapter.currentSession ?: return@coroutineScope false
                try {
                    context.startForegroundService(AdapterService.startIntent(context, session.id))
                } catch (_: RuntimeException) {
                    adapter.reportBackgroundFailure(session.id)
                }
                adapter.currentSession === session
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                adapter.reportError("Bluetooth access was denied. Check app permissions and refresh the list.")
                false
            } catch (e: Exception) {
                adapter.reportError(e.message ?: "Bluetooth connection failed. Check permissions and try again.")
                false
            } finally {
                opening = null
                _busy.value = false
                withContext(NonCancellable) { pending?.close() }
            }
        }
    }

    private suspend fun open(link: AdapterLink): Boolean = withContext(Dispatchers.IO) {
        when (link) {
            is SppTransport -> link.connect()
            is BleTransport -> link.connect()
            else -> false
        }
    }

    private fun createLink(address: String, name: String, transport: Transport): AdapterLink? {
        if (transport == Transport.BLE && !VgateNames.isVgateBle(name)) return null
        val device = BluetoothSupport.device(context, address, classic = transport == Transport.SPP) ?: return null
        return when (transport) {
            Transport.SPP -> SppTransport(device, scope)
            Transport.BLE -> BleTransport(context, device)
        }
    }

    suspend fun disconnect(sessionId: Long? = null) {
        if (sessionId == null) opening?.cancel()
        connectMutex.withLock {
            if (sessionId == null || adapter.currentSession?.id == sessionId) adapter.disconnect()
        }
    }

    suspend fun runSelfTest(onProgress: (Int, Int, SelfTestEntry) -> Unit): SelfTestReport? =
        adapter.runSelfTest(onProgress = onProgress)
}
