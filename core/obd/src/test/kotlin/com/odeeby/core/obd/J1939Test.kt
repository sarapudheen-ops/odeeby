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
        // Byte 1 = 0x40 sets the MIL field (bits 8-7 = 01); the flash byte is
        // zero, then a single four-byte DTC.
        val data = tpFrame(0x40, 0x00, 0x34, 0x12, 0x05, 0x01, 0xFF, 0xFF)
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
    fun `DM1 ignores an empty all-ones DTC slot`() {
        // A real 8-byte DM1 with no faults pads the two DTC slots. J1939-73
        // has two field encodings for an unused slot: all ones (SPN 0x7FFFF,
        // FMI 31) and all zeros (SPN 0, FMI 0). Either one treated as a fault
        // shows four phantom codes on a healthy ECU. The existing "DM1 empty"
        // test passes only two bytes, so it never entered the DTC loop.
        val dm1 = J1939Dm1.parse(tpFrame(0x00, 0x00, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF))
        assertEquals(0, dm1.dtcs.size)
        assertFalse(dm1.malfunctionIndicatorLamp)
    }

    @Test
    fun `DM1 ignores an empty all-zero DTC slot`() {
        val dm1 = J1939Dm1.parse(tpFrame(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00))
        assertEquals(0, dm1.dtcs.size)
    }

    @Test
    fun `DM1 keeps a real fault next to an empty slot`() {
        // One genuine fault followed by a padded slot: 34 12 05 encodes SPN
        // 0x1234 with FMI 5, and 01 is the occurrence count.
        val dm1 = J1939Dm1.parse(tpFrame(0x00, 0x00, 0x34, 0x12, 0x05, 0x01, 0xFF, 0xFF))
        assertEquals(1, dm1.dtcs.size)
        assertEquals(0x1234, dm1.dtcs[0].spn)
        assertEquals(5, dm1.dtcs[0].fmi)
    }

    @Test
    fun `parse DM1 lamps as 2-bit fields`() {
        // 0x50 = MIL on (bits 8-7 = 01) and red stop on (bits 6-5 = 01).
        val dm1 = J1939Dm1.parse(tpFrame(0x50, 0x00, 0x34, 0x12, 0x05, 0x01, 0xFF, 0xFF))
        assertTrue(dm1.malfunctionIndicatorLamp)
        assertTrue(dm1.redStopLamp)
        assertFalse(dm1.amberWarningLamp)
        assertFalse(dm1.engineProtectLamp)
    }

    @Test
    fun `DM1 amber warning only`() {
        // 0x04 is bits 4-3 = 01, the value in the J1939-73 worked example.
        val dm1 = J1939Dm1.parse(tpFrame(0x04, 0xFF))
        assertFalse(dm1.malfunctionIndicatorLamp)
        assertFalse(dm1.redStopLamp)
        assertTrue(dm1.amberWarningLamp)
        assertFalse(dm1.engineProtectLamp)
    }

    @Test
    fun `DM1 not-available lamps do not read as on`() {
        // 11 in every field means "not available", not "on".
        val dm1 = J1939Dm1.parse(tpFrame(0xFF, 0xFF))
        assertFalse(dm1.malfunctionIndicatorLamp)
        assertFalse(dm1.redStopLamp)
        assertFalse(dm1.amberWarningLamp)
        assertFalse(dm1.engineProtectLamp)
    }

    @Test
    fun `parse J1939 DTC`() {
        val dtc = J1939Dtc.parse(tpFrame(0x34, 0x12, 0x05, 0x01))
        assertEquals(0x1234, dtc.spn)
        assertEquals(5, dtc.fmi)
        assertEquals(1, dtc.occurrence)
    }

    @Test
    fun `J1939 DTC folds SPN bits 17-19 for every FMI`() {
        // FMI 15 with SPN bit 17 set: the combined byte is 0x2F.
        assertEquals(0x11234, J1939Dtc.parse(tpFrame(0x34, 0x12, 0x2F, 0x01)).spn)
        // The same SPN bit with FMI 16 must not be discarded.
        val fmi16 = J1939Dtc.parse(tpFrame(0x34, 0x12, 0x30, 0x01))
        assertEquals(0x11234, fmi16.spn)
        assertEquals(16, fmi16.fmi)
        // All three high SPN bits set.
        assertEquals(0x71234, J1939Dtc.parse(tpFrame(0x34, 0x12, 0xF0, 0x01)).spn)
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
    fun `reassembler never pads an incomplete message with zeros`() {
        val reassembler = J1939Reassembler(expectedPackets = 2, totalBytes = 10)
        reassembler.accept(1, ByteArray(7))
        reassembler.accept(2, ByteArray(2))
        assertNull(reassembler.assemble())
    }

    @Test
    fun `reassembler does not fill a short earlier packet with later padding`() {
        val reassembler = J1939Reassembler(expectedPackets = 2, totalBytes = 8)
        reassembler.accept(1, ByteArray(1))
        reassembler.accept(2, ByteArray(7))
        assertNull(reassembler.assemble())
    }

    @Test
    fun `reassembler rejects out of range sequence`() {
        val reassembler = J1939Reassembler(expectedPackets = 2, totalBytes = 10)
        assertFalse(reassembler.accept(0, ByteArray(7)))
        assertFalse(reassembler.accept(3, ByteArray(3)))
        assertEquals(0, reassembler.receivedPackets)
    }

    @Test
    fun `the data page is bit 24`() {
        // Priority 6, data page 1, PF FE, PS CA, source 0.
        val id = J1939Id.parse(0x19FECA00)
        assertEquals(0x1FECA, id.pgn)
        assertEquals(0x19FECA00, id.raw)
        assertEquals(0x0FECA, J1939Id.parse(0x18FECA00).pgn)
    }

    @Test
    fun `diagnostic message numbers follow J1939-73`() {
        assertEquals(0xFECC, J1939Pgn.DM3_CLEAR_DTC)
        assertEquals(0xFECD, J1939Pgn.DM4_FREEZE_FRAME)
        assertEquals(0xFED3, J1939Pgn.DM11_CLEAR_DTC)
        assertEquals(0xFED4, J1939Pgn.DM12_EMISSIONS_DTC)
    }
}
