package com.odeeby.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import com.odeeby.app.ui.adapter.SelfTestScreen
import com.odeeby.app.ui.theme.OdeebyTheme
import com.odeeby.core.obd.ProbeResult
import com.odeeby.core.obd.Protocols
import com.odeeby.core.obd.SelfTestEntry
import com.odeeby.core.obd.SelfTestReport
import org.junit.Rule
import org.junit.Test

class SelfTestScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun cannot_start_or_copy_a_failed_run_after_disconnect() {
        compose.setContent {
            OdeebyTheme {
                SelfTestScreen(null, false, 0 to 0, {}, connected = false, problem = "Connection lost.")
            }
        }
        compose.onNodeWithText("Start self-test").assertIsNotEnabled()
        compose.onNodeWithText("Connection lost.").assertIsDisplayed()
        compose.onNodeWithText("Copy JSON").assertDoesNotExist()
    }

    @Test
    fun scrolls_through_both_labels_of_every_disputed_selector() {
        val entries = Protocols.selfTestPresets.map {
            SelfTestEntry(
                protocolId = it.id,
                displayName = it.displayName,
                preset = it.preset,
                source = it.source.name,
                selected = false,
                stprs = null,
                atdp = null,
                atdpn = null,
                probe = ProbeResult("none", "", emptyList(), false, false, 0),
                elapsedMs = 1,
            )
        }
        val report = SelfTestReport("test adapter", null, "12.6V", 0, 1, entries, emptyList())
        compose.setContent {
            OdeebyTheme {
                SelfTestScreen(report, false, 0 to 0, {}, connected = true, problem = null)
            }
        }
        compose.onNodeWithText("No preset was confirmed by the adapter.").assertIsDisplayed()
        val lastName = entries.last().displayName
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(lastName))
        compose.onNodeWithText(lastName).assertIsDisplayed()
    }
}
