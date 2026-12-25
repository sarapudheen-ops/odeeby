package com.odeeby.core.obd

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfTestProbeTest {
    private val link = object : AdapterLink {
        override val isConnected = true
        override val connectionState: Flow<LinkState> = MutableStateFlow(LinkState.CONNECTED)
        override suspend fun write(bytes: ByteArray) = Unit
        override fun incoming(): Flow<ByteArray> = emptyFlow()
        override suspend fun close() = Unit
    }
    private val selfTest = AdapterSelfTest(AdapterSession(link, CoroutineScope(Dispatchers.Unconfined)))

    private fun response(vararg lines: String) = CommandResult("0100", lines.toList(), 0, false, false)

    @Test
    fun `status errors arbitrary text echoes and incomplete frames are not diagnostic answers`() {
        val lines = listOf(
            "OK", "?", "CAN ERROR", "UNABLE TO CONNECT", "NO DATA", "SEARCHING...", "BUS BUSY", "STOPPED",
            "BUFFER FULL", "BUS INIT: ...ERROR", "arbitrary adapter text", "0100", "7E8 10 14 62 F1 90 57 56 57",
        )
        lines.forEach { line ->
            assertFalse(line, selfTest.probeAnswered(response(line), BusFamily.CAN_11BIT, "0100"))
        }
        assertTrue(selfTest.probeAnswered(response("SEARCHING...", "7E8 06 41 00 BE 3F A8 13"), BusFamily.CAN_11BIT, "0100"))
        assertFalse(selfTest.probeAnswered(response("7E8 06 41 00 BE 3F A8 13").copy(timedOut = true), BusFamily.CAN_11BIT, "0100"))
    }

    @Test
    fun `J1939 probe requires an actual DM1 frame`() {
        assertTrue(selfTest.probeAnswered(response("18FECA00 00 00 FF FF FF FF FF FF"), BusFamily.J1939, "CAFE00"))
        assertFalse(selfTest.probeAnswered(response("CAFE00"), BusFamily.J1939, "CAFE00"))
        assertFalse(selfTest.probeAnswered(response("18FECB00 00 00 FF FF FF FF FF FF"), BusFamily.J1939, "CAFE00"))
    }

    @Test
    fun `DM1 is recognised in both header formats and when announced`() {
        fun answered(line: String) = selfTest.probeAnswered(response(line), BusFamily.J1939, "CAFE00")
        // ATJHF1, the default: priority, PGN, source address.
        assertTrue(answered("6 0FECA 00 00 00 FF FF FF FF FF FF"))
        assertFalse(answered("6 0FECB 00 00 00 FF FF FF FF FF FF"))
        // More than one code: the broadcast announcement names the PGN.
        assertTrue(answered("18ECFF00 20 0E 00 02 FF CA FE 00"))
        assertFalse(answered("18ECFF00 20 0E 00 02 FF CB FE 00"))
    }
}
