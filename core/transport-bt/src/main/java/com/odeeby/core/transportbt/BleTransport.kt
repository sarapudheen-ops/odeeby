package com.odeeby.core.transportbt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import com.odeeby.core.obd.AdapterLink
import com.odeeby.core.obd.LinkState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID

/**
 * BLE transport for the vLinker MC+.
 *
 * No system pairing: connect, discover services, then pick a notify+write
 * characteristic pair at runtime. The known Vgate UUIDs are used only to
 * prefer a pair when several exist; any suitable pair is accepted. BLE
 * addresses can rotate, so callers must scan by name/service, never MAC.
 */
class BleTransport(
    private val context: Context,
    private val device: BluetoothDevice,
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
    private var gatt: BluetoothGatt? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null

    private var connected = CompletableDeferred<Boolean>()
    private var servicesDiscovered = CompletableDeferred<Boolean>()
    private var descriptorWrite = CompletableDeferred<Boolean>()
    private var mtuReady = CompletableDeferred<Boolean>()
    private var writeComplete = CompletableDeferred<Boolean>()
    private var mtu = 23

    override val isConnected: Boolean
        get() = linkStateFlow.value == LinkState.CONNECTED && writeCharacteristic != null

    @SuppressLint("MissingPermission")
    suspend fun connect(): Boolean {
        if (isConnected) return true
        linkStateFlow.value = LinkState.CONNECTING
        resetGattOperations()
        val openedGatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        } else {
            device.connectGatt(context, false, callback)
        }
        if (openedGatt == null) {
            completePendingOperations(false)
            linkStateFlow.value = LinkState.FAILED
            return false
        }
        gatt = openedGatt
        val result = linkAndDiscover()
        if (!result) {
            close()
            return false
        }
        // The adapter can drop off while the last setup steps run, and a refused
        // MTU does not fail them. The callback has then already left CONNECTING.
        if (!linkStateFlow.compareAndSet(LinkState.CONNECTING, LinkState.CONNECTED)) {
            close()
            return false
        }
        return true
    }

    private suspend fun linkAndDiscover(): Boolean {
        val linked = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { connected.await() } ?: false
        if (!linked) return false
        val discovered = withTimeoutOrNull(SERVICE_TIMEOUT_MS) { servicesDiscovered.await() } ?: false
        if (!discovered) return false
        val pair = gatt?.let { selectNotifyWritePair(it) } ?: return false
        writeCharacteristic = pair.write
        if (!enableNotifications(pair.notify)) return false
        // A failed or absent MTU answer is not fatal: the default 20-byte
        // payload is still enough for the normal short OBD requests.
        requestMtu()
        return true
    }

    private fun resetGattOperations() {
        connected = CompletableDeferred()
        servicesDiscovered = CompletableDeferred()
        descriptorWrite = CompletableDeferred()
        mtuReady = CompletableDeferred()
        writeComplete = CompletableDeferred()
    }

    private fun completePendingOperations(success: Boolean) {
        if (!connected.isCompleted) connected.complete(success)
        if (!servicesDiscovered.isCompleted) servicesDiscovered.complete(success)
        if (!descriptorWrite.isCompleted) descriptorWrite.complete(success)
        if (!mtuReady.isCompleted) mtuReady.complete(success)
        if (!writeComplete.isCompleted) writeComplete.complete(success)
    }

    private data class CharacteristicPair(
        val notify: BluetoothGattCharacteristic,
        val write: BluetoothGattCharacteristic,
    )

    private fun selectNotifyWritePair(gatt: BluetoothGatt): CharacteristicPair? {
        var fallback: CharacteristicPair? = null
        for (service in gatt.services) {
            val notify = service.characteristics.firstOrNull { c ->
                c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0
            }
            val write = service.characteristics.firstOrNull { c ->
                c.properties and (
                    BluetoothGattCharacteristic.PROPERTY_WRITE or
                        BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
                    ) != 0
            }
            if (notify != null && write != null) {
                val pair = CharacteristicPair(notify, write)
                val isKnownVgate = service.uuid.toString().equals(VgateGatt.VGATE_SERVICE, true) ||
                    service.uuid.toString().equals(VgateGatt.FEASYCOM_SERVICE, true)
                if (isKnownVgate) return pair
                if (fallback == null) fallback = pair
            }
        }
        return fallback
    }

    @SuppressLint("MissingPermission")
    private suspend fun enableNotifications(characteristic: BluetoothGattCharacteristic): Boolean {
        val g = gatt ?: return false
        val descriptor = characteristic.getDescriptor(UUID.fromString(VgateGatt.CLIENT_CHARACTERISTIC_CONFIG))
            ?: return false
        if (!g.setCharacteristicNotification(characteristic, true)) return false

        descriptorWrite = CompletableDeferred()
        val accepted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            @Suppress("DEPRECATION")
            g.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ==
                BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            g.writeDescriptor(descriptor)
        }
        if (!accepted) {
            descriptorWrite.complete(false)
            return false
        }
        return withTimeoutOrNull(GATT_OPERATION_TIMEOUT_MS) { descriptorWrite.await() } ?: false
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestMtu() {
        val g = gatt ?: return
        mtuReady = CompletableDeferred()
        val accepted = g.requestMtu(REQUESTED_MTU)
        if (!accepted) {
            mtuReady.complete(false)
            return
        }
        // We only wait so the next command is not sent before the negotiated
        // MTU is in force. If negotiation fails, the default MTU still works.
        withTimeoutOrNull(GATT_OPERATION_TIMEOUT_MS) { mtuReady.await() }
    }

    private val callback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    if (!gatt.discoverServices()) {
                        completePendingOperations(false)
                    }
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    linkStateFlow.value = LinkState.DISCONNECTED
                    completePendingOperations(false)
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            servicesDiscovered.complete(status == BluetoothGatt.GATT_SUCCESS)
            if (status == BluetoothGatt.GATT_SUCCESS && !connected.isCompleted) connected.complete(true)
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            descriptorWrite.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) this@BleTransport.mtu = mtu
            mtuReady.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            writeComplete.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            val value = characteristic.value ?: return
            incomingFlow.tryEmit(value)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            incomingFlow.tryEmit(value)
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun write(bytes: ByteArray) {
        val g = gatt ?: throw IOException("Not connected")
        val c = writeCharacteristic ?: throw IOException("No BLE write characteristic")
        writeMutex.withLock {
            // BLE writes must fit the negotiated MTU. The queue sends short
            // commands, but long requests are chunked defensively.
            val payloadSize = (mtu - 3).coerceAtLeast(20)
            var offset = 0
            while (offset < bytes.size) {
                val end = minOf(offset + payloadSize, bytes.size)
                val chunk = bytes.copyOfRange(offset, end)
                writeComplete = CompletableDeferred()
                val writeType = if (
                    c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0
                ) {
                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                } else {
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                }
                val accepted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeCharacteristic(c, chunk, writeType) == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    c.writeType = writeType
                    @Suppress("DEPRECATION")
                    c.value = chunk
                    @Suppress("DEPRECATION")
                    g.writeCharacteristic(c)
                }
                if (!accepted) throw IOException("GATT write was rejected")
                val completed = withTimeoutOrNull(GATT_OPERATION_TIMEOUT_MS) { writeComplete.await() }
                if (completed != true) throw IOException("GATT write did not complete")
                offset = end
            }
        }
    }

    override fun incoming(): Flow<ByteArray> = incomingFlow.asSharedFlow()

    @SuppressLint("MissingPermission")
    override suspend fun close() {
        completePendingOperations(false)
        try {
            gatt?.disconnect()
        } catch (_: Throwable) {
        }
        try {
            gatt?.close()
        } catch (_: Throwable) {
        }
        gatt = null
        writeCharacteristic = null
        linkStateFlow.value = LinkState.DISCONNECTED
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 15_000L
        private const val SERVICE_TIMEOUT_MS = 15_000L
        private const val GATT_OPERATION_TIMEOUT_MS = 5_000L
        private const val REQUESTED_MTU = 247
    }
}
