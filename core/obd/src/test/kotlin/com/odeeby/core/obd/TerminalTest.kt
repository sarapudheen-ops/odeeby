package com.odeeby.core.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalTest {

    private val terminal = Terminal()

    @Test
    fun `allows read-only adapter commands`() {
        assertNull(terminal.review("ATRV").refusal)
        assertNull(terminal.review("ATDPN").refusal)
        assertNull(terminal.review("ATSH7E0").refusal)
        assertNull(terminal.review("STPRS").refusal)
        assertNull(terminal.review("VTVERS").refusal)
    }

    @Test
    fun `allows read-only diagnostic payloads`() {
        listOf("0100", "010C", "03", "0902", "22F190", "19 02 FF", "3E00", "2101").forEach {
            assertNull("$it should be allowed", terminal.review(it).refusal)
        }
    }

    @Test
    fun `refuses every state-changing service`() {
        listOf("04", "08", "14FFFFFF", "1101", "2701", "2800", "2EF19001", "3101FF00", "8501", "3B01").forEach {
            assertNotNull("$it must be refused", terminal.review(it).refusal)
        }
    }

    @Test
    fun `refuses adapter-altering commands`() {
        listOf("ATZ", "ATBR1", "STSL", "VTFACT", "VTBOOT", "ATPP2E01").forEach {
            assertNotNull("$it must be refused", terminal.review(it).refusal)
        }
    }

    @Test
    fun `refuses unknown commands and junk`() {
        assertNotNull(terminal.review("HELLO").refusal)
        assertNotNull(terminal.review("ZZZ").refusal)
        assertNotNull(terminal.review("").refusal)
        assertNotNull(terminal.review("2E").refusal)
    }

    @Test
    fun `unknown adapter command is refused by the blocklist`() {
        // The blocklist, not the terminal, decides which AT/ST/VT lines exist.
        assertTrue(CommandBlocklist.isBlocked("ATZZZ"))
        assertTrue(CommandBlocklist.isBlocked("STZZZ"))
    }

    @Test
    fun `history only records accepted commands`() {
        terminal.review("ATRV")
        terminal.review("ATZ")
        terminal.review("0100")
        assertEquals(listOf("ATRV", "0100"), terminal.historySnapshot())
        terminal.clearHistory()
        assertTrue(terminal.historySnapshot().isEmpty())
    }

    @Test
    fun `hex payload detection`() {
        assertTrue(terminal.isHexPayload("0100"))
        assertTrue(terminal.isHexPayload("01 00"))
        assertFalse(terminal.isHexPayload("ATRV"))
        assertFalse(terminal.isHexPayload("010"))
        assertFalse(terminal.isHexPayload("ZZ"))
    }

    @Test
    fun `read-only service check`() {
        assertTrue(CommandBlocklist.isReadOnlyService("01"))
        assertTrue(CommandBlocklist.isReadOnlyService("22"))
        assertFalse(CommandBlocklist.isReadOnlyService("04"))
        assertFalse(CommandBlocklist.isReadOnlyService("2E"))
        assertFalse(CommandBlocklist.isReadOnlyService("ZZ"))
    }
}
