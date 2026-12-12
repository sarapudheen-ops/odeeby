package com.odeeby.core.obd

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FramingIntegrityTest {
    @Test
    fun `a rejected CAN line cannot also supply a value`() {
        for (line in listOf("41 05 82", "7E8 0A 46 01 01 09 00 64 00 50 00 C8")) {
            val response = ResponseAssembler.assemble(listOf(line), BusFamily.CAN_11BIT)
            assertTrue(response.answers.isEmpty())
            assertTrue(response.rejected.isNotEmpty())
        }
    }

    @Test
    fun `an interrupted first frame remains visible even if a complete answer follows`() {
        val response = ResponseAssembler.assemble(listOf("7E8 10 0A 43 04 01 43 01 96", "7E8 02 43 00"), BusFamily.CAN_11BIT)
        assertEquals(1, response.answers.size)
        assertEquals("7E8", response.rejected.single().ecuId)
    }

    @Test
    fun `a KWP length mismatch is rejected even with a valid check byte`() {
        val response = ResponseAssembler.assemble(listOf("87 F1 10 41 0C 5F 40 74"), BusFamily.KWP2000)
        assertTrue(response.answers.isEmpty())
        assertTrue(response.rejected.single().reason.orEmpty().contains("length"))
    }

    @Test
    fun `classic ISO-TP extended addresses consume one byte on every frame`() {
        assertTrue(runCatching { IsoTpCodec.singleFrame(ByteArray(7), 0x55) }.isFailure)
        assertEquals(8, IsoTpCodec.singleFrame(ByteArray(6), 0x55).size)
        for (length in listOf(7, 14, 211)) {
            val data = ByteArray(length) { it.toByte() }
            val frames = listOf(IsoTpCodec.firstFrame(data, 0x55)) + IsoTpCodec.consecutiveFrames(data, 0x55)
            assertTrue(frames.all { it.size <= 8 })
            val assembler = IsoTpReassembler(extendedAddressing = true)
            val results = frames.map { assembler.accept(requireNotNull(IsoTpCodec.parse(it, extendedAddressing = true))) }
            assertArrayEquals(data, (results.last() as ReassemblyResult.Complete).payload)
        }
    }

    @Test
    fun `mode 02 PID decoder does not include the frame byte in the formula`() {
        assertEquals(2000.0, ObdPids.parseResponse(Hex.decode("420C001F40"))?.value)
        assertNull(ObdPids.parseResponse(Hex.decode("420C00")))
    }

    @Test
    fun `a different extended address cannot finish another message`() {
        val assembler = IsoTpReassembler(extendedAddressing = true)
        val payload = ByteArray(11)
        val first = IsoTpCodec.firstFrame(payload, 0x55)
        val other = IsoTpCodec.consecutiveFrames(payload, 0x56).single()
        assembler.accept(requireNotNull(IsoTpCodec.parse(first, extendedAddressing = true)))
        val result = assembler.accept(requireNotNull(IsoTpCodec.parse(other, extendedAddressing = true)))
        assertTrue(result is ReassemblyResult.Failed)
    }
}
