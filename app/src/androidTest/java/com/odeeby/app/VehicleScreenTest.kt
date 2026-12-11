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
    fun shows_the_last_read_problem() {
        compose.setContent {
            OdeebyTheme {
                VehicleScreen(
                    snapshot = DiagnosticsRepository.Snapshot(
                        lastReadProblem = "03: CAN codes answer has no count byte (ECU 7E8)",
                    ),
                    connected = true,
                    actions = noActions,
                )
            }
        }
        compose.onNodeWithText(
            "Last read problem: 03: CAN codes answer has no count byte (ECU 7E8)",
        ).assertIsDisplayed()
    }

    @Test
    fun shows_the_ecu_beside_each_code() {
        compose.setContent {
            OdeebyTheme {
                VehicleScreen(
                    snapshot = DiagnosticsRepository.Snapshot(
                        storedCodes = listOf(DiagnosticsRepository.CodeEntry("P0301", "7E8")),
                        pendingCodes = listOf(DiagnosticsRepository.CodeEntry("P0715", "7E9")),
                        permanentCodes = listOf(DiagnosticsRepository.CodeEntry("P0716", "7E9")),
                    ),
                    connected = true,
                    actions = noActions,
                )
            }
        }
        compose.onNodeWithText("P0301 · ECU 7E8").assertIsDisplayed()
        compose.onNodeWithText("P0715 · ECU 7E9").assertIsDisplayed()
        compose.onNodeWithText("P0716 · ECU 7E9").assertIsDisplayed()
    }

    @Test
    fun shows_the_freeze_frame() {
        compose.setContent {
            OdeebyTheme {
                VehicleScreen(
                    snapshot = DiagnosticsRepository.Snapshot(
                        freezeFrame = DiagnosticsRepository.FreezeFrameState(
                            code = "P0301",
                            values = emptyList(),
                        ),
                    ),
                    connected = true,
                    actions = noActions,
                )
            }
        }
        compose.onNodeWithText("Freeze frame").assertIsDisplayed()
        compose.onNodeWithText("Captured when P0301 was stored").assertIsDisplayed()
    }

    @Test
    fun shows_mode_06_results_and_the_module_identity() {
        compose.setContent {
            OdeebyTheme {
                VehicleScreen(
                    snapshot = DiagnosticsRepository.Snapshot(
                        mode06 = listOf(
                            DiagnosticsRepository.Mode06State(
                                obdMid = 0x01,
                                tid = 0x01,
                                unitAndScaleId = 0x09,
                                testValue = 100,
                                minLimit = 80,
                                maxLimit = 200,
                                ecuId = "7E8",
                            ),
                        ),
                        calibrationIds = listOf("CAL-001"),
                        calibrationVerificationNumbers = listOf("12345678"),
                        ecuName = "ECM",
                    ),
                    connected = true,
                    actions = noActions,
                )
            }
        }
        compose.onNodeWithText("On-board monitor tests (mode 06)").assertIsDisplayed()
        compose.onNodeWithText("MID 01 · TID 01 · 100 (limits 80..200) · ECU 7E8").assertIsDisplayed()
        compose.onNodeWithText("Module identity").assertIsDisplayed()
        compose.onNodeWithText("ECU name: ECM").assertIsDisplayed()
        compose.onNodeWithText("Calibration IDs: CAL-001").assertIsDisplayed()
        compose.onNodeWithText("CVNs: 12345678").assertIsDisplayed()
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
            "Live values and readiness are read from ECU 7E8; codes are merged from every ECU.",
        ).assertIsDisplayed()
    }

    @Test
    fun shows_live_and_readiness_ecus_when_they_differ() {
        compose.setContent {
            OdeebyTheme {
                VehicleScreen(
                    snapshot = DiagnosticsRepository.Snapshot(liveEcuId = "7E9", readinessEcuId = "7E8"),
                    connected = true,
                    actions = noActions,
                )
            }
        }
        compose.onNodeWithText(
            "Live values read from ECU 7E9; readiness read from ECU 7E8; codes are merged from every ECU.",
        ).assertIsDisplayed()
    }
}
