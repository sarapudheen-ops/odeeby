package com.odeeby.core.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UnitAndScalingTest {

    @Test
    fun `unsigned scaling keeps the maximum raw value positive`() {
        val scaling = requireNotNull(UnitAndScaling.of(0x0C))
        assertEquals(655.35, scaling.apply(0xFFFF), 0.000001)
        assertEquals("655.35 V", scaling.format(0xFFFF))
    }

    @Test
    fun `signed scaling decodes two's complement values`() {
        val scaling = requireNotNull(UnitAndScaling.of(0x8C))
        assertEquals(-0.01, scaling.apply(0xFFFF), 0.000001)
        assertEquals("-0.01 V", scaling.format(0xFFFF))
    }

    @Test
    fun `temperature scaling handles signed values and offsets`() {
        assertEquals(-10.0, requireNotNull(UnitAndScaling.of(0x96)).apply(0xFF9C), 0.000001)
        assertEquals("-40.0 °C", requireNotNull(UnitAndScaling.of(0x16)).format(0))
    }

    @Test
    fun `fractional scaling and display precision follow the identifier`() {
        val scaling = requireNotNull(UnitAndScaling.of(0x07))
        assertEquals(0.25, scaling.apply(1), 0.000001)
        assertEquals("0.25 rpm", scaling.format(1))
        assertEquals("-327.68 %", requireNotNull(UnitAndScaling.of(0x39)).format(0))
    }

    @Test
    fun `any-bit identifiers produce booleans`() {
        val scaling = requireNotNull(UnitAndScaling.of(0x2E))
        assertEquals("false", scaling.format(0))
        assertEquals("true", scaling.format(1))
        assertEquals("true", scaling.format(0x8000))
    }

    @Test
    fun `reserved and unknown identifiers stay raw`() {
        assertNull(UnitAndScaling.of(0x00))
        assertNull(UnitAndScaling.of(0x42))
        assertNull(UnitAndScaling.of(0x80))
        assertNull(UnitAndScaling.of(0xFF))
    }
}
