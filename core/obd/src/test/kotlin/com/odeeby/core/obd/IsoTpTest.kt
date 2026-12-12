package com.odeeby.core.obd

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IsoTpTest {

    @Test
    fun `parse single frame`() {
        val frame = IsoTpCodec.parse(byteArrayOf(0x03, 0x41, 0x0C, 0x1A, 0xF8.toByte(), 0x00, 0x00, 0x00))
        assertTrue(frame is IsoTpFrame.Single)
        val single = frame as IsoTpFrame.Single
        assertEquals(3, single.dataLength)
        assertArrayEquals(byteArrayOf(0x41, 0x0C, 0x1A), single.data)
    }

    @Test
    fun `parse first frame`() {
        val frame = IsoTpCodec.parse(
            byteArrayOf(0x10, 0x14, 0x49, 0x02, 0x01, 0x31, 0x48, 0x47),
        )
        assertTrue(frame is IsoTpFrame.First)
        val first = frame as IsoTpFrame.First
        assertEquals(0x14, first.totalLength)
        assertArrayEquals(byteArrayOf(0x49, 0x02, 0x01, 0x31, 0x48, 0x47), first.data)
    }

    @Test
    fun `parse consecutive frame`() {
        val frame = IsoTpCodec.parse(byteArrayOf(0x21, 0x43, 0x4D, 0x38, 0x32, 0x36, 0x33, 0x33))
        assertTrue(frame is IsoTpFrame.Consecutive)
        val cf = frame as IsoTpFrame.Consecutive
        assertEquals(1, cf.sequence)
        assertEquals(7, cf.data.size)
    }

    @Test
    fun `parse flow control`() {
        val frame = IsoTpCodec.parse(byteArrayOf(0x30, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00))
        assertTrue(frame is IsoTpFrame.FlowControl)
        val fc = frame as IsoTpFrame.FlowControl
        assertEquals(IsoTpFrame.FlowFlag.CONTINUE, fc.flag)
        assertEquals(0, fc.blockSize)
    }

    @Test
    fun `extended addressing is stripped from payload`() {
        val frame = IsoTpCodec.parse(
            data = byteArrayOf(0x55, 0x03, 0x41, 0x0C, 0x1A, 0xF8.toByte(), 0x00, 0x00),
            extendedAddressing = true,
        )
        assertTrue(frame is IsoTpFrame.Single)
        val single = frame as IsoTpFrame.Single
        assertEquals(0x55, single.extendedAddress)
        assertArrayEquals(byteArrayOf(0x41, 0x0C, 0x1A), single.data)
    }

    @Test
    fun `reassemble multi-frame VIN response`() {
        val vin = "1HGCM82633A004352".toByteArray(Charsets.US_ASCII)
        val payload = byteArrayOf(0x49, 0x02, 0x01) + vin
        val first = IsoTpCodec.firstFrame(payload)
        val consecutive = IsoTpCodec.consecutiveFrames(payload)

        val reassembler = IsoTpReassembler()
        val firstResult = reassembler.accept(IsoTpCodec.parse(first)!!)
        assertTrue(firstResult is ReassemblyResult.InProgress)
        var completed: ByteArray? = null
        for (raw in consecutive) {
            when (val r = reassembler.accept(IsoTpCodec.parse(raw)!!)) {
                is ReassemblyResult.Complete -> completed = r.payload
                is ReassemblyResult.InProgress -> Unit
                is ReassemblyResult.Failed -> error(r.reason)
            }
        }
        assertArrayEquals(payload, completed)
    }

    @Test
    fun `sequence error fails reassembly`() {
        val payload = ByteArray(20) { it.toByte() }
        val first = IsoTpCodec.firstFrame(payload)
        val reassembler = IsoTpReassembler()
        reassembler.accept(IsoTpCodec.parse(first)!!)
        // Skip sequence 1 and send sequence 2.
        val bad = byteArrayOf(0x22, 1, 2, 3, 4, 5, 6, 7)
        val result = reassembler.accept(IsoTpCodec.parse(bad)!!)
        assertTrue(result is ReassemblyResult.Failed)
        assertTrue((result as ReassemblyResult.Failed).reason.contains("Sequence"))
    }

    @Test
    fun `oversized message is rejected`() {
        val reassembler = IsoTpReassembler(maxPayload = 100)
        val frame = IsoTpFrame.First(totalLength = 5000, data = ByteArray(6))
        val result = reassembler.accept(frame)
        assertTrue(result is ReassemblyResult.Failed)
    }

    @Test
    fun `flow control frame builder round trip`() {
        val bytes = IsoTpCodec.flowControlFrame(IsoTpFrame.FlowFlag.CONTINUE, blockSize = 4, separationTimeMs = 10)
        val parsed = IsoTpCodec.parse(bytes) as IsoTpFrame.FlowControl
        assertEquals(IsoTpFrame.FlowFlag.CONTINUE, parsed.flag)
        assertEquals(4, parsed.blockSize)
        assertEquals(10, parsed.separationTimeMs)
    }

    @Test
    fun `extended addressing builders stay within classic CAN and round trip`() {
        assertEquals(8, IsoTpCodec.singleFrame(ByteArray(6), extendedAddress = 0x55).size)

        val payload = ByteArray(20) { it.toByte() }
        val frames = listOf(IsoTpCodec.firstFrame(payload, extendedAddress = 0x55)) +
            IsoTpCodec.consecutiveFrames(payload, extendedAddress = 0x55)
        assertTrue(frames.all { it.size <= 8 })

        val reassembler = IsoTpReassembler(extendedAddressing = true)
        var completed: ByteArray? = null
        for (raw in frames) {
            when (val result = reassembler.accept(IsoTpCodec.parse(raw, extendedAddressing = true)!!)) {
                is ReassemblyResult.Complete -> completed = result.payload
                is ReassemblyResult.Failed -> error(result.reason)
                is ReassemblyResult.InProgress -> Unit
            }
        }
        assertArrayEquals(payload, completed)
    }

    @Test
    fun `sequence wraps after 15`() {
        val payload = ByteArray(200) { (it and 0xFF).toByte() }
        val first = IsoTpCodec.firstFrame(payload)
        val frames = IsoTpCodec.consecutiveFrames(payload)
        assertEquals(0x00, frames[15][0].toInt() and 0x0F)
        val reassembler = IsoTpReassembler()
        reassembler.accept(IsoTpCodec.parse(first)!!)
        var result: ReassemblyResult = ReassemblyResult.InProgress(0, payload.size)
        for (raw in frames) {
            result = reassembler.accept(IsoTpCodec.parse(raw)!!)
        }
        assertTrue(result is ReassemblyResult.Complete)
        assertArrayEquals(payload, (result as ReassemblyResult.Complete).payload)
    }

    @Test
    fun `single frame rejects payload over 7 bytes`() {
        try {
            IsoTpCodec.singleFrame(ByteArray(8))
            error("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}
