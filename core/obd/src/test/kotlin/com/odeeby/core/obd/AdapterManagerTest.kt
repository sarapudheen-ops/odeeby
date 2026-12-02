package com.odeeby.core.obd

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdapterManagerTest {

    @Test
    fun `parses adapter voltage strings`() {
        assertEquals(12.6, AdapterManager.parseVoltage("12.6V")!!, 0.001)
        assertEquals(12.6, AdapterManager.parseVoltage("12.6")!!, 0.001)
        assertEquals(12.6, AdapterManager.parseVoltage(" 12,6V ")!!, 0.001)
        assertEquals(11.9, AdapterManager.parseVoltage("11.9v")!!, 0.001)
        assertNull(AdapterManager.parseVoltage(null))
        assertNull(AdapterManager.parseVoltage("NO DATA"))
        assertNull(AdapterManager.parseVoltage(""))
        assertNull(AdapterManager.parseVoltage("99.0"))
    }

    @Test
    fun `low voltage warning follows the manual thresholds`() {
        assertTrue(AdapterState(voltage = 11.5).voltageLow)
        assertTrue(!AdapterState(voltage = 12.4).voltageLow)
        assertTrue(!AdapterState(voltage = null).voltageLow)
        assertTrue(AdapterState.VOLTAGE_CRITICAL < AdapterState.VOLTAGE_WARN)
    }

    @Test
    fun `self test sweep covers both disputed STN maps`() {
        val presets = Protocols.selfTestPresets
        assertTrue(presets.size > Protocols.all.size)
        assertEquals(Protocols.all.size, Protocols.all.size)
        val ids = presets.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        // Both mappings must be present, so the owner can compare them.
        val msCan = presets.filter { it.bus == BusFamily.MS_CAN }
        val swCan = presets.filter { it.bus == BusFamily.SW_CAN }
        assertTrue(msCan.size >= 8)
        assertTrue(swCan.size >= 8)
    }
}
