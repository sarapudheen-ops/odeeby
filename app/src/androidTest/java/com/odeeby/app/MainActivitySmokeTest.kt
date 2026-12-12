package com.odeeby.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test

/** Launches the real activity rather than isolated screen composables. */
class MainActivitySmokeTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun app_shell_renders_content_instead_of_only_a_background() {
        compose.onNodeWithText("ODEEBY").assertIsDisplayed()
    }
}
