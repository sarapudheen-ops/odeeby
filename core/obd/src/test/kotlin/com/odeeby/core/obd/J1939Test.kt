package com.odeeby.core.obd

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class J1939Test {

    @Test
    fun `parse 29-bit id with PDU1 destination`() {
        // Priority 6, PGN 0xEA11 (request to 0x11), source 0x00.
        val id = J1939Id.parse(0x18EA1100.toInt())
        assertEquals(6, id.priority)
        assertEquals(0xEA00, id.pgn)
        assertEquals(0x11, id.destination)
        assertEquals(0x00, id.source)
        assertEquals(0x18EA1100.toInt(), id.raw)
    }

    @Test
    fun `parse 29-bit id with PDU2 broadcast`() {
        val id = J1939Id.parse(0x18FECA00.toInt())
        assertEquals(6, id.priority)
        assertEquals(0xFECA, id.pgn)
        assertNull(id.destination)
        assertEquals(0x00, id.source)
    }

    @Test
    fun `round trip raw id`() {
        val original = J1939Id(priority = 3, pgn = 0xFEF1, destination = null, source = 0x11)
        val parsed = J1939Id.parse(original.raw)
        assertEquals(original.priority, parsed.priority)
        assertEquals(original.pgn, parsed.pgn)
        assertEquals(original.source, parsed.source)
    }

    @Test
    fun `parse DM1 message`() {
        val data = byteArrayOf(
            0x01, // lamps: MIL on
            0x00,
            0x00, 0x00, 0x00, 0x00,
            0x34, 0x12, 0x05, 0x01,
        )
        val dm1 = J1939Dm1.parse(data)
        assertTrue(dm1.malfunctionIndicatorLamp)
        assertFalse(dm1.redStopLamp)
        assertEquals(1, dm1.dtcs.size)
        assertEquals(0x1234, dm1.dtcs[0].spn)
        assertEquals(5, dm1.dtcs[0].fmi)
        assertEquals(1, dm1.dtcs[0].occurrence)
    }

    @Test
    fun `DM1 empty`() {
        val dm1 = J1939Dm1.parse(byteArrayOf(0, 0))
        assertFalse(dm1.malfunctionIndicatorLamp)
        assertTrue(dm1.dtcs.isEmpty())
    }

    @Test
    fun `parse J1939 DTC`() {
        val dtc = J1939Dtc.parse(byteArrayOf(0x34, 0x12, 0x05, 0x81.toByte()))
        assertEquals(0x1234, dtc.spn)
        assertEquals(5, dtc.fmi)
        assertEquals(1, dtc.occurrence)
        assertEquals(1, dtc.conversionMethod)
    }

    @Test
    fun `parse BAM`() {
        val tp = J1939TpCodec.parse(
            byteArrayOf(
                0x20, 0x14, 0x00, 0x05, 0xFF.toByte(), 0xCA.toByte(), 0xFE.toByte(), 0x00,
            ),
        )
        assertTrue(tp is J1939Tp.Bam)
        val bam = tp as J1939Tp.Bam
        assertEquals(20, bam.messageSize)
        assertEquals(5, bam.packets)
        assertEquals(0xFECA, bam.pgn)
    }

    @Test
    fun `parse RTS`() {
        val tp = J1939TpCodec.parse(
            byteArrayOf(
                0x10, 0x20, 0x00, 0x08, 0x04, 0xCB.toByte(), 0xFE.toByte(), 0x00,
            ),
        )
        assertTrue(tp is J1939Tp.RequestToSend)
        val rts = tp as J1939Tp.RequestToSend
        assertEquals(32, rts.messageSize)
        assertEquals(8, rts.packets)
        assertEquals(4, rts.maxPacketsPerCts)
        assertEquals(0xFECB, rts.pgn)
    }

    @Test
    fun `parse CTS`() {
        val tp = J1939TpCodec.parse(
            byteArrayOf(
                0x11, 0x02, 0x03, 0xFF.toByte(), 0xFF.toByte(), 0xCA.toByte(), 0xFE.toByte(), 0x00,
            ),
        )
        assertTrue(tp is J1939Tp.ClearToSend)
        val cts = tp as J1939Tp.ClearToSend
        assertEquals(2, cts.packets)
        assertEquals(3, cts.nextPacket)
    }

    @Test
    fun `parse abort`() {
        val tp = J1939TpCodec.parse(
            byteArrayOf(
                0xFF.toByte(), 0x01, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
                0xDA.toByte(), 0xFE.toByte(), 0x00,
            ),
        )
        assertTrue(tp is J1939Tp.Abort)
        assertEquals(1, (tp as J1939Tp.Abort).reason)
        assertEquals(0xFEDA, tp.pgn)
    }

    @Test
    fun `request PGN payload`() {
        val data = J1939TpCodec.requestPgn(J1939Pgn.DM1_ACTIVE_DTC)
        assertArrayEquals(byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0x00), data)
    }

    @Test
    fun `reassemble TP packets`() {
        val reassembler = J1939Reassembler(expectedPackets = 3, totalBytes = 19)
        assertFalse(reassembler.accept(1, ByteArray(7) { 0x11 }))
        assertFalse(reassembler.accept(2, ByteArray(7) { 0x22 }))
        assertTrue(reassembler.accept(3, ByteArray(5) { 0x33 }))
        val result = reassembler.assemble()
        assertNotNull(result)
        assertEquals(19, result!!.size)
        assertEquals(0x11.toByte(), result[0])
        assertEquals(0x22.toByte(), result[7])
        assertEquals(0x33.toByte(), result[14])
    }

    @Test
    fun `reassembler rejects out of range sequence`() {
        val reassembler = J1939Reassembler(expectedPackets = 2, totalBytes = 10)
        assertFalse(reassembler.accept(0, ByteArray(7)))
        assertFalse(reassembler.accept(3, ByteArray(3)))
        assertEquals(0, reassembler.receivedPackets)
    }
}
