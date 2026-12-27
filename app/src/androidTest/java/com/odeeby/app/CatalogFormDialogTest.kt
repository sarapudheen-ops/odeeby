package com.odeeby.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.odeeby.app.ui.database.CatalogFormDialog
import com.odeeby.app.ui.database.FormField
import com.odeeby.app.ui.theme.OdeebyTheme
import org.junit.Rule
import org.junit.Test

class CatalogFormDialogTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun validation_error_is_inside_the_modal_and_pending_save_locks_actions() {
        compose.setContent {
            OdeebyTheme {
                CatalogFormDialog(
                    title = "Edit PID",
                    fields = emptyList(),
                    onDismiss = {},
                    saving = true,
                    errorMessage = "Divisor must not be zero.",
                    onConfirm = {},
                )
            }
        }
        compose.onNodeWithText("Divisor must not be zero.").assertIsDisplayed()
        compose.onNodeWithText("Saving…").assertIsNotEnabled()
        compose.onNodeWithText("Cancel").assertIsNotEnabled()
    }

    @Test
    fun numeric_metadata_has_an_explicit_clear_action() {
        var clearedIndex = -1
        compose.setContent {
            OdeebyTheme {
                CatalogFormDialog(
                    title = "Edit PID",
                    fields = listOf(FormField("Multiplier", "0.25", clearable = true)),
                    onDismiss = {},
                    onClearField = { clearedIndex = it },
                    onConfirm = {},
                )
            }
        }
        compose.onNodeWithText("Clear").performClick()
        compose.onNodeWithText("Multiplier (cleared)").assertIsDisplayed()
        assert(clearedIndex == 0) { "the clear action must identify its field" }
    }
}
