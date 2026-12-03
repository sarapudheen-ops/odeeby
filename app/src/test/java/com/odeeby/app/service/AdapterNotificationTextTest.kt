package com.odeeby.app.service

import com.odeeby.core.obd.AdapterState
import com.odeeby.core.obd.LinkState
import org.junit.Assert.assertEquals
import org.junit.Test

/** The foreground notification must describe the link the user actually has. */
class AdapterNotificationTextTest {

    @Test
    fun `each link state has its own line`() {
        assertEquals("Waiting for the adapter", AdapterNotificationText.describe(AdapterState()))
        assertEquals(
            "Connecting to the adapter",
            AdapterNotificationText.describe(AdapterState(link = LinkState.CONNECTING)),
        )
        assertEquals(
            "Reconnecting to the adapter",
            AdapterNotificationText.describe(AdapterState(link = LinkState.RECONNECTING)),
        )
        assertEquals(
            "Adapter connection failed",
            AdapterNotificationText.describe(AdapterState(link = LinkState.FAILED)),
        )
    }

    @Test
    fun `a connected adapter shows its voltage when it has one`() {
        assertEquals(
            "Adapter ready · 12.6 V",
            AdapterNotificationText.describe(AdapterState(link = LinkState.CONNECTED, voltage = 12.6)),
        )
        assertEquals(
            "Adapter ready",
            AdapterNotificationText.describe(AdapterState(link = LinkState.CONNECTED)),
        )
    }

    @Test
    fun `initialising wins over the link state`() {
        assertEquals(
            "Preparing the adapter",
            AdapterNotificationText.describe(AdapterState(link = LinkState.CONNECTED, initialising = true)),
        )
    }

    @Test
    fun `a failure shows the adapter's own message`() {
        assertEquals(
            "Could not open the Bluetooth Classic link.",
            AdapterNotificationText.describe(
                AdapterState(link = LinkState.FAILED, lastError = "Could not open the Bluetooth Classic link."),
            ),
        )
    }
}
