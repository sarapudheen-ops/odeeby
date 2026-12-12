package com.odeeby.core.transportbt

import android.Manifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothSupportTest {
    @Test
    fun `older devices use location for discovery and never request nearby devices`() {
        for (sdk in listOf(26, 28, 29, 30)) {
            assertEquals(listOf(Manifest.permission.ACCESS_FINE_LOCATION), BluetoothSupport.requiredPermissions(sdk))
            assertTrue(BluetoothSupport.requiredPermissions(sdk, scan = false).isEmpty())
        }
    }

    @Test
    fun `nearby devices permissions apply from Android 12 and notifications are independent`() {
        for (sdk in listOf(31, 32, 33, 35)) {
            val nearby = listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            assertEquals(nearby, BluetoothSupport.requiredPermissions(sdk))
            assertEquals(listOf(Manifest.permission.BLUETOOTH_CONNECT), BluetoothSupport.requiredPermissions(sdk, scan = false))
        }
    }
}
