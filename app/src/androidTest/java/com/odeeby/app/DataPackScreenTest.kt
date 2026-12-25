package com.odeeby.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.platform.app.InstrumentationRegistry
import com.odeeby.app.datapack.DataPackScreen
import com.odeeby.app.ui.theme.OdeebyTheme
import org.junit.Rule
import org.junit.Test
import java.io.File

class DataPackScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun empty_pack_state_offers_validated_offline_import() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.filesDir, "data_packs").deleteRecursively()
        compose.setContent {
            OdeebyTheme {
                DataPackScreen(connected = false)
            }
        }
        compose.onNodeWithText("Import JSON").assertIsDisplayed()
        compose.onNodeWithText("Packs are validated before storage. Provenance stays attached to every definition.").assertIsDisplayed()
    }
}
