package com.odeeby.app

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.odeeby.app.ui.database.BackupOptions
import com.odeeby.app.ui.database.BackupState
import com.odeeby.app.ui.database.CatalogEditor
import com.odeeby.app.ui.database.CatalogFormDialog
import com.odeeby.app.ui.database.DatabaseUiState
import com.odeeby.app.ui.database.DtcLookup
import com.odeeby.app.ui.database.DtcLookupPanel
import com.odeeby.app.ui.database.RestoreDialog
import com.odeeby.app.ui.theme.OdeebyTheme
import com.odeeby.core.data.vehicle.CatalogStats
import com.odeeby.core.data.vehicle.DtcRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DatabaseScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun lookup_names_the_submitted_query_not_the_new_draft_and_back_stays_in_the_catalog() {
        var brands = false
        compose.setContent {
            OdeebyTheme {
                DtcLookupPanel(
                    lookup = DtcLookup(
                        draft = "P0301",
                        submitted = "P0420",
                        results = listOf(DtcRecord("Workshop", 1, "P0420", "Catalyst efficiency")),
                    ),
                    onDraft = {},
                    onLookup = {},
                    onAdd = {},
                    onBrands = { brands = true },
                )
            }
        }
        compose.onNodeWithText("P0301").assertIsDisplayed()
        compose.onNodeWithText("1 description for P0420").assertIsDisplayed()
        compose.onNodeWithText("Back to brands").performClick()
        assertTrue(brands)
    }

    @Test
    fun a_submitted_empty_result_is_distinct_from_the_initial_hint() {
        compose.setContent {
            OdeebyTheme {
                DtcLookupPanel(DtcLookup(draft = "P0001", submitted = "P0001"), {}, {}, {}, {})
            }
        }
        compose.onNodeWithText("No descriptions found for P0001.").assertIsDisplayed()
    }

    @Test
    fun cannot_resubmit_or_dismiss_an_edit_while_it_is_being_saved() {
        compose.setContent {
            OdeebyTheme {
                CatalogFormDialog(
                    editor = CatalogEditor.BrandName(),
                    values = listOf("Workshop"),
                    saving = true,
                    problem = null,
                    onChange = { _, _ -> },
                    onDismiss = {},
                    onConfirm = {},
                )
            }
        }
        compose.onNodeWithText("Workshop").assertIsDisplayed()
        compose.onNodeWithText("Saving…").assertIsNotEnabled()
        compose.onNodeWithText("Cancel").assertIsNotEnabled()
    }

    @Test
    fun workshop_backup_never_offers_to_overwrite_local_edits_or_partial_history() {
        val stats = CatalogStats(1, 1, 0, 0, 0)
        val ui = mutableStateOf(DatabaseUiState(stats = stats))
        val requests = mutableListOf<Boolean>()
        compose.setContent {
            OdeebyTheme { BackupOptions(ui.value) { export -> requests.add(export) } }
        }
        compose.onNodeWithText("Earlier catalog · incomplete edit history").assertIsDisplayed()
        compose.onNodeWithText("Choose backup").assertDoesNotExist()
        compose.onNodeWithText("Create backup").assertDoesNotExist()
        compose.runOnIdle { ui.value = DatabaseUiState(stats = stats.copy(trackedEdits = 0)) }
        compose.onNodeWithText("Choose backup").performClick()
        compose.runOnIdle { ui.value = DatabaseUiState(stats = stats.copy(trackedEdits = 1)) }
        compose.onNodeWithText("Choose backup").assertDoesNotExist()
        compose.onNodeWithText("1 workshop edit").assertIsDisplayed()
        compose.onNodeWithText("Create backup").performClick()
        compose.runOnIdle { ui.value = ui.value.copy(backup = BackupState(busy = true)) }
        compose.onNodeWithText("Create backup").assertIsNotEnabled()
        assertEquals(listOf(false, true), requests)
    }

    @Test
    fun restore_requires_a_separate_explicit_confirmation() {
        val events = mutableListOf<String>()
        compose.setContent {
            OdeebyTheme { RestoreDialog(3, onConfirm = { events.add("restore") }, onCancel = { events.add("cancel") }) }
        }
        compose.onNodeWithText("Restore 3 workshop edits?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(listOf("cancel"), events)
        compose.onNodeWithText("Restore edits").performClick()
        assertEquals(listOf("cancel", "restore"), events)
    }
}
