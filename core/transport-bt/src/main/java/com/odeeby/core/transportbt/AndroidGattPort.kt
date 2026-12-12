package com.odeeby.core.transportbt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import java.util.UUID

/**
 * One-use Android boundary. Permissions are checked before opening; they can
 * still be revoked while the operation is pending. Errors propagate to the
 * owning transport, which invalidates the link and releases the handle.
 */
@SuppressLint("MissingPermission")
internal class AndroidGattPort(private val context: Context, private val device: BluetoothDevice) : GattPort {
    private class Endpoints(
        val input: BluetoothGattCharacteristic,
        val output: BluetoothGattCharacteristic,
        val writeType: Int,
        val ccc: BluetoothGattDescriptor,
    )

    private lateinit var events: GattEvents

    @Volatile
    private var handle: BluetoothGatt? = null

    @Volatile
    private var endpoints: Endpoints? = null
    private var closed = false

    @Synchronized
    override fun connect(events: GattEvents): Boolean {
        if (closed || handle != null) return false
        this.events = events
        handle = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        return handle != null
    }

    // An immediate connection callback may be posted before connectGatt returns.
    @Synchronized
    private fun current(gatt: BluetoothGatt): Boolean = handle === gatt && !closed

    override fun discover(): Boolean = handle?.discoverServices() == true

    private fun endpointsFor(service: BluetoothGattService): Endpoints? {
        val layout = VgateGatt.layout(service.uuid.toString()) ?: return null
        val input = service.characteristics.singleOrNull { it.uuid.toString() == layout.notifications } ?: return null
        val output = service.characteristics.singleOrNull { it.uuid.toString() == layout.writes } ?: return null
        return checkProperties(input, output)
    }

    private fun checkProperties(input: BluetoothGattCharacteristic, output: BluetoothGattCharacteristic): Endpoints? {
        if (input.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY == 0) return null
        val writeType = VgateGatt.writeType(output.properties) ?: return null
        val descriptor = input.getDescriptor(UUID.fromString(VgateGatt.CLIENT_CHARACTERISTIC_CONFIG)) ?: return null
        return Endpoints(input, output, writeType, descriptor)
    }

    @Suppress("DEPRECATION")
    override fun subscribe(): Boolean {
        val gatt = handle ?: return false
        val pair = gatt.services.firstNotNullOfOrNull(::endpointsFor) ?: return false
        endpoints = pair
        if (!gatt.setCharacteristicNotification(pair.input, true)) return false
        val value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(pair.ccc, value) == BluetoothStatusCodes.SUCCESS
        } else {
            pair.ccc.setValue(value) && gatt.writeDescriptor(pair.ccc)
        }
    }

    @Suppress("DEPRECATION")
    override fun write(bytes: ByteArray): Boolean {
        val gatt = handle ?: return false
        val pair = endpoints ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(pair.output, bytes, pair.writeType) == BluetoothStatusCodes.SUCCESS
        } else {
            pair.output.writeType = pair.writeType
            pair.output.setValue(bytes) && gatt.writeCharacteristic(pair.output)
        }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (!current(gatt)) return
            when {
                status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED -> events.disconnected()
                newState == BluetoothProfile.STATE_CONNECTED -> events.complete(GattStep.CONNECT, true)
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (current(gatt)) events.complete(GattStep.SERVICES, status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (current(gatt) && descriptor === endpoints?.ccc) {
                events.complete(GattStep.SUBSCRIBE, status == BluetoothGatt.GATT_SUCCESS)
            }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (current(gatt) && characteristic === endpoints?.output) {
                events.complete(GattStep.WRITE, status == BluetoothGatt.GATT_SUCCESS)
            }
        }

        @Deprecated("Deprecated in API 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (current(gatt) && characteristic === endpoints?.input) characteristic.value?.let(events::received)
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (current(gatt) && characteristic === endpoints?.input) events.received(value)
        }
    }

    override fun close() {
        val gatt = synchronized(this) {
            if (closed) return
            closed = true
            endpoints = null
            handle.also { handle = null }
        } ?: return
        try {
            gatt.disconnect()
        } catch (_: RuntimeException) {
            // Even when permission has been withdrawn, still attempt close().
        }
        try {
            gatt.close()
        } catch (_: RuntimeException) {
            // The handle is retired and callbacks can no longer reach the link.
        }
    }
}
