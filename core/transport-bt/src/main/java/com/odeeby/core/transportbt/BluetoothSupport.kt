package com.odeeby.core.transportbt

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** Use the same runtime policy for permission prompts, discovery and opening a device. */
object BluetoothSupport {
    fun requiredPermissions(sdk: Int = Build.VERSION.SDK_INT, scan: Boolean = true): List<String> = when {
        sdk >= Build.VERSION_CODES.S && scan -> listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        sdk >= Build.VERSION_CODES.S -> listOf(Manifest.permission.BLUETOOTH_CONNECT)
        scan -> listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        else -> emptyList() // BLUETOOTH and BLUETOOTH_ADMIN are install-time permissions up to API 30.
    }

    fun hasPermissions(context: Context, scan: Boolean = true): Boolean = requiredPermissions(scan = scan).all { permission ->
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    fun adapter(context: Context): BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter

    /** Recheck the address and pairing at the point of use, not just when the list was drawn. */
    @SuppressLint("MissingPermission")
    fun device(context: Context, address: String, classic: Boolean): BluetoothDevice? {
        if (!hasPermissions(context, scan = false)) return null
        val bt = adapter(context)?.takeIf { it.isEnabled } ?: return null
        if (!classic) return bt.getRemoteDevice(address)
        return bt.bondedDevices.firstOrNull { it.address == address && VgateNames.isVgateClassic(it.name) }
    }
}

/** A name narrows discovery, not proof of identity. BLE also requires a known GATT layout. */
object VgateNames {
    private val classic = listOf("vLinker MC-Android", "vLinker MC", "V_Link", "Vgate iCar")
    private val ble = listOf("vLinker MC-IOS", "vLinker MC+", "vLinker MC")

    fun isVgateClassic(name: String?): Boolean = name?.let { n -> classic.any { n.startsWith(it, true) } } == true

    fun isVgateBle(name: String?): Boolean = name?.let { n -> ble.any { n.startsWith(it, true) } } == true
}

/** Only a matching service AND its documented endpoints can receive adapter setup. */
object VgateGatt {
    const val VGATE_SERVICE = "e7810a71-73ae-499d-8c15-faa9aef0c3f2"
    const val VGATE_CHARACTERISTIC = "bef8d6c9-9c21-4c9e-b632-bd58c1009f9f"
    const val FEASYCOM_SERVICE = "000018f0-0000-1000-8000-00805f9b34fb"
    const val FEASYCOM_NOTIFY = "00002af0-0000-1000-8000-00805f9b34fb"
    const val FEASYCOM_WRITE = "00002af1-0000-1000-8000-00805f9b34fb"
    const val CLIENT_CHARACTERISTIC_CONFIG = "00002902-0000-1000-8000-00805f9b34fb"

    internal data class Layout(val notifications: String, val writes: String)

    internal fun layout(service: String): Layout? = when (service.lowercase()) {
        VGATE_SERVICE -> Layout(VGATE_CHARACTERISTIC, VGATE_CHARACTERISTIC)
        FEASYCOM_SERVICE -> Layout(FEASYCOM_NOTIFY, FEASYCOM_WRITE)
        else -> null
    }

    internal fun writeType(properties: Int): Int? = when {
        properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0 -> BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0 -> BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        else -> null
    }
}
