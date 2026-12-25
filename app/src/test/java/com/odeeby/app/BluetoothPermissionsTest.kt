package com.odeeby.app

import android.Manifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothPermissionsTest {
    @Test
    fun `legacy discovery requests both permissions its gate requires`() {
        val permissions = bluetoothPermissionsFor(26)
        assertTrue(Manifest.permission.ACCESS_FINE_LOCATION in permissions)
        assertTrue(Manifest.permission.ACCESS_COARSE_LOCATION in permissions)
    }

    @Test
    fun `Android 10 needs fine location but not coarse location`() {
        val permissions = bluetoothPermissionsFor(29)
        assertTrue(Manifest.permission.ACCESS_FINE_LOCATION in permissions)
        assertFalse(Manifest.permission.ACCESS_COARSE_LOCATION in permissions)
    }

    @Test
    fun `modern discovery requests Bluetooth and notification permissions`() {
        val permissions = bluetoothPermissionsFor(35)
        assertEquals(
            listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.POST_NOTIFICATIONS,
            ),
            permissions,
        )
    }
}
