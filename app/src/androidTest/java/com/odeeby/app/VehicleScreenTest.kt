package com.odeeby.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.odeeby.app.diagnostics.DiagnosticsRepository
import com.odeeby.app.ui.diagnostics.VehicleActions
import com.odeeby.app.ui.diagnostics.VehicleScreen
import com.odeeby.core.data.vehicle.DtcRecord
import com.odeeby.core.data.vehicle.PidDetails
import com.odeeby.core.data.vehicle.PidRecord
import org.junit.Assert.assertTrue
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
    fun shows_every_bundled_description_beside_a_code() {
        val descriptions = listOf(
            DtcRecord("Generic", 0, "P0301", "Cylinder 1 misfire detected"),
            DtcRecord("BMW", 1, "P0301", "Cylinder 1 misfire"),
        )
        compose.setContent {
            OdeebyTheme {
                VehicleScreen(
                    snapshot = DiagnosticsRepository.Snapshot(
                        storedCodes = listOf(
                            DiagnosticsRepository.CodeEntry("P0301", "7E8", descriptions),
                        ),
                    ),
                    connected = true,
                    actions = noActions,
                )
            }
        }
        compose.onNodeWithText("Generic: Cylinder 1 misfire detected").assertIsDisplayed()
        compose.onNodeWithText("BMW: Cylinder 1 misfire").assertIsDisplayed()
    }

    @Test
    fun says_when_a_code_has_no_bundled_description() {
        compose.setContent {
            OdeebyTheme {
                VehicleScreen(
                    snapshot = DiagnosticsRepository.Snapshot(
                        storedCodes = listOf(DiagnosticsRepository.CodeEntry("P0999", "7E8")),
                    ),
                    connected = true,
                    actions = noActions,
                )
            }
        }
        compose.onNodeWithText(
            "No bundled description. Open Vehicle database to add one.",
        ).assertIsDisplayed()
    }

    @Test
    fun shows_selected_catalog_values_and_never_turns_a_problem_into_a_zero() {
        val good = PidRecord(
            shard = 0,
            docKey = "0",
            seq = 0,
            command = "220105",
            name = "Engine oil level",
            shortName = null,
            header = null,
            details = PidDetails(dataLength = 2),
        )
        val missing = good.copy(seq = 1, command = "220106", name = "Oil temperature")
        compose.setContent {
            OdeebyTheme {
                VehicleScreen(
                    snapshot = DiagnosticsRepository.Snapshot(
                        catalogProfile = "Fixture profile",
                        catalogRecords = listOf(good, missing),
                        catalogValues = mapOf(
                            good.key to DiagnosticsRepository.CatalogValue("3.5", null),
                            missing.key to DiagnosticsRepository.CatalogValue(null, "No answer"),
                        ),
                    ),
                    connected = true,
                    actions = noActions,
                )
            }
        }
        // The generic dashboard has nine rows, so the catalog section starts
        // below the fold on a phone-sized emulator. Scroll each row into view
        // instead of treating an off-screen LazyColumn item as missing.
        for (text in listOf("Catalog live values · Fixture profile", "Engine oil level", "3.5", "No answer")) {
            compose.onNode(hasScrollAction()).performScrollToNode(hasText(text))
            compose.onNodeWithText(text).assertIsDisplayed()
        }
    }

    @Test
    fun opens_the_database_from_the_vehicle_screen() {
        var opened = false
        compose.setContent {
            OdeebyTheme {
                VehicleScreen(
                    snapshot = DiagnosticsRepository.Snapshot(),
                    connected = false,
                    actions = VehicleActions(onRefresh = {}, onBack = {}, onDatabase = { opened = true }),
                )
            }
        }
        compose.onNodeWithText("Database").performClick()
        assertTrue(opened)
    }
}
