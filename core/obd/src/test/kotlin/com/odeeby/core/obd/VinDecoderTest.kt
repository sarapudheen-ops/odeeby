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
        assertEquals(listOf(2003, 2033), info.modelYearCandidates)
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
    fun `the reference VIN with P and an X check digit is valid`() {
        // The worked example used with the published transliteration table.
        assertTrue(requireNotNull(VinDecoder.decode("1M8GDM9AXKP042788")).checkDigitValid)
        // Any change to it must break the check digit again.
        assertFalse(requireNotNull(VinDecoder.decode("1M8GDM9AXKP042789")).checkDigitValid)
        assertFalse(requireNotNull(VinDecoder.decode("1M8GDM9A1KP042788")).checkDigitValid)
    }

    @Test
    fun `R counts as nine in the check digit`() {
        // All zero except the letter at position 1 (weight 8): 9 * 8 = 72, 72 mod 11 = 6.
        assertTrue(requireNotNull(VinDecoder.decode("R0000000600000000")).checkDigitValid)
    }

    @Test
    fun `a check digit is only required where the region uses one`() {
        assertTrue(requireNotNull(VinDecoder.decode("1HGCM82633A004352")).checkDigitRequired)
        assertTrue("7F to 70 is the United States", requireNotNull(VinDecoder.decode("7SAYGDEE0PF000001")).checkDigitRequired)
        assertFalse("7A to 7E is New Zealand", requireNotNull(VinDecoder.decode("7A8YGDEE0PF000001")).checkDigitRequired)
        assertFalse(requireNotNull(VinDecoder.decode("WVWZZZ1JZXW000001")).checkDigitRequired)
        assertFalse(requireNotNull(VinDecoder.decode("JTDBR32E720123456")).checkDigitRequired)
    }

    @Test
    fun `country comes from the first two characters`() {
        fun country(wmi: String) = requireNotNull(VinDecoder.decode(wmi + "ZZZ1JZXW000001")).country
        assertEquals("Spain", country("VSS"))
        assertEquals("France", country("VF1"))
        assertEquals("Austria", country("VBK"))
        assertEquals("Thailand", country("MR0"))
        assertEquals("India", country("MA1"))
        assertEquals("Hungary", country("TRU"))
        assertEquals("Czech Republic", country("TMB"))
        assertEquals("United States", country("7FA"))
        assertNull(country("NAA"))
    }

    @Test
    fun `makes that were wrong or missing are right`() {
        fun make(wmi: String) = requireNotNull(VinDecoder.decode(wmi + "ZZZ1JZXW000001")).manufacturer
        assertEquals("Pontiac", make("1G2"))
        assertEquals("Oldsmobile", make("1G3"))
        assertEquals("Cadillac", make("1G6"))
        assertEquals("GMC", make("1GT"))
        assertEquals("Porsche", make("WP0"))
        assertEquals("Audi", make("WAU"))
        assertEquals("SEAT", make("VSS"))
        assertNull(make("WUP"))
    }

    @Test
    fun `letters outside the VIN alphabet are refused, not crashed on`() {
        assertNull(VinDecoder.decode("1HGCM82633A00435\u00C9"))
        assertNull(VinDecoder.decode("1HGCM82633A00435\u0663"))
    }

    @Test
    fun `rejects malformed VINs and unknown manufacturers without guessing`() {
        assertNull(VinDecoder.decode("1HGCM82633A00435"))
        assertNull(VinDecoder.decode("1HGCM82633A00435I"))
        assertNull(VinDecoder.decode("1HGCM82633A00435O"))
        assertNull(VinDecoder.decode("1HGCM82633A00435Q"))

        val unknown = requireNotNull(VinDecoder.decode("0000001JZXW000001"))
        assertNull(unknown.manufacturer)
        assertNull(unknown.country)
    }
}
