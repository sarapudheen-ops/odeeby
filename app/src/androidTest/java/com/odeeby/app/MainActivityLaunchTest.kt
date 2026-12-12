package com.odeeby.app

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.regex.Pattern

/** Launch the installed app from its manifest. Only MainActivity installs Compose content. */
class MainActivityLaunchTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val permissionMessage = "Bluetooth permission is needed to list adapters."

    @Test
    fun launcher_shows_the_shell_and_switches_tabs() {
        val launcher = requireNotNull(app.packageManager.getLaunchIntentForPackage(app.packageName))
        assertEquals(MainActivity::class.java.name, launcher.component?.className)

        // Denial must run first on a clean install. Revoking a grant would kill instrumentation.
        ActivityScenario.launch<MainActivity>(Intent(launcher)).use { scenario ->
            denyStartupPermissions()
            assertShell()
            compose.onNodeWithText(permissionMessage).assertIsDisplayed()
            openTab("Database", "DTC lookup")
            openTab("Backup", "Workshop backup")
            openTab("Adapter", "No adapter connected")

            // Simulate granting access in Settings while the app is in the background.
            scenario.moveToState(Lifecycle.State.CREATED)
            for (permission in LAUNCH_PERMISSIONS) {
                device.executeShellCommand("pm grant ${app.packageName} $permission")
                assertEquals(permission, PackageManager.PERMISSION_GRANTED, app.checkSelfPermission(permission))
            }
            scenario.moveToState(Lifecycle.State.RESUMED)
            compose.onNodeWithText(permissionMessage).assertDoesNotExist()
        }

        ActivityScenario.launch<MainActivity>(Intent(launcher)).use { scenario ->
            assertShell()
            compose.onNodeWithText(permissionMessage).assertDoesNotExist()
            openTab("Self-test", "No self-test yet")
            scenario.recreate()
            tab("Self-test").assertIsSelected()
            compose.onNodeWithText("No self-test yet").assertIsDisplayed()
        }
    }

    private fun denyStartupPermissions() {
        // An ActivityScenario can return before the first Compose frame on older devices.
        // UI Automator doesn't advance the Compose clock that drives the permission effect.
        compose.mainClock.advanceTimeByFrame()
        val deny = By.res(Pattern.compile(".*:id/permission_deny_button"))
        // One location/nearby devices prompt, plus notifications from Android 13 onwards.
        repeat(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) 2 else 1) { index ->
            requireNotNull(device.wait(Until.findObject(deny), 15_000)) {
                val grants = LAUNCH_PERMISSIONS.associateWith { app.checkSelfPermission(it) }
                val buttons = device.findObjects(By.clickable(true)).mapNotNull { it.resourceName }
                val dialog = device.findObjects(By.text(Pattern.compile(".+"))).mapNotNull { it.text }.take(5)
                "No Deny button for prompt ${index + 1}: foreground=${device.currentPackageName}, " +
                    "grants=$grants, controls=$buttons, dialog=$dialog"
            }.click()
            device.waitForIdle()
        }
        for (permission in LAUNCH_PERMISSIONS) {
            assertEquals(permission, PackageManager.PERMISSION_DENIED, app.checkSelfPermission(permission))
        }
    }

    private fun assertShell() {
        compose.onNodeWithText("ODEEBY").assertIsDisplayed()
        compose.onNodeWithText("No adapter connected").assertIsDisplayed()
        listOf("Adapter", "Vehicle", "Self-test", "Terminal", "Database").forEach { label ->
            tab(label).assertIsDisplayed().assertHasClickAction()
        }
        tab("Adapter").assertIsSelected()
    }

    // The header repeats the current tab's label but isn't a navigation control.
    private fun tab(label: String) = compose.onNode(isSelectable() and hasText(label))

    private fun openTab(label: String, content: String) {
        tab(label).performClick()
        tab(label).assertIsSelected()
        compose.onNodeWithText(content).assertIsDisplayed()
    }
}
