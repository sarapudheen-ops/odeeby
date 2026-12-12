package com.odeeby.app

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.odeeby.app.ui.components.sensitiveClip
import com.odeeby.app.ui.terminal.TerminalActions
import com.odeeby.app.ui.terminal.TerminalLine
import com.odeeby.app.ui.terminal.TerminalScreen
import com.odeeby.app.ui.terminal.TerminalState
import com.odeeby.app.ui.terminal.TerminalTranscript
import com.odeeby.app.ui.theme.OdeebyLightColors
import com.odeeby.app.ui.theme.OdeebyTheme
import com.odeeby.core.obd.CommandResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TerminalScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun send_has_one_labelled_action_and_clearing_a_pending_exchange_discards_the_reply() {
        val transcript = TerminalTranscript().apply { bind(1) }
        var sent: TerminalTranscript.Exchange? = null
        compose.setContent {
            val state by transcript.state.collectAsState()
            OdeebyTheme {
                TerminalScreen(state, TerminalActions({ sent = transcript.begin(1, it) }, transcript::clear))
            }
        }
        val send = compose.onNodeWithContentDescription("Send command")
        send.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).assertIsNotEnabled()
        compose.onNodeWithContentDescription("Terminal command").performTextInput("010C")
        send.assertIsEnabled().performClick()
        compose.onNodeWithText("> 010C").assertIsDisplayed()
        send.assertIsNotEnabled()
        compose.onNodeWithText("Copy transcript").assertIsNotEnabled()
        compose.onNodeWithText("Clear").performClick()
        compose.runOnIdle {
            assertEquals("010C", sent?.command)
            transcript.complete(requireNotNull(sent), CommandResult("010C", listOf("old"), 0, false, false))
        }
        compose.onNodeWithText("< old").assertDoesNotExist()
        compose.onNodeWithText("Copy transcript").assertIsNotEnabled()
    }

    @Test
    fun terminal_copy_starts_redacted_and_disconnect_closes_the_preview() {
        val transcript = TerminalTranscript().apply { bind(8) }
        val ticket = requireNotNull(transcript.begin(8, "0902"))
        transcript.complete(ticket, CommandResult("0902", listOf("Vehicle data"), 1, false, false))
        compose.setContent {
            val state by transcript.state.collectAsState()
            OdeebyTheme { TerminalScreen(state, TerminalActions({}, transcript::clear)) }
        }
        compose.onNodeWithText("Copy transcript").performClick()
        compose.onNodeWithText("Review transcript").assertIsDisplayed()
        val raw = compose.onNodeWithText("Include raw replies")
        raw.assertIsOff().performClick()
        raw.assertIsOn()
        compose.onNodeWithText("Raw replies can contain", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Copy transcript").performClick()
        raw.assertIsOff()
        compose.runOnIdle { transcript.bind(null) }
        compose.onNodeWithText("Review transcript").assertDoesNotExist()
        compose.onNodeWithText("Copy transcript").assertIsNotEnabled()
        compose.onNodeWithText("< Vehicle data").assertDoesNotExist()
    }

    @Test
    fun follows_the_actual_last_item_across_the_cap_and_can_pause() {
        fun line(id: Long) = TerminalLine(id, id, "Reply $id", TerminalLine.Kind.RECEIVED)
        val state = mutableStateOf(TerminalState(2, (1L..400L).map(::line)))
        compose.setContent {
            OdeebyTheme { TerminalScreen(state.value, TerminalActions({}, {})) }
        }
        compose.onNodeWithText("Reply 400").assertIsDisplayed()
        compose.runOnIdle { state.value = TerminalState(2, (2L..401L).map(::line)) }
        compose.onNodeWithText("Reply 401").assertIsDisplayed()
        compose.onNodeWithText("Pause scroll").performClick()
        compose.onNodeWithText("Follow latest").performClick()
        compose.onNodeWithText("Reply 401").assertIsDisplayed()
    }

    @Test
    fun sensitive_clip_flag_is_set_without_modifying_the_device_clipboard() {
        val clip = sensitiveClip("Example")
        assertEquals("Example", clip.getItemAt(0).text.toString())
        assertTrue(clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
    }

    @Test
    fun light_secondary_text_meets_normal_text_contrast() {
        val c = OdeebyLightColors
        val surfaces =
            listOf(c.background, c.surface, c.surfaceRaised, c.primaryContainer, c.okContainer, c.warnContainer, c.dangerContainer)
        for (surface in surfaces) {
            val ratio = (surface.luminance() + 0.05) / (c.faint.luminance() + 0.05)
            assertTrue("Contrast $ratio on $surface", ratio >= 4.5)
        }
    }
}
