package com.odeeby.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.odeeby.app.ui.adapter.SelfTestScreen
import com.odeeby.app.ui.theme.OdeebyTheme
import org.junit.Rule
import org.junit.Test

class SelfTestScreenTest {
    @get:Rule
    val compose = createComposeRule()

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
}
