package com.odeeby.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import com.odeeby.app.diagnostics.DiagnosticsRepository
import com.odeeby.app.ui.diagnostics.VehicleActions
import com.odeeby.app.ui.diagnostics.VehicleScreen
import com.odeeby.app.ui.theme.OdeebyTheme
import org.junit.Rule
import org.junit.Test

/**
 * Proves the vehicle screen shows what the ECU actually reported, including
 * the two things a readiness table must not hide: the monitors that are not
 * ready, and an ECU whose readiness bytes contradict themselves.
 *
 * The screen is fed a snapshot directly, so no adapter and no car are needed.
 *
 * The evidence cards sit below the live dashboard, so a test that looks at one
 * scrolls the dashboard to it first. Every string below is the screen's exact
 * wording: if the wording changes, this test must change with it.
 */
class VehicleScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val noActions = VehicleActions(onRefresh = {}, onBack = {})

    /**
     * Scrolls the dashboard until [text] is on screen, the way a mechanic would.
     *
     * [performScrollToNode] is called on the scrolling *container* (the node
     * that has the scroll action), and it searches that container for the text.
     * Calling it on the target would be the wrong way round.
     */
    private fun scrollTo(text: String) {
        compose.onNode(hasScrollAction())
            .performScrollToNode(hasText(text, substring = true))
    }

    private fun shows(text: String, substring: Boolean = false) {
        scrollTo(text)
        compose.onNodeWithText(text, substring = substring).assertIsDisplayed()
    }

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
        shows("Misfire: ready")
        shows("Evaporative System: not ready")
        shows("Secondary Air: not supported")
        shows("Not ready: Evaporative System")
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
        shows("Last read problem: 03: CAN codes answer has no count byte (ECU 7E8)")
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
        shows("P0301 · ECU 7E8")
        shows("P0715 · ECU 7E9")
        shows("P0716 · ECU 7E9")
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
        shows("Freeze frame")
        shows("Captured when P0301 was stored")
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
        shows("On-board monitor tests (mode 06)")
        shows("100 km/h (limits 80..200 km/h)", substring = true)
        shows("Module identity")
        shows("ECU name: ECM")
        shows("Calibration IDs: CAL-001")
        shows("CVNs: 12345678")
    }

    @Test
    fun shows_mode_06_read_failures_even_without_results() {
        val problem = "The supported mode 06 tests could not be read."
        compose.setContent {
            OdeebyTheme {
                VehicleScreen(
                    snapshot = DiagnosticsRepository.Snapshot(mode06Problem = problem),
                    connected = true,
                    actions = noActions,
                )
            }
        }
        shows("On-board monitor tests (mode 06)")
        shows(problem)
    }

    @Test
    fun failed_sections_are_unavailable_instead_of_fake_empty_results() {
        compose.setContent {
            OdeebyTheme {
                VehicleScreen(
                    snapshot = DiagnosticsRepository.Snapshot(
                        vin = "PREVIOUS-VIN",
                        supported = setOf(0x0C),
                        storedCodes = listOf(DiagnosticsRepository.CodeEntry("P0301", "7E8")),
                        failedReads = setOf(
                            DiagnosticsRepository.ReadSection.SUPPORTED_PIDS,
                            DiagnosticsRepository.ReadSection.VEHICLE_INFO,
                            DiagnosticsRepository.ReadSection.STORED_CODES,
                        ),
                    ),
                    connected = true,
                    actions = noActions,
                )
            }
        }
        shows("stored unavailable", substring = true)
        shows("VIN read failed")
        shows("PIDs unavailable")
    }

    @Test
    fun names_the_module_behind_the_light_and_a_list_the_car_does_not_have() {
        compose.setContent {
            OdeebyTheme {
                VehicleScreen(
                    snapshot = DiagnosticsRepository.Snapshot(
                        milOn = true,
                        milEcuIds = listOf("7E9"),
                        notOffered = setOf(DiagnosticsRepository.ReadSection.PERMANENT_CODES),
                    ),
                    connected = true,
                    actions = noActions,
                )
            }
        }
        shows("Requested by ECU 7E9")
        shows("permanent not offered by this car", substring = true)
    }

    @Test
    fun decodes_vin_details_offline() {
        compose.setContent {
            OdeebyTheme {
                VehicleScreen(
                    snapshot = DiagnosticsRepository.Snapshot(vin = "1HGCM82633A004352"),
                    connected = true,
                    actions = noActions,
                )
            }
        }
        shows("Honda · United States")
        shows("Model year: 2003 or 2033")
        shows("Check digit: valid")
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
        shows("Live values and readiness are read from ECU 7E8; codes are merged from every ECU.")
    }
}
