package com.odeeby.app.adapter

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import com.odeeby.core.transportbt.BluetoothSupport

/** Permission failures between the preflight and a system call are handled by discovery. */
@SuppressLint("MissingPermission")
internal class AndroidBluetoothRadio(private val context: Context) : DiscoveryRadio {
    override fun status(): RadioStatus {
        if (!BluetoothSupport.hasPermissions(context)) return RadioStatus.NO_PERMISSION
        val adapter = BluetoothSupport.adapter(context) ?: return RadioStatus.ABSENT
        return if (adapter.isEnabled) RadioStatus.READY else RadioStatus.OFF
    }

    override fun bonded(): List<DiscoveredDevice> = BluetoothSupport.adapter(context)?.bondedDevices.orEmpty().mapNotNull { device ->
        if (device.type == BluetoothDevice.DEVICE_TYPE_LE) return@mapNotNull null
        device.name?.let { DiscoveredDevice(it, device.address) }
    }

    override fun scan(events: ScanEvents): ActiveScan {
        val scanner = checkNotNull(BluetoothSupport.adapter(context)?.bluetoothLeScanner)
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                try {
                    if (!BluetoothSupport.hasPermissions(context)) {
                        events.permissionLost()
                        return
                    }
                    val device = result.device ?: return
                    val label = result.scanRecord?.deviceName ?: device.name ?: return
                    events.found(DiscoveredDevice(label, device.address))
                } catch (_: SecurityException) {
                    events.permissionLost()
                } catch (_: RuntimeException) {
                    events.failed("Lost access to the BLE scanner. Refresh and try again.")
                }
            }

            override fun onScanFailed(errorCode: Int) {
                events.failed("BLE scan failed (code $errorCode). Try once more, then restart Bluetooth.")
            }
        }
        try {
            scanner.startScan(callback)
        } catch (e: RuntimeException) {
            // Even an unsuccessful start may have registered the callback.
            try {
                scanner.stopScan(callback)
            } catch (cleanup: RuntimeException) {
                e.addSuppressed(cleanup)
            }
            throw e
        }
        return ActiveScan { scanner.stopScan(callback) }
    }
}
