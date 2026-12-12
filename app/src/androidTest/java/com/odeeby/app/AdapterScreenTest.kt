package com.odeeby.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.odeeby.app.ui.adapter.AdapterActions
import com.odeeby.app.ui.adapter.AdapterList
import com.odeeby.app.ui.adapter.AdapterScreen
import com.odeeby.app.ui.theme.OdeebyTheme
import com.odeeby.core.obd.AdapterIdentity
import com.odeeby.core.obd.AdapterState
import com.odeeby.core.obd.LinkState
import com.odeeby.core.obd.Transport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Proves the adapter screen renders and that its only actions are the ones the
 * mechanic chooses. It never touches a real Bluetooth link.
 */
class AdapterScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private fun scrollTo(text: String) {
        compose.onNode(hasScrollAction())
            .performScrollToNode(hasText(text, substring = true))
    }

    @Test
    fun shows_no_adapter_and_offers_refresh() {
        var refreshed = false
        compose.setContent {
            OdeebyTheme {
                AdapterScreen(
                    state = AdapterState(link = LinkState.DISCONNECTED),
                    list = AdapterList(
                        candidates = emptyList(),
                        scanning = false,
                        problem = null,
                        bluetoothReady = true,
                    ),
                    busy = false,
                    actions = AdapterActions(
                        onRefresh = { refreshed = true },
                        onScan = {},
                        onConnect = {},
                        onDisconnect = {},
                        onSelfTest = {},
                        onTerminal = {},
                        onVehicle = {},
                        onDatabase = {},
                    ),
                )
            }
        }
        compose.onNodeWithText("No adapter connected").assertIsDisplayed()
        scrollTo("Refresh list")
        compose.onNodeWithText("Refresh list").performClick()
        assertTrue("Refresh list must call the refresh action", refreshed)
    }

    @Test
    fun shows_battery_warning_when_voltage_is_low() {
        compose.setContent {
            OdeebyTheme {
                AdapterScreen(
                    state = AdapterState(link = LinkState.CONNECTED, voltage = 11.4),
                    list = AdapterList(emptyList(), false, null, true),
                    busy = false,
                    actions = AdapterActions({}, {}, {}, {}, {}, {}, {}, {}),
                )
            }
        }
        scrollTo("Battery 11.4 V — low. Readings may be unreliable.")
        compose.onNodeWithText("Battery 11.4 V — low. Readings may be unreliable.").assertIsDisplayed()
    }

    @Test
    fun offers_action_buttons_only_for_the_selected_adapter() {
        var connectedTo: String? = null
        compose.setContent {
            OdeebyTheme {
                AdapterScreen(
                    state = AdapterState(link = LinkState.DISCONNECTED),
                    list = AdapterList(
                        candidates = listOf(
                            com.odeeby.app.adapter.AdapterCandidate(
                                name = "vLinker MC-Android",
                                address = "00:1D:A5:68:98:8B",
                                transport = Transport.SPP,
                                vgate = true,
                                bonded = true,
                            ),
                        ),
                        scanning = false,
                        problem = null,
                        bluetoothReady = true,
                    ),
                    busy = false,
                    actions = AdapterActions(
                        onRefresh = {},
                        onScan = {},
                        onConnect = { connectedTo = it.address },
                        onDisconnect = {},
                        onSelfTest = {},
                        onTerminal = {},
                        onVehicle = {},
                        onDatabase = {},
                    ),
                )
            }
        }
        scrollTo("vLinker MC-Android")
        compose.onNodeWithText("vLinker MC-Android").assertIsDisplayed()
        scrollTo("Connect")
        compose.onNodeWithText("Connect").performClick()
        assertEquals("Connect must pass the chosen address", "00:1D:A5:68:98:8B", connectedTo)
    }

    @Test
    fun recovery_is_available_even_without_bluetooth_access() {
        var refreshed = false
        var settings = false
        compose.setContent {
            OdeebyTheme {
                AdapterScreen(
                    state = AdapterState(),
                    list = AdapterList(emptyList(), false, "Bluetooth unavailable", false),
                    busy = false,
                    actions = AdapterActions(
                        onRefresh = { refreshed = true },
                        onScan = { error("Not allowed to scan") },
                        onConnect = {},
                        onDisconnect = {},
                        onSelfTest = {},
                        onTerminal = {},
                        onVehicle = {},
                        onDatabase = {},
                        onSettings = { settings = true },
                    ),
                )
            }
        }
        scrollTo("Refresh list")
        compose.onNodeWithText("Refresh list").performClick()
        compose.onNodeWithText("Settings").performClick()
        assertTrue(refreshed && settings)
    }

    @Test
    fun a_running_scan_can_be_stopped() {
        var stopped = false
        compose.setContent {
            OdeebyTheme {
                AdapterScreen(
                    state = AdapterState(),
                    list = AdapterList(emptyList(), true, null, true),
                    busy = false,
                    actions = AdapterActions({}, { stopped = true }, {}, {}, {}, {}, {}, {}),
                )
            }
        }
        scrollTo("Stop scan")
        compose.onNodeWithText("Stop scan").performClick()
        assertTrue(stopped)
    }

    @Test
    fun disconnect_keeps_a_full_button_on_a_narrow_screen_with_large_text() {
        var disconnected = false
        val identity = AdapterIdentity(Transport.BLE, "vLinker MC+ workshop adapter with a long device name", null)
        compose.setContent {
            val scale = Density(LocalDensity.current.density, fontScale = 1.6f)
            CompositionLocalProvider(LocalDensity provides scale) {
                OdeebyTheme {
                    Box {
                        AdapterScreen(
                            state = AdapterState(link = LinkState.CONNECTED, identity = identity),
                            list = AdapterList(emptyList(), false, null, true),
                            busy = false,
                            actions = AdapterActions({}, {}, {}, { disconnected = true }, {}, {}, {}, {}),
                            modifier = Modifier.width(300.dp),
                        )
                    }
                }
            }
        }
        scrollTo("Disconnect")
        compose.onNodeWithText("Disconnect").assertIsDisplayed().assertHasClickAction().assertWidthIsAtLeast(100.dp).performClick()
        assertTrue(disconnected)
    }
}
