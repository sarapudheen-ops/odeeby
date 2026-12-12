package com.odeeby.core.transportbt

import android.bluetooth.BluetoothDevice
import android.content.Context
import com.odeeby.core.obd.AdapterLink
import com.odeeby.core.obd.LinkState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

internal enum class GattStep(val label: String, val timeoutMs: Long) {
    CONNECT("connection", 15_000),
    SERVICES("service discovery", 10_000),
    SUBSCRIBE("notification subscription", 5_000),
    WRITE("write", 2_000),
}

internal interface GattEvents {
    fun complete(step: GattStep, success: Boolean)
    fun disconnected()
    fun received(data: ByteArray)
}

/** The return value means accepted for processing, not completed successfully. */
internal interface GattPort {
    fun connect(events: GattEvents): Boolean
    fun discover(): Boolean
    fun subscribe(): Boolean
    fun write(bytes: ByteArray): Boolean
    fun close()
}

/**
 * A single GATT handle, never reused after a fault. There is at most one
 * outstanding operation, including the CCC descriptor and each write chunk.
 * The Android boundary filters callbacks by handle and exact endpoint first.
 */
class BleTransport internal constructor(private val port: GattPort) : AdapterLink {
    constructor(context: Context, device: BluetoothDevice) : this(AndroidGattPort(context, device))

    private class Pending(val step: GattStep) {
        val done = CompletableDeferred<Boolean>()
    }

    private val state = MutableStateFlow(LinkState.DISCONNECTED)
    override val connectionState = state.asStateFlow()
    override val isConnected: Boolean get() = state.value == LinkState.CONNECTED
    private val input = Channel<ByteArray>(256)
    private val operations = Mutex()
    private var stopped = false
    private var pending: Pending? = null

    @Volatile
    override var failureReason: String? = null
        private set

    private val events = object : GattEvents {
        override fun complete(step: GattStep, success: Boolean) {
            val operation = synchronized(this@BleTransport) { pending?.takeIf { it.step == step } }
            operation?.done?.complete(success)
        }

        override fun disconnected() = stop("BLE device disconnected.")

        override fun received(data: ByteArray) {
            if (isConnected && input.trySend(data.copyOf()).isFailure) stop("BLE receive buffer overflow.")
        }
    }

    suspend fun connect(): Boolean = operations.withLock {
        if (isConnected) return@withLock true
        synchronized(this) {
            if (stopped) return@withLock false
            state.value = LinkState.CONNECTING
        }
        try {
            perform(GattStep.CONNECT) { port.connect(events) }
            perform(GattStep.SERVICES, port::discover)
            perform(GattStep.SUBSCRIBE, port::subscribe)
            currentCoroutineContext().ensureActive()
            synchronized(this) {
                if (!stopped) state.value = LinkState.CONNECTED
                !stopped
            }
        } catch (cancelled: CancellationException) {
            stop(null)
            throw cancelled
        } catch (e: Exception) {
            stop(e.message ?: "Could not open the BLE adapter.")
            false
        }
    }

    override fun incoming() = input.receiveAsFlow()

    override suspend fun write(bytes: ByteArray) = operations.withLock {
        check(isConnected) { "BLE adapter is not connected" }
        try {
            // 20 bytes fit the default ATT MTU of 23. No MTU transaction is
            // necessary and none can race subscription or the first request.
            for (offset in bytes.indices step CHUNK_BYTES) {
                val chunk = bytes.copyOfRange(offset, minOf(bytes.size, offset + CHUNK_BYTES))
                perform(GattStep.WRITE) { port.write(chunk) }
            }
        } catch (e: Exception) {
            stop(e.message ?: "BLE write interrupted.")
            throw e
        }
    }

    private suspend fun perform(step: GattStep, start: () -> Boolean) {
        currentCoroutineContext().ensureActive()
        val operation = Pending(step)
        synchronized(this) {
            check(!stopped && pending == null) { "BLE link unavailable" }
            pending = operation
        }
        try {
            if (!start()) throw IOException("BLE ${step.label} rejected or unsupported.")
            val success = withTimeoutOrNull(step.timeoutMs) { operation.done.await() }
            if (success != true) {
                val reason = if (success == null) "timed out" else "failed"
                throw IOException("BLE ${step.label} $reason.")
            }
        } finally {
            synchronized(this) { pending = null }
        }
    }

    override suspend fun close() = stop(null)

    private fun stop(reason: String?) {
        val waiting = synchronized(this) {
            if (stopped) return
            stopped = true
            failureReason = reason
            state.value = if (reason == null) LinkState.DISCONNECTED else LinkState.FAILED
            pending
        }
        input.cancel()
        waiting?.done?.complete(false)
        port.close()
    }

    private companion object {
        const val CHUNK_BYTES = 20
    }
}
