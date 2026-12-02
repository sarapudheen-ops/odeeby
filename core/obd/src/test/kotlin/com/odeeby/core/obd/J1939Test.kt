package com.odeeby.core.obd

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class J1939Test {

    private fun tpFrame(vararg bytes: Int): ByteArray = ByteArray(bytes.size) { bytes[it].toByte() }

    @Test
    fun `parse 29-bit id with PDU1 destination`() {
        // Priority 6, PF 0xEA (PDU1), destination 0x11, source 0x00.
        val id = J1939Id.parse(0x18EA1100)
        assertEquals(6, id.priority)
        assertEquals(0xEA00, id.pgn)
        assertEquals(0x11, id.destination)
        assertEquals(0x00, id.source)
        assertEquals(0x18EA1100, id.raw)
    }

    @Test
    fun `parse 29-bit id with PDU2 broadcast`() {
        val id = J1939Id.parse(0x18FECA00)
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
        // Lamps: MIL on, one reserved byte, then a single four-byte DTC.
        val data = tpFrame(0x01, 0x00, 0x34, 0x12, 0x05, 0x01, 0xFF, 0xFF)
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
        val dm1 = J1939Dm1.parse(tpFrame(0, 0))
        assertFalse(dm1.malfunctionIndicatorLamp)
        assertTrue(dm1.dtcs.isEmpty())
    }

    @Test
    fun `parse J1939 DTC`() {
        val dtc = J1939Dtc.parse(tpFrame(0x34, 0x12, 0x05, 0x01))
        assertEquals(0x1234, dtc.spn)
        assertEquals(0, dtc.fmi)
        assertEquals(1, dtc.occurrence)
    }

    @Test
    fun `J1939 DTC carries SPN bits above 16 for FMI 1 to 15`() {
        // FMI 15 with SPN bit 17 set: the combined byte is 0x2F.
        val dtc = J1939Dtc.parse(tpFrame(0x34, 0x12, 0x2F, 0x01))
        assertEquals(0x11234, dtc.spn)
        assertEquals(15, dtc.fmi)
    }

    @Test
    fun `parse BAM`() {
        val tp = J1939TpCodec.parse(tpFrame(0x20, 0x14, 0x00, 0x05, 0xFF, 0xCA, 0xFE, 0x00))
        assertTrue(tp is J1939Tp.Bam)
        val bam = tp as J1939Tp.Bam
        assertEquals(20, bam.messageSize)
        assertEquals(5, bam.packets)
        assertEquals(0xFECA, bam.pgn)
    }

    @Test
    fun `parse RTS`() {
        val tp = J1939TpCodec.parse(tpFrame(0x10, 0x20, 0x00, 0x08, 0x04, 0xCB, 0xFE, 0x00))
        assertTrue(tp is J1939Tp.RequestToSend)
        val rts = tp as J1939Tp.RequestToSend
        assertEquals(32, rts.messageSize)
        assertEquals(8, rts.packets)
        assertEquals(4, rts.maxPacketsPerCts)
        assertEquals(0xFECB, rts.pgn)
    }

    @Test
    fun `parse CTS`() {
        val tp = J1939TpCodec.parse(tpFrame(0x11, 0x02, 0x03, 0xFF, 0xFF, 0xCA, 0xFE, 0x00))
        assertTrue(tp is J1939Tp.ClearToSend)
        val cts = tp as J1939Tp.ClearToSend
        assertEquals(2, cts.packets)
        assertEquals(3, cts.nextPacket)
    }

    @Test
    fun `parse abort`() {
        val tp = J1939TpCodec.parse(tpFrame(0xFF, 0x01, 0xFF, 0xFF, 0xFF, 0xED, 0xFE, 0x00))
        assertTrue(tp is J1939Tp.Abort)
        val abort = tp as J1939Tp.Abort
        assertEquals(1, abort.reason)
        assertEquals(0xFEED, abort.pgn)
    }

    @Test
    fun `parse malformed transport frame`() {
        assertNull(J1939TpCodec.parse(tpFrame(0x20, 0x14)))
        assertNull(J1939TpCodec.parse(tpFrame(0x99, 0x14, 0x00, 0x05, 0xFF, 0xCA, 0xFE, 0x00)))
    }

    @Test
    fun `request PGN payload`() {
        val data = J1939TpCodec.requestPgn(J1939Pgn.DM1_ACTIVE_DTC)
        assertArrayEquals(tpFrame(0xCA, 0xFE, 0x00), data)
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
