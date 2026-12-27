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

    @Test
    fun `presets that send raw frames are known`() {
        val raw = (Protocols.all).filter { it.rawFrames }.map { it.id }.toSet()
        assertEquals(setOf("elm-b", "elm-c", "stn-31", "stn-32", "stn-51", "stn-52", "stn-61", "stn-62"), raw)
        assertEquals(true, Protocols.selectsRawFrames("stp 31"))
        assertEquals(false, Protocols.selectsRawFrames("STP33"))
        assertEquals(false, Protocols.selectsRawFrames("ATSPA6"))
        assertEquals("nobody documented it, so it counts as raw", true, Protocols.selectsRawFrames("STP99"))
        assertEquals(null, Protocols.selectsRawFrames("STPRS"))
        assertEquals(null, Protocols.selectsRawFrames("0100"))
    }

    @Test
    fun `the 250k ISO-TP and J1939 presets follow the vendor table`() {
        assertEquals(BusFamily.CAN_11BIT, Protocols.byId("stn-35")?.bus)
        assertEquals(BusFamily.CAN_29BIT, Protocols.byId("stn-36")?.bus)
        assertEquals(BusFamily.J1939, Protocols.byId("stn-41")?.bus)
        assertEquals(BusFamily.J1939, Protocols.byId("stn-42")?.bus)
    }
}
