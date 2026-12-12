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
import com.odeeby.core.obd.CodeMode
import com.odeeby.core.obd.CodeRead
import com.odeeby.core.obd.ObdService
import com.odeeby.core.obd.ReadIssue
import com.odeeby.core.obd.ReadState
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

    private fun shows(text: String) {
        scrollTo(text)
        compose.onNodeWithText(text).assertIsDisplayed()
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
                        codeReads = mapOf(
                            CodeMode.STORED to verified(CodeMode.STORED, "P0301", "7E8"),
                            CodeMode.PENDING to verified(CodeMode.PENDING, "P0715", "7E9"),
                            CodeMode.PERMANENT to verified(CodeMode.PERMANENT, "P0716", "7E9"),
                        ),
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
        shows("MID 01 · TID 01 · 100 (limits 80..200) · raw, scale ID 09 · ECU 7E8")
        shows("Module identity")
        shows("ECU name: ECM")
        shows("Calibration IDs: CAL-001")
        shows("CVNs: 12345678")
    }

    @Test
    fun names_the_ecu_readiness_came_from() {
        compose.setContent {
            OdeebyTheme {
                VehicleScreen(
                    snapshot = DiagnosticsRepository.Snapshot(readinessEcuId = "7E9"),
                    connected = true,
                    actions = noActions,
                )
            }
        }
        shows("Readiness and MIL: ECU 7E9")
    }

    private fun verified(mode: CodeMode, code: String, ecu: String) =
        CodeRead(mode, listOf(ObdService.Dtc(code, ecu)), setOf(ecu), emptyList())

    @Test
    fun distinguishes_verified_zero_no_data_and_an_unread_mode() {
        val results = mapOf(
            CodeMode.STORED to CodeRead(CodeMode.STORED, emptyList(), setOf("7E8"), emptyList()),
            CodeMode.PENDING to CodeRead(CodeMode.PENDING, emptyList(), emptySet(), listOf(ReadIssue(ReadState.NO_DATA, "NO DATA"))),
        )
        compose.setContent {
            OdeebyTheme {
                VehicleScreen(DiagnosticsRepository.Snapshot(codeReads = results), connected = true, actions = noActions)
            }
        }
        shows("Stored: 0 · Pending: no reply · Permanent: not read")
    }
}
