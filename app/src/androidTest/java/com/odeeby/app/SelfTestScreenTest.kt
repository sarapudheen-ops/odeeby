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
import com.odeeby.core.obd.SelfTestEntry
import com.odeeby.core.obd.SelfTestReport
import org.junit.Rule
import org.junit.Test

class SelfTestScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private fun shows(text: String) {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(text, substring = true))
        compose.onNodeWithText(text, substring = true).assertIsDisplayed()
    }

    @Test
    fun disconnected_start_is_disabled_and_explained() {
        compose.setContent {
            OdeebyTheme {
                SelfTestScreen(
                    report = null,
                    running = false,
                    progress = 0 to 0,
                    onRun = {},
                    connected = false,
                )
            }
        }
        compose.onNodeWithText("Start self-test").assertIsNotEnabled()
        compose.onNodeWithText("Connect an adapter before starting the self-test.").assertIsDisplayed()
    }

    @Test
    fun a_failed_self_test_keeps_its_error_visible() {
        compose.setContent {
            OdeebyTheme {
                SelfTestScreen(
                    report = null,
                    running = false,
                    progress = 0 to 0,
                    onRun = {},
                    connected = true,
                    problem = "The self-test could not run. Reconnect the adapter and try again.",
                )
            }
        }
        compose.onNodeWithText("The self-test could not run. Reconnect the adapter and try again.").assertIsDisplayed()
    }

    @Test
    fun a_run_that_ended_early_says_so_beside_its_results() {
        val report = SelfTestReport(
            adapter = "vLinker",
            firmware = "2.2",
            batteryVoltage = "12.6",
            startedAtMs = 0,
            finishedAtMs = 1,
            entries = emptyList(),
            rawLog = emptyList(),
            captures = emptyList(),
            problem = "The adapter connection was lost.",
        )
        compose.setContent {
            OdeebyTheme {
                SelfTestScreen(report = report, running = false, progress = 0 to 0, onRun = {}, connected = true)
            }
        }
        shows("The adapter connection was lost.")
    }

    @Test
    fun skipped_presets_are_not_counted_as_failures() {
        val skipped = SelfTestEntry(
            protocolId = "vt-291",
            displayName = "Skipped VT preset",
            preset = "291",
            source = "VT",
            selected = false,
            stprs = null,
            atdp = null,
            atdpn = null,
            probe = ProbeResult("none", "", emptyList(), answered = false, timedOut = false, elapsedMs = 0),
            elapsedMs = 0,
        )
        val answered = skipped.copy(
            protocolId = "elm-6",
            displayName = "CAN",
            preset = "6",
            source = "ELM",
            selected = true,
            probe = ProbeResult("obd", "0100", listOf("7E8 04 41 00 00"), answered = true, timedOut = false, elapsedMs = 10),
            elapsedMs = 10,
        )
        val report = SelfTestReport(
            adapter = "vLinker",
            firmware = "2.2",
            batteryVoltage = "12.6",
            startedAtMs = 0,
            finishedAtMs = 1,
            entries = listOf(skipped, answered),
            rawLog = emptyList(),
            captures = emptyList(),
        )
        compose.setContent {
            OdeebyTheme {
                SelfTestScreen(report = report, running = false, progress = 2 to 2, onRun = {})
            }
        }
        shows("1 of 1 protocols answered")
        shows("deliberately skipped")
        compose.onNodeWithText("preset refused").assertDoesNotExist()
    }
}
