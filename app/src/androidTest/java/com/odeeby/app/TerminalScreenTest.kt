package com.odeeby.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.odeeby.app.ui.terminal.TerminalActions
import com.odeeby.app.ui.terminal.TerminalScreen
import com.odeeby.app.ui.theme.OdeebyTheme
import org.junit.Rule
import org.junit.Test

class TerminalScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun send_and_secondary_actions_have_accessible_labels() {
        compose.setContent {
            OdeebyTheme {
                TerminalScreen(
                    lines = emptyList(),
                    connected = true,
                    actions = TerminalActions(onSend = {}, onClear = {}),
                )
            }
        }
        compose.onNodeWithContentDescription("Send command").assertIsDisplayed()
        compose.onNodeWithText("CLEAR").assertIsDisplayed()
        compose.onNodeWithText("COPY TRANSCRIPT").assertIsDisplayed()
    }
}
