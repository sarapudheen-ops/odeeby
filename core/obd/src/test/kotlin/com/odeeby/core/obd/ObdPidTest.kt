package com.odeeby.core.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObdPidTest {

    @Test
    fun `decode RPM`() {
        val v = ObdPids.decode(0x0C, byteArrayOf(0x1A, 0xF8.toByte()))!!
        assertEquals(1726.0, v.value!!, 0.001)
        assertEquals("rpm", v.unit)
        assertEquals("1726 rpm", v.formatted)
    }

    @Test
    fun `decode speed`() {
        val v = ObdPids.decode(0x0D, byteArrayOf(0x32))!!
        assertEquals(50.0, v.value!!, 0.001)
        assertEquals("50 km/h", v.formatted)
    }

    @Test
    fun `decode coolant temperature`() {
        val v = ObdPids.decode(0x05, byteArrayOf(0x7B))!!
        assertEquals(83.0, v.value!!, 0.001)
        assertEquals("83 °C", v.formatted)
    }

    @Test
    fun `decode engine load`() {
        val v = ObdPids.decode(0x04, byteArrayOf(0x80.toByte()))!!
        assertEquals(50.196, v.value!!, 0.01)
    }

    @Test
    fun `decode fuel trim`() {
        val v = ObdPids.decode(0x06, byteArrayOf(0x80.toByte()))!!
        assertEquals(0.0, v.value!!, 0.001)
    }

    @Test
    fun `decode MAF`() {
        val v = ObdPids.decode(0x10, byteArrayOf(0x01, 0x00))!!
        assertEquals(2.56, v.value!!, 0.001)
    }

    @Test
    fun `unknown PID returns null and is shown raw elsewhere`() {
        assertNull(ObdPids.decode(0x7F, byteArrayOf(0x12, 0x34)))
    }

    @Test
    fun `parse response validates mode`() {
        assertEquals(0x0C, ObdPids.parseResponse(byteArrayOf(0x41, 0x0C, 0x1A, 0xF8.toByte()))!!.pid)
        assertEquals(0x0C, ObdPids.parseResponse(byteArrayOf(0x42, 0x0C, 0x1A, 0xF8.toByte()))!!.pid)
        assertNull(ObdPids.parseResponse(byteArrayOf(0x7F, 0x01, 0x12)))
    }

    @Test
    fun `mode 02 freeze frame response parses`() {
        val v = ObdPids.parseResponse(byteArrayOf(0x42, 0x02, 0x01, 0x33))!!
        assertEquals(0x02, v.pid)
        assertEquals("Freeze DTC", v.name)
    }

    @Test
    fun `decode DTC codes`() {
        assertEquals("P0301", ObdPids.decodeDtc(0x03, 0x01))
        assertEquals("U0100", ObdPids.decodeDtc(0xC1, 0x00))
        assertEquals("C0035", ObdPids.decodeDtc(0x40, 0x35))
        assertEquals("B1234", ObdPids.decodeDtc(0x92, 0x34))
    }

    @Test
    fun `supported pid bitmask expansion`() {
        // 0xBE1FA813 advertises 01-20 PIDs: 01,03,04,05,06,07,0C,0D,0E,0F,10,11,13,15,1C,1F,20
        val pids = ObdPids.supportedPids(0, 0xBE1FA813.toInt())
        assertTrue(pids.contains(0x01))
        assertTrue(pids.contains(0x0C))
        assertTrue(pids.contains(0x20))
        assertTrue(!pids.contains(0x02))
    }

    @Test
    fun `raw value preserved for unknown units`() {
        val raw = byteArrayOf(0x12, 0x34, 0x56, 0x78)
        val v = ObdPids.decode(0x01, raw)!!
        assertNull(v.value)
        assertEquals(Hex.encode(raw), v.formatted)
    }

    @Test
    fun `decode O2 sensor voltage and trim`() {
        val a = ObdPids.decode(0x14, byteArrayOf(0x80.toByte(), 0x80.toByte()))!!
        assertEquals(0.64, a.value!!, 0.001)
        assertEquals("V", a.unit)
        assertEquals("0.64 V · trim 0.0 %", a.formatted)
        val b = ObdPids.decode(0x14, byteArrayOf(0x64, 0x00))!!
        assertEquals(0.50, b.value!!, 0.001)
        assertEquals("0.50 V · trim -100.0 %", b.formatted)
    }

    @Test
    fun `decode O2 lambda and voltage`() {
        val v = ObdPids.decode(0x24, byteArrayOf(0x80.toByte(), 0x00, 0x20, 0x00))!!
        assertEquals(1.000, v.value!!, 0.001)
        assertEquals("ratio", v.unit)
        assertEquals("λ 1.000 · 1.000 V", v.formatted)
    }

    @Test
    fun `decode wide-band O2 sensor current`() {
        // 0x34-0x3B carry lambda in AB and a current in CD. The old code read
        // only AB, so the current - the one thing this family adds over
        // 0x24-0x2B - was silently dropped. (256C+D)/256 - 128 mA.
        val neutral = ObdPids.decode(0x34, byteArrayOf(0x80.toByte(), 0x00, 0x80.toByte(), 0x00))!!
        assertEquals(1.000, neutral.value!!, 0.001)
        assertEquals("ratio", neutral.unit)
        assertEquals("λ 1.000 · 0.00 mA", neutral.formatted)

        // 0x0100 / 256 - 128 = 1 - 128 = -127 mA.
        val lean = ObdPids.decode(0x34, byteArrayOf(0x80.toByte(), 0x00, 0x01, 0x00))!!
        assertEquals("λ 1.000 · -127.00 mA", lean.formatted)

        // 0xFF00 / 256 - 128 = 255 - 128 = 127 mA.
        val rich = ObdPids.decode(0x3B, byteArrayOf(0x80.toByte(), 0x00, 0xFF.toByte(), 0x00))!!
        assertEquals("λ 1.000 · 127.00 mA", rich.formatted)

        // Lambda itself still decodes to the same value as before the fix.
        val rich2 = ObdPids.decode(0x34, byteArrayOf(0xC0.toByte(), 0x00, 0x80.toByte(), 0x00))!!
        assertEquals(1.5, rich2.value!!, 0.001)
        assertEquals("λ 1.500 · 0.00 mA", rich2.formatted)
    }

    @Test
    fun `decode EGR error with the 128 offset`() {
        assertEquals(99.22, ObdPids.decode(0x2D, byteArrayOf(0xFF.toByte()))!!.value!!, 0.01)
        assertEquals(-100.0, ObdPids.decode(0x2D, byteArrayOf(0x00))!!.value!!, 0.01)
        val mid = ObdPids.decode(0x2D, byteArrayOf(0x80.toByte()))!!
        assertEquals(0.0, mid.value!!, 0.01)
        assertEquals("0.00 %", mid.formatted)
    }

    @Test
    fun `decode evap vapour pressure 2 with the 32767 offset`() {
        val high = ObdPids.decode(0x54, byteArrayOf(0x80.toByte(), 0x00))!!
        assertEquals(1.0, high.value!!, 0.001)
        assertEquals("Pa", high.unit)
        assertEquals("1 Pa", high.formatted)
        val zero = ObdPids.decode(0x54, byteArrayOf(0x7F, 0xFF.toByte()))!!
        assertEquals(0.0, zero.value!!, 0.001)
        assertEquals("0 Pa", zero.formatted)
    }

    @Test
    fun `decode both secondary O2 trims`() {
        val v = ObdPids.decode(0x55, byteArrayOf(0x80.toByte(), 0x00))!!
        assertEquals(0.0, v.value!!, 0.001)
        assertEquals("0.0 % · -100.0 %", v.formatted)
    }

    @Test
    fun `coded values read as text`() {
        assertEquals("Closed loop", ObdPids.decode(0x03, byteArrayOf(2, 0))!!.formatted)
        assertEquals(
            "Closed loop · system 2: Open loop, system fault",
            ObdPids.decode(0x03, byteArrayOf(2, 8))!!.formatted,
        )
        assertEquals("EOBD (Europe)", ObdPids.decode(0x1C, byteArrayOf(6))!!.formatted)
        assertEquals("Diesel", ObdPids.decode(0x51, byteArrayOf(4))!!.formatted)
        assertEquals("an unlisted number is not guessed at", "Code 2A", ObdPids.decode(0x1C, byteArrayOf(0x2A))!!.formatted)
        assertEquals("too short to decode", "02", ObdPids.decode(0x03, byteArrayOf(2))!!.formatted)
    }
}
