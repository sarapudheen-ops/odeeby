package com.odeeby.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.odeeby.app.diagnostics.DiagnosticsRepository
import com.odeeby.app.ui.diagnostics.VehicleActions
import com.odeeby.app.ui.diagnostics.VehicleScreen
import org.junit.Rule
import org.junit.Test

/**
 * Proves the vehicle screen shows what the ECU actually reported, including
 * the two things a readiness table must not hide: the monitors that are not
 * ready, and an ECU whose readiness bytes contradict themselves.
 *
 * The screen is fed a snapshot directly, so no adapter and no car are needed.
 */
class VehicleScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val noActions = VehicleActions(onRefresh = {}, onBack = {})

    @Test
    fun lists_every_monitor_and_marks_the_incomplete_one() {
        val monitors = listOf(
            DiagnosticsRepository.MonitorState("Misfire", supported = true, complete = true),
            DiagnosticsRepository.MonitorState("Evaporative System", supported = true, complete = false),
            DiagnosticsRepository.MonitorState("Secondary Air", supported = false, complete = false),
        )
        compose.setContent {
            OdeebyTheme {
                VehicleScreen(
                    snapshot = DiagnosticsRepository.Snapshot(monitors = monitors),
                    connected = true,
                    actions = noActions,
                )
            }
        }
        compose.onNodeWithText("Misfire: ready").assertIsDisplayed()
        compose.onNodeWithText("Evaporative System: not ready").assertIsDisplayed()
        compose.onNodeWithText("Secondary Air: not supported").assertIsDisplayed()
        compose.onNodeWithText("Not ready: Evaporative System").assertIsDisplayed()
    }

    @Test
    fun says_so_when_the_readiness_layout_is_inconsistent() {
        compose.setContent {
            OdeebyTheme {
                VehicleScreen(
                    snapshot = DiagnosticsRepository.Snapshot(readinessLayoutKnown = false),
                    connected = true,
                    actions = noActions,
                )
            }
        }
        compose.onNodeWithText(
            "This ECU reports its readiness bytes inconsistently, so no monitor is marked ready.",
        ).assertIsDisplayed()
    }

    @Test
    fun names_the_ecu_live_values_come_from() {
        compose.setContent {
            OdeebyTheme {
                VehicleScreen(
                    snapshot = DiagnosticsRepository.Snapshot(liveEcuId = "7E8"),
                    connected = true,
                    actions = noActions,
                )
            }
        }
        compose.onNodeWithText(
            "Live values are read from ECU 7E8; codes and readiness are merged from every ECU.",
        ).assertIsDisplayed()
    }
}
