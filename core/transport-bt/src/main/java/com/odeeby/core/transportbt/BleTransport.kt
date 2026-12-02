package com.odeeby.core.transportbt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import com.odeeby.core.obd.AdapterLink
import com.odeeby.core.obd.LinkState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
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
    private val scope: CoroutineScope,
) : AdapterLink {

    private val _state = MutableStateFlow(LinkState.DISCONNECTED)
    override val connectionState: Flow<LinkState> = _state.asStateFlow()

    private val _incoming = MutableSharedFlow<ByteArray>(
        extraBufferCapacity = 256,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )

    private val writeMutex = Mutex()
    private var gatt: BluetoothGatt? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    private var connected = CompletableDeferred<Boolean>()
    private var servicesDiscovered = CompletableDeferred<Boolean>()
    private var mtu = 23

    override val isConnected: Boolean
        get() = _state.value == LinkState.CONNECTED && writeCharacteristic != null

    @SuppressLint("MissingPermission")
    suspend fun connect(): Boolean {
        if (isConnected) return true
        _state.value = LinkState.CONNECTING
        connected = CompletableDeferred()
        servicesDiscovered = CompletableDeferred()
        gatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        } else {
            device.connectGatt(context, false, callback)
        }
        val linked = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { connected.await() } ?: false
        if (!linked) {
            close()
            return false
        }
        val discovered = withTimeoutOrNull(SERVICE_TIMEOUT_MS) { servicesDiscovered.await() } ?: false
        if (!discovered) {
            close()
            return false
        }
        val pair = selectNotifyWritePair(gatt ?: return false)
        if (pair == null) {
            close()
            return false
        }
        writeCharacteristic = pair.write
        enableNotifications(pair.notify)
        requestMtu()
        _state.value = LinkState.CONNECTED
        return true
    }

    private data class CharacteristicPair(val notify: BluetoothGattCharacteristic, val write: BluetoothGattCharacteristic)

    private fun selectNotifyWritePair(gatt: BluetoothGatt): CharacteristicPair? {
        var fallback: CharacteristicPair? = null
        for (service in gatt.services) {
            val notify = service.characteristics.firstOrNull { c ->
                c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0
            }
            val write = service.characteristics.firstOrNull { c ->
                c.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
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
    private fun enableNotifications(characteristic: BluetoothGattCharacteristic) {
        val g = gatt ?: return
        g.setCharacteristicNotification(characteristic, true)
        val descriptor = characteristic.getDescriptor(UUID.fromString(VgateGatt.CLIENT_CHARACTERISTIC_CONFIG))
        if (descriptor != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            } else {
                @Suppress("DEPRECATION")
                descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                g.writeDescriptor(descriptor)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun requestMtu() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            gatt?.requestMtu(REQUESTED_MTU)
        }
    }

    private val callback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    gatt.discoverServices()
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    _state.value = LinkState.DISCONNECTED
                    if (!connected.isCompleted) connected.complete(false)
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            servicesDiscovered.complete(status == BluetoothGatt.GATT_SUCCESS)
            if (status == BluetoothGatt.GATT_SUCCESS && !connected.isCompleted) connected.complete(true)
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) this@BleTransport.mtu = mtu
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            @Suppress("DEPRECATION")
            val value = characteristic.value ?: return
            _incoming.tryEmit(value)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            _incoming.tryEmit(value)
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun write(bytes: ByteArray) {
        val g = gatt ?: throw IllegalStateException("Not connected")
        val c = writeCharacteristic ?: throw IllegalStateException("No write characteristic")
        writeMutex.withLock {
            // BLE writes must fit the negotiated MTU. The queue sends short
            // commands, but long requests are chunked defensively.
            val payloadSize = (mtu - 3).coerceAtLeast(20)
            var offset = 0
            while (offset < bytes.size) {
                val end = minOf(offset + payloadSize, bytes.size)
                val chunk = bytes.copyOfRange(offset, end)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeCharacteristic(c, chunk, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
                } else {
                    @Suppress("DEPRECATION")
                    c.value = chunk
                    @Suppress("DEPRECATION")
                    g.writeCharacteristic(c)
                }
                offset = end
            }
        }
    }

    override fun incoming(): Flow<ByteArray> = _incoming.asSharedFlow()

    @SuppressLint("MissingPermission")
    override suspend fun close() {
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
        _state.value = LinkState.DISCONNECTED
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 15_000L
        private const val SERVICE_TIMEOUT_MS = 15_000L
        private const val REQUESTED_MTU = 247
    }
}