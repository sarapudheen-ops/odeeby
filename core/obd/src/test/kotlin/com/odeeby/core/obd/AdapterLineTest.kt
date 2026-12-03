package com.odeeby.core.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AdapterLineTest {

    private fun hex(line: String) = AdapterLine.payload(line)?.let(Hex::encode)

    @Test
    fun `strips an 11-bit CAN header`() {
        assertEquals("410C1AF8", hex("7E8 41 0C 1A F8"))
        assertEquals("410C1AF8", hex("7E8410C1AF8"))
    }

    @Test
    fun `strips a 29-bit CAN header`() {
        assertEquals("410C1AF8", hex("18DAF110 41 0C 1A F8"))
    }

    @Test
    fun `reads a headerless payload unchanged`() {
        assertEquals("410C1AF8", hex("41 0C 1A F8"))
    }

    @Test
    fun `rejects non-hex status lines`() {
        assertNull(hex("NO DATA"))
        assertNull(hex("?"))
        assertNull(hex("SEARCHING..."))
        assertNull(hex(""))
    }

    @Test
    fun `keeps odd-length legacy frames readable`() {
        // A K-line answer with no CAN header but an odd digit count is not a
        // CAN frame; it must not be silently chopped into something else.
        assertNull(hex("48 6B 10 41 0C"))
    }
}
