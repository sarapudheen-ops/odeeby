package com.odeeby.core.transportbt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import com.odeeby.core.obd.AdapterLink
import com.odeeby.core.obd.LinkState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID

internal interface SerialSocket {
    fun connect()
    fun read(buffer: ByteArray): Int
    fun write(bytes: ByteArray)
    fun close()
}

@SuppressLint("MissingPermission")
private class AndroidSerialSocket(private val socket: BluetoothSocket) : SerialSocket {
    override fun connect() = socket.connect()
    override fun read(buffer: ByteArray): Int = socket.inputStream.read(buffer)

    override fun write(bytes: ByteArray) {
        socket.outputStream.apply {
            write(bytes)
            flush()
        }
    }

    override fun close() = socket.close()
}

/**
 * Single-use Classic link. Android's blocking RFCOMM calls do not observe
 * coroutine cancellation. The process scope runs the actual IO; cancelling
 * the bounded wait closes that same socket without waiting on the IO mutex.
 */
class SppTransport internal constructor(
    private val createSocket: () -> SerialSocket,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : AdapterLink {
    @SuppressLint("MissingPermission")
    constructor(device: BluetoothDevice, scope: CoroutineScope) : this(
        { AndroidSerialSocket(device.createRfcommSocketToServiceRecord(SPP_UUID)) },
        scope,
    )

    private val state = MutableStateFlow(LinkState.DISCONNECTED)
    override val connectionState = state.asStateFlow()
    override val isConnected: Boolean get() = state.value == LinkState.CONNECTED
    private val input = Channel<ByteArray>(64)
    private val operations = Mutex()
    private var stopped = false
    private var socket: SerialSocket? = null
    private var reader: Job? = null

    suspend fun connect(): Boolean = operations.withLock {
        if (isConnected) return@withLock true
        synchronized(this) {
            if (stopped) return@withLock false
            state.value = LinkState.CONNECTING
        }
        try {
            blocking(CONNECT_TIMEOUT_MS) { openSocket() }
            currentCoroutineContext().ensureActive()
            synchronized(this) {
                val connected = socket ?: return@withLock false
                state.value = LinkState.CONNECTED
                reader = scope.launch(io) { readLoop(connected) }
                isConnected
            }
        } catch (cancelled: CancellationException) {
            close()
            throw cancelled
        } catch (_: Exception) {
            withContext(NonCancellable + io) { stop(LinkState.FAILED) }
            false
        }
    }

    private fun openSocket() {
        val candidate = createSocket()
        val accepted = synchronized(this) {
            if (!stopped) socket = candidate
            !stopped
        }
        // Closing while the platform was creating the socket must not leak it.
        if (accepted) candidate.connect() else dispose(candidate)
    }

    private suspend fun readLoop(connected: SerialSocket) {
        val buffer = ByteArray(2048)
        try {
            while (currentCoroutineContext().isActive) {
                val read = connected.read(buffer)
                if (read <= 0) break
                // Backpressure, not DROP_OLDEST: losing bytes can change the reply.
                input.send(buffer.copyOf(read))
            }
            stop(LinkState.DISCONNECTED)
        } catch (cancelled: CancellationException) {
            stop(LinkState.DISCONNECTED)
            throw cancelled
        } catch (_: Exception) {
            stop(LinkState.FAILED)
        }
    }

    override suspend fun write(bytes: ByteArray) = operations.withLock {
        val connected = synchronized(this) { socket?.takeIf { isConnected } } ?: throw IOException("SPP adapter disconnected")
        try {
            blocking(WRITE_TIMEOUT_MS) { connected.write(bytes) }
        } catch (e: Exception) {
            withContext(NonCancellable + io) { stop(LinkState.FAILED) }
            throw e
        }
    }

    // Do not use withContext(IO) for the blocking call itself: cancellation
    // would wait for the call to finish before reaching the close path.
    private suspend fun blocking(timeout: Long, block: () -> Unit) {
        currentCoroutineContext().ensureActive()
        val worker = scope.async(io) {
            try {
                block()
                Result.success(Unit)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
        try {
            val outcome = withTimeoutOrNull(timeout) { worker.await() } ?: throw IOException("SPP operation timed out")
            outcome.getOrThrow()
        } finally {
            worker.cancel()
        }
    }

    override fun incoming() = input.receiveAsFlow()

    override suspend fun close() = withContext(NonCancellable + io) { stop(LinkState.DISCONNECTED) }

    private fun stop(terminal: LinkState) {
        val previous = synchronized(this) {
            if (stopped) return
            stopped = true
            state.value = terminal
            reader?.cancel()
            reader = null
            socket.also { socket = null }
        }
        input.cancel()
        previous?.let(::dispose)
    }

    private fun dispose(previous: SerialSocket) {
        try {
            previous.close()
        } catch (_: Exception) {
            // The socket is no longer reusable even if Android refuses close.
        }
    }

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val CONNECT_TIMEOUT_MS = 15_000L
        private const val WRITE_TIMEOUT_MS = 2_000L
    }
}
