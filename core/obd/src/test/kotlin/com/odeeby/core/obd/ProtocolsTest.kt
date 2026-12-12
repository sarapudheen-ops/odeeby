package com.odeeby.core.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolsTest {

    @Test
    fun `all ELM presets are present`() {
        val presets = Protocols.elmPresets.map { it.preset }
        assertEquals(listOf("0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "A", "B", "C"), presets)
    }

    @Test
    fun `official STN mapping says 51-54 MS-CAN and 61-64 SW-CAN`() {
        assertTrue(Protocols.stnMsCanPresetsOfficial.all { it.preset.toInt() in 51..54 && it.bus == BusFamily.MS_CAN })
        assertTrue(Protocols.stnSwCanPresetsOfficial.all { it.preset.toInt() in 61..64 && it.bus == BusFamily.SW_CAN })
    }

    @Test
    fun `swapped mapping is shipped as unverified data`() {
        assertTrue(Protocols.stnMsCanPresetsSwapped.all { it.preset.toInt() in 61..64 && !it.sourceDocumented })
        assertTrue(Protocols.stnSwCanPresetsSwapped.all { it.preset.toInt() in 51..54 && !it.sourceDocumented })
    }

    @Test
    fun `alternative labels do not claim the official pinout or the wrong bitrate`() {
        val alternatives = Protocols.stnMsCanPresetsSwapped + Protocols.stnSwCanPresetsSwapped
        for (entry in alternatives) {
            val rate = if (entry.bus == BusFamily.MS_CAN) "125" else "33.3"
            assertTrue(entry.displayName, "/$rate" in entry.displayName)
            assertTrue(entry.description, "$rate kbit/s" in entry.description)
            assertFalse("official" in entry.displayName)
            assertTrue(Protocols.all.any { it.preset == entry.preset && it.bus != entry.bus })
        }
    }

    @Test
    fun `select command uses the right command family`() {
        assertEquals("ATSP6", Protocols.selectCommand(Protocols.elmPresets.first { it.preset == "6" }))
        assertEquals("STP51", Protocols.selectCommand(Protocols.stnMsCanPresetsOfficial.first()))
        assertEquals("VTP291", Protocols.selectCommand(Protocols.vtPresets.first()))
    }

    @Test
    fun `every protocol id is unique`() {
        val ids = Protocols.all.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        ids.forEach { assertNotNull(Protocols.byId(it)) }
    }

    @Test
    fun `KWP1281 preset is marked undocumented`() {
        val p = Protocols.vtPresets.single()
        assertEquals("291", p.preset)
        assertFalse(p.sourceDocumented)
    }
}
