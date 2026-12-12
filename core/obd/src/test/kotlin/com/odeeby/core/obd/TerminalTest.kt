package com.odeeby.core.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalTest {

    private val terminal = Terminal()

    /** A fresh terminal, for tests that assert on history. */
    private fun freshTerminal() = Terminal()

    @Test
    fun `allows read-only adapter commands`() {
        assertNull(terminal.review("ATRV").refusal)
        assertNull(terminal.review("ATDPN").refusal)
        assertNull(terminal.review("AT@1").refusal)
        assertNull(terminal.review("STPRS").refusal)
        assertNull(terminal.review("VTVERS").refusal)
    }

    @Test
    fun `allows read-only diagnostic payloads`() {
        listOf("0100", "010C", "03", "0902", "22F190", "19 02 FF", "2101").forEach {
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

    // Section 4.6: the session-control and vendor commands that can persist.
    @Test
    fun `refuses a programming session and stops on a routine`() {
        listOf("1002", "32 01", "3201").forEach {
            assertNotNull("$it must be refused", terminal.review(it).refusal)
        }
        listOf("10", "1001", "1003", "3E00", "ATSH7E0", "ATSP0", "STP31", "ATRV1", "010C00", "0100\r04", "22" + "11".repeat(20)).forEach {
            assertNotNull("$it must be refused", terminal.review(it).refusal)
        }
    }

    @Test
    fun `refuses buffer dumps and baud changes`() {
        listOf("ATBD", "ATBD96", "STPBR500", "STPBRR").forEach {
            assertNotNull("$it must be refused", terminal.review(it).refusal)
        }
    }

    @Test
    fun `allows no adapter command that changes the bus or the car`() {
        // Every entry that used to sit in the allow list only for symmetry.
        listOf("ATIB10", "ATWM", "ATKW0", "ATSW00", "VTIMSP", "VTIIAP", "VTISOSI", "VTP291").forEach {
            assertNotNull("$it must be refused", terminal.review(it).refusal)
        }
    }

    @Test
    fun `refuses flow-control frames from the terminal`() {
        // The whole point: a read-only terminal cannot put authored bytes on
        // the CAN bus. ATFCSD alone is enough to send an arbitrary payload in a
        // flow-control frame once a multi-frame exchange is running.
        listOf("ATFCSD000000", "ATFCSH7E0", "ATFCSM2").forEach {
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
        val isolated = freshTerminal()
        isolated.review("ATRV")
        isolated.review("ATZ")
        isolated.review("0100")
        assertEquals(listOf("ATRV", "0100"), isolated.historySnapshot())
        isolated.clearHistory()
        assertTrue(isolated.historySnapshot().isEmpty())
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
