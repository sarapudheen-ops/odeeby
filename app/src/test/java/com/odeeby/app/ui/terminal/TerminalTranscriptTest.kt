package com.odeeby.app.ui.terminal

import com.odeeby.core.obd.CommandResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalTranscriptTest {
    private val transcript = TerminalTranscript().apply { bind(1) }
    private val state get() = transcript.state.value

    private fun start(command: String = "010C") = requireNotNull(transcript.begin(1, command))

    private fun answer(text: String, command: String = "010C") =
        CommandResult(command, listOf(text), 1, timedOut = false, cancelled = false)

    @Test
    fun `clear fences late replies even when the command is resubmitted`() {
        val first = start()
        transcript.clear()
        assertFalse(state.canCopy)
        val second = start()
        transcript.complete(first, answer("old"))
        assertTrue(state.waiting)
        transcript.complete(second, answer("new"))
        assertFalse(state.waiting)
        assertTrue(state.lines.all { it.exchange == second.id })
        assertEquals("< new", state.lines.last().text)
    }

    @Test
    fun `disconnect removes evidence and prevents dispatch to a different session`() {
        val previous = start()
        transcript.bind(null)
        transcript.complete(previous, answer("private"))
        assertNull(transcript.begin(1, "010C"))
        assertEquals("", state.export(true))
        transcript.bind(2)
        assertNull(transcript.begin(1, "010C"))
        assertTrue(state.lines.isEmpty())
        assertFalse(state.canCopy)
    }

    @Test
    fun `rapid sends cannot interleave and no replies leak into the command summary`() {
        val ticket = start("09 02")
        assertNull(transcript.begin(1, "010C"))
        assertFalse(state.canCopy)
        transcript.complete(ticket, answer("7E8 10 14 49 02 01", "0902"))
        transcript.bind(1)
        assertTrue(state.canCopy)
        assertEquals("> 09 02", state.export(false))
        assertTrue(state.export(true).endsWith("< 7E8 10 14 49 02 01"))
    }

    @Test
    fun `a refusal has no ticket and a mismatched command cannot add an answer`() {
        assertNull(transcript.begin(1, "04"))
        assertEquals(TerminalLine.Kind.REFUSED, state.lines.single().kind)
        val ticket = start()
        transcript.complete(ticket, answer("wrong", "0902"))
        assertFalse(state.export(true).contains("wrong"))
        assertFalse(state.waiting)
    }

    @Test
    fun `tail keys keep changing at capacity and retained replies stay grouped`() {
        repeat(400) { transcript.begin(1, "04") }
        val atCap = state.lines.last().id
        transcript.begin(1, "04")
        assertEquals(400, state.lines.size)
        assertTrue(state.lines.last().id > atCap)
        repeat(160) { transcript.complete(start(), answer("reply $it")) }
        assertTrue(state.lines.size in 398..400)
        assertEquals(TerminalLine.Kind.SENT, state.lines.first().kind)
        assertEquals("< reply 159", state.lines.last().text)
        assertEquals(state.lines.size, state.lines.map { it.id }.distinct().size)
    }

    @Test
    fun `oversized replies are visibly bounded and still retain their request`() {
        val ticket = start()
        transcript.complete(ticket, answer("answer").copy(lines = List(900) { "answer" }))
        assertEquals(400, state.lines.size)
        assertEquals("> 010C", state.lines.first().text)
        assertTrue(state.lines.last().text.contains("truncated"))
        assertEquals("> 010C", state.export(false))
    }
}
