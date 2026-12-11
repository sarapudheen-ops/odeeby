package com.odeeby.app

import android.Manifest
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test

/**
 * Launches the real activity on a real emulator.
 *
 * This is the only test that proves the app opens at all. The other UI tests
 * call a screen composable directly with fake data, which is why a startup
 * crash could reach a phone while every test stayed green: the crash happens
 * while the shell builds the ViewModel, and no test ever built the shell.
 *
 * The permissions are granted before launch because that is the state most
 * installs are in by the second run; the crash this guards against was worse
 * on a fresh install, so the grant is deliberately not the interesting part —
 * the header and the tab bar appearing is.
 */
class MainActivityLaunchTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun launches_and_shows_the_shell_not_a_blank_window() {
        // The wordmark and the first screen's headline: if composition dies
        // during ViewModel construction, neither node exists.
        compose.onNodeWithText("ODEEBY").assertIsDisplayed()
        compose.onNodeWithText("Adapter").assertIsDisplayed()
        compose.onNodeWithText("No adapter connected").assertIsDisplayed()
    }

    companion object {
        @JvmStatic
        @BeforeClass
        fun grantPermissions() {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val automation = instrumentation.uiAutomation
            val pkg = instrumentation.targetContext.packageName
            val permissions = buildList {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    add(Manifest.permission.BLUETOOTH_SCAN)
                    add(Manifest.permission.BLUETOOTH_CONNECT)
                } else {
                    add(Manifest.permission.ACCESS_FINE_LOCATION)
                    add(Manifest.permission.ACCESS_COARSE_LOCATION)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            permissions.forEach { permission ->
                runCatching {
                    automation.executeShellCommand("pm grant $pkg $permission").use { pfd ->
                        java.io.FileInputStream(pfd.fileDescriptor).readBytes()
                    }
                }
            }
        }
    }
}
