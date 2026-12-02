package com.odeeby.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.odeeby.app.ui.adapter.AdapterActions
import com.odeeby.app.ui.adapter.AdapterList
import com.odeeby.app.ui.adapter.AdapterScreen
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
                    ),
                )
            }
        }
        compose.onNodeWithText("No adapter connected").assertIsDisplayed()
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
                    actions = AdapterActions({}, {}, {}, {}, {}, {}),
                )
            }
        }
        compose.onNodeWithText("Battery 11.4 V — low. Readings may be unreliable.").assertIsDisplayed()
    }
}
