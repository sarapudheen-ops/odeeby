package com.odeeby.core.transportbt

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/** Runtime permission and adapter checks for Bluetooth Classic and BLE. */
object BluetoothSupport {

    fun requiredPermissions(): Array<String> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }.toTypedArray()

    fun hasPermissions(context: Context): Boolean =
        requiredPermissions().all { permission ->
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        }

    fun adapter(context: Context): BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    fun isBluetoothEnabled(context: Context): Boolean = adapter(context)?.isEnabled == true

    fun hasBle(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
}

/** SPP is the preferred transport on Android: it is faster and more stable. */
enum class TransportPreference {
    SPP_PREFERRED,
    BLE_PREFERRED,
    SPP_ONLY,
    BLE_ONLY,
}

/**
 * A discovered adapter candidate. BLE addresses can rotate every power cycle,
 * so identity is the advertised name/service, never the MAC.
 */
data class AdapterCandidate(
    val name: String,
    val address: String,
    val transport: TransportKind,
    val bonded: Boolean,
    val rssi: Int? = null,
)

enum class TransportKind {
    SPP,
    BLE,
}

/**
 * The vLinker MC+ advertises as "vLinker MC-IOS" / "vLinker MC+" over BLE and
 * pairs as "vLinker MC-Android" / "vLinker MC" over Classic. Matching is by
 * name prefix so firmware suffix changes do not break discovery.
 */
object VgateNames {
    private val CLASSIC = listOf("vLinker MC-Android", "vLinker MC", "V_Link", "Vgate")
    private val BLE = listOf("vLinker MC-IOS", "vLinker MC+", "vLinker MC")

    fun isVgateClassic(name: String?): Boolean =
        name != null && CLASSIC.any { name.startsWith(it, ignoreCase = true) }

    fun isVgateBle(name: String?): Boolean =
        name != null && BLE.any { name.startsWith(it, ignoreCase = true) }

    fun isVgate(name: String?): Boolean = isVgateClassic(name) || isVgateBle(name)
}

/**
 * Known Vgate BLE GATT layouts. These are *hints only*: the transport must
 * discover services at runtime and choose a notify+write pair, never hardcode
 * one UUID.
 */
object VgateGatt {
    const val VGATE_SERVICE = "e7810a71-73ae-499d-8c15-faa9aef0c3f2"
    const val VGATE_CHARACTERISTIC = "bef8d6c9-9c21-4c9e-b632-bd58c1009f9f"
    const val FEASYCOM_SERVICE = "000018f0-0000-1000-8000-00805f9b34fb"
    const val FEASYCOM_NOTIFY = "00002af0-0000-1000-8000-00805f9b34fb"
    const val FEASYCOM_WRITE = "00002af1-0000-1000-8000-00805f9b34fb"
    const val CLIENT_CHARACTERISTIC_CONFIG = "00002902-0000-1000-8000-00805f9b34fb"
}
