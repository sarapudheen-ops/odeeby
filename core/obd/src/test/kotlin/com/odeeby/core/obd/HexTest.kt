package com.odeeby.core.obd

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HexTest {

    @Test
    fun `encode and decode round trip`() {
        val bytes = byteArrayOf(0x00, 0x7F, 0x80.toByte(), 0xFF.toByte(), 0x12)
        assertEquals("007F80FF12", Hex.encode(bytes))
        assertArrayEquals(bytes, Hex.decode("007F80FF12"))
    }

    @Test
    fun `decode tolerates separators and case`() {
        assertArrayEquals(byteArrayOf(0x12, 0x34, 0xAB.toByte()), Hex.decode("12:34:ab"))
        assertArrayEquals(byteArrayOf(0xDE.toByte(), 0xAD.toByte()), Hex.decode("de-ad"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `decode rejects odd length`() {
        Hex.decode("123")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `decode rejects non hex`() {
        Hex.decode("12G4")
    }

    @Test
    fun `parseId handles 11 and 29 bit ids`() {
        assertEquals(0x7DF, Hex.parseId("7DF"))
        assertEquals(0x18DB33F1.toInt(), Hex.parseId("18DB33F1"))
    }

    @Test
    fun `printable ascii detection`() {
        assertTrue(Hex.isPrintableAscii("NO DATA"))
        assertFalse(Hex.isPrintableAscii(""))
        assertFalse(Hex.isPrintableAscii("é"))
    }
}
