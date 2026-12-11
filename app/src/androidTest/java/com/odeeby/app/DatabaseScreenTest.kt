package com.odeeby.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.odeeby.app.ui.database.DatabaseHeader
import com.odeeby.app.ui.database.DatabaseTab
import com.odeeby.app.ui.database.DatabaseUiState
import com.odeeby.core.data.vehicle.CatalogStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Proves the database shell renders the coverage the catalog actually has and
 * that its tab strip is wired to the selected tab. The fixture is a state
 * object, so the full 139 MB asset is not unpacked for a UI check.
 */
class DatabaseScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val stats = CatalogStats(
        brands = 189,
        models = 2_863,
        profiles = 1_338,
        pids = 128_915,
        dtcCodes = 51_294,
        dtcTranslations = 22_040,
        vagItems = 531_345,
    )

    @Test
    fun shows_coverage_and_marks_the_selected_tab() {
        compose.setContent {
            OdeebyTheme {
                DatabaseHeader(
                    state = DatabaseUiState(stats = stats, tab = DatabaseTab.DTC),
                    onBack = {},
                    onOpenTab = {},
                )
            }
        }
        compose.onNodeWithText("Vehicle database").assertIsDisplayed()
        compose.onNodeWithText("189 brands · 2863 models · 1338 profiles · 128915 PIDs").assertIsDisplayed()
        compose.onNodeWithText("51294 DTCs · 22040 translations · 531345 VAG items").assertIsDisplayed()
        compose.onNodeWithText("• DTC •").assertIsDisplayed()
        compose.onNodeWithText("Catalog").assertExists()
        compose.onNodeWithText("Backup").assertExists()
    }

    @Test
    fun tabs_and_back_report_their_selection() {
        var opened: DatabaseTab? = null
        var backed = false
        compose.setContent {
            OdeebyTheme {
                // The bare header would put Back at y=0 under the status bar in
                // the Compose test activity, where a physical click never lands.
                Column(modifier = Modifier.padding(24.dp)) {
                    DatabaseHeader(
                        state = DatabaseUiState(stats = stats),
                        onBack = { backed = true },
                        onOpenTab = { opened = it },
                    )
                }
            }
        }
        compose.onNodeWithText("VAG").performClick()
        compose.runOnIdle { assertEquals(DatabaseTab.VAG, opened) }
        compose.onNodeWithText("Back").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(backed) }
    }

    @Test
    fun shows_a_catalog_problem_without_hiding_the_header() {
        compose.setContent {
            OdeebyTheme {
                DatabaseHeader(
                    state = DatabaseUiState(message = "The catalog could not be read."),
                    onBack = {},
                    onOpenTab = {},
                )
            }
        }
        compose.onNodeWithText("The catalog could not be read.").assertIsDisplayed()
        compose.onNodeWithText("Vehicle database").assertIsDisplayed()
    }
}
