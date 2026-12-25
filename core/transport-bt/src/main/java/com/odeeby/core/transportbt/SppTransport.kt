package com.odeeby.core.transportbt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import com.odeeby.core.obd.AdapterLink
import com.odeeby.core.obd.LinkState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID

/**
 * Bluetooth Classic SPP transport for the vLinker MC+.
 *
 * SPP is the preferred Android transport: higher throughput and no GATT
 * connection-interval surprises. The socket is created with the well-known
 * SPP UUID; pairing is done by the user in system settings (PIN 1234).
 */
class SppTransport(
    private val device: BluetoothDevice,
    private val scope: CoroutineScope,
) : AdapterLink {

    private val linkStateFlow = MutableStateFlow(LinkState.DISCONNECTED)
    override val connectionState: Flow<LinkState> = linkStateFlow.asStateFlow()

    /**
     * Without a limit, because a dropped chunk cuts bytes out of the middle of an
     * answer and nothing downstream can tell. The buffer only grows while the
     * reader is behind, and an adapter sends a few kilobytes per answer.
     */
    private val incomingFlow = MutableSharedFlow<ByteArray>(extraBufferCapacity = Int.MAX_VALUE)

    private val writeMutex = Mutex()
    private var socket: BluetoothSocket? = null
    private var readerJob: Job? = null

    override val isConnected: Boolean
        get() = socket?.isConnected == true && linkStateFlow.value == LinkState.CONNECTED

    @SuppressLint("MissingPermission")
    suspend fun connect(): Boolean = withContext(Dispatchers.IO) {
        if (isConnected) return@withContext true
        linkStateFlow.value = LinkState.CONNECTING
        try {
            val s = device.createRfcommSocketToServiceRecord(SPP_UUID)
            socket = s
            val watchdog = scope.launch(Dispatchers.IO) {
                delay(CONNECT_TIMEOUT_MS)
                if (linkStateFlow.value == LinkState.CONNECTING) runCatching { s.close() }
            }
            try {
                s.connect()
                linkStateFlow.value = LinkState.CONNECTED
                readerJob = scope.launch(Dispatchers.IO) { readLoop(s) }
                true
            } finally {
                watchdog.cancel()
            }
        } catch (e: IOException) {
            linkStateFlow.value = LinkState.FAILED
            close()
            false
        }
    }

    private suspend fun readLoop(s: BluetoothSocket) {
        val buffer = ByteArray(2048)
        try {
            val input = s.inputStream
            var keepReading = scope.isActive && s.isConnected
            while (keepReading) {
                val read = try {
                    input.read(buffer)
                } catch (_: IOException) {
                    -1
                }
                if (read <= 0) {
                    keepReading = false
                } else {
                    incomingFlow.emit(buffer.copyOf(read))
                }
            }
        } finally {
            if (linkStateFlow.value == LinkState.CONNECTED) linkStateFlow.value = LinkState.DISCONNECTED
        }
    }

    override suspend fun write(bytes: ByteArray) {
        val s = socket ?: throw IOException("Not connected")
        writeMutex.withLock {
            withContext(Dispatchers.IO) {
                s.outputStream.write(bytes)
                s.outputStream.flush()
            }
        }
    }

    override fun incoming(): Flow<ByteArray> = incomingFlow.asSharedFlow()

    override suspend fun close() {
        readerJob?.cancel()
        readerJob = null
        // A cancelled connect still has to release the socket.
        withContext(NonCancellable + Dispatchers.IO) {
            try {
                socket?.close()
            } catch (_: IOException) {
            }
        }
        socket = null
        linkStateFlow.value = LinkState.DISCONNECTED
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 10_000L
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}
