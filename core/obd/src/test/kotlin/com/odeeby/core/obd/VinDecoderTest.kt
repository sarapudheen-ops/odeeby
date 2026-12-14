package com.odeeby.core.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VinDecoderTest {
    @Test
    fun `decodes a valid VIN entirely offline`() {
        val info = requireNotNull(VinDecoder.decode("1HGCM82633A004352"))
        assertEquals("1HG", info.wmi)
        assertEquals("United States", info.country)
        assertEquals("Honda", info.manufacturer)
        assertEquals(listOf(1980, 2010), info.modelYearCandidates)
        assertTrue(info.checkDigitValid)
    }

    @Test
    fun `the Volkswagen capture exposes its WMI and invalid check digit honestly`() {
        val info = requireNotNull(VinDecoder.decode("WVWZZZ1JZXW000001"))
        assertEquals("Germany", info.country)
        assertEquals("Volkswagen", info.manufacturer)
        assertEquals(listOf(1999, 2029), info.modelYearCandidates)
        assertFalse(info.checkDigitValid)
    }

    @Test
    fun `the documented invalid check digit is not silently accepted`() {
        val info = requireNotNull(VinDecoder.decode("1M8GDM9AXKP042788"))
        assertFalse(info.checkDigitValid)
    }

    @Test
    fun `rejects malformed VINs and unknown manufacturers without guessing`() {
        assertNull(VinDecoder.decode("1HGCM82633A00435"))
        assertNull(VinDecoder.decode("1HGCM82633A00435I"))
        assertNull(VinDecoder.decode("1HGCM82633A00435O"))
        assertNull(VinDecoder.decode("1HGCM82633A00435Q"))

        val unknown = requireNotNull(VinDecoder.decode("ZZZZZZ1JZXW000001"))
        assertNull(unknown.manufacturer)
        assertNull(unknown.country)
    }
}
