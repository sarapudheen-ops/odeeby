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
 * Launches the real activity on a real emulator. This is the only test that
 * proves the app opens at all; the other UI tests call composables directly.
 */
class MainActivityLaunchTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun launches_and_shows_adapter_screen() {
        compose.onNodeWithText("Odeeby").assertIsDisplayed()
        compose.onNodeWithText("Adapters near you").assertIsDisplayed()
    }

    companion object {
        @JvmStatic
        @BeforeClass
        fun grantPermissions() {
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            val pkg = InstrumentationRegistry.getInstrumentation().targetContext.packageName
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
