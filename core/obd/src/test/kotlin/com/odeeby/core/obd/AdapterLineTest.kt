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
    fun `strips a J1850 or ISO 9141 header`() {
        assertEquals("410C", hex("48 6B 10 41 0C"))
        assertEquals("410C", hex("48 6B 11 41 0C"))
    }

    @Test
    fun `rejects a line that is not hex`() {
        assertNull(hex("BUS INIT: ...ERROR"))
    }
}
