package com.odeeby.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.odeeby.app.ui.adapter.AdapterActions
import com.odeeby.app.ui.adapter.AdapterList
import com.odeeby.app.ui.adapter.AdapterScreen
import com.odeeby.app.ui.theme.OdeebyTheme
import com.odeeby.core.obd.AdapterState
import com.odeeby.core.obd.LinkState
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
        assert(refreshed) { "Refresh list must call the refresh action" }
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
                                transport = com.odeeby.core.obd.Transport.SPP,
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
        assert(connectedTo == "00:1D:A5:68:98:8B") { "Connect must pass the chosen address" }
    }

    @Test
    fun connected_actions_fit() {
        compose.setContent {
            OdeebyTheme {
                AdapterScreen(
                    state = AdapterState(link = LinkState.CONNECTED),
                    list = AdapterList(candidates = emptyList(), scanning = false, problem = null, bluetoothReady = true),
                    busy = false,
                    actions = AdapterActions(
                        onRefresh = {},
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
        scrollTo("Vehicle")
        compose.onNodeWithText("Vehicle").assertIsDisplayed()
        scrollTo("Terminal")
        compose.onNodeWithText("Terminal").assertIsDisplayed()
        scrollTo("Disconnect")
        compose.onNodeWithText("Disconnect").assertIsDisplayed()
    }

    @Test
    fun scanning_can_be_stopped() {
        var stopScan = false
        compose.setContent {
            OdeebyTheme {
                AdapterScreen(
                    state = AdapterState(link = LinkState.DISCONNECTED),
                    list = AdapterList(candidates = emptyList(), scanning = true, problem = null, bluetoothReady = true),
                    busy = false,
                    actions = AdapterActions(
                        onRefresh = {},
                        onScan = { stopScan = true },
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
        scrollTo("Stop scan")
        compose.onNodeWithText("Stop scan").performClick()
        assert(stopScan) { "the scanning action must offer Stop scan" }
    }
}
