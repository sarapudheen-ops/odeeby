package com.odeeby.core.obd

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UdsTest {

    @Test
    fun `service lookup`() {
        assertEquals(UdsService.READ_DATA_BY_IDENTIFIER, UdsService.fromId(0x22))
        assertEquals(UdsService.TESTER_PRESENT, UdsService.fromId(0x3E))
        assertNull(UdsService.fromId(0x99))
    }

    @Test
    fun `parse positive response`() {
        val response = UdsCodec.parse(byteArrayOf(0x62, 0xF1.toByte(), 0x90.toByte(), 0x01))
        assertTrue(response is UdsResponse.Positive)
        val positive = response as UdsResponse.Positive
        assertEquals(UdsService.READ_DATA_BY_IDENTIFIER, positive.service)
        assertArrayEquals(byteArrayOf(0xF1.toByte(), 0x90.toByte(), 0x01), positive.data)
    }

    @Test
    fun `parse negative response`() {
        val response = UdsCodec.parse(byteArrayOf(0x7F, 0x22, 0x31))
        assertTrue(response is UdsResponse.Negative)
        val negative = response as UdsResponse.Negative
        assertEquals(UdsService.READ_DATA_BY_IDENTIFIER, negative.service)
        assertEquals(Nrc.REQUEST_OUT_OF_RANGE, negative.nrc)
        assertFalse(negative.responsePending)
    }

    @Test
    fun `parse response pending`() {
        val response = UdsCodec.parse(byteArrayOf(0x7F, 0x10, 0x78))
        assertTrue(response is UdsResponse.Negative)
        val negative = response as UdsResponse.Negative
        assertEquals(Nrc.REQUEST_CORRECTLY_RECEIVED_RESPONSE_PENDING, negative.nrc)
        assertTrue(negative.responsePending)
    }

    @Test
    fun `parse empty`() {
        assertEquals(UdsResponse.Empty, UdsCodec.parse(ByteArray(0)))
    }

    @Test
    fun `NRC descriptions cover all common codes`() {
        assertEquals("Request out of range", Nrc.describe(0x31))
        assertEquals("Invalid key", Nrc.describe(0x35))
        assertEquals("Response pending", Nrc.describe(0x78))
        assertTrue(Nrc.describe(0xAB).startsWith("Unknown NRC"))
    }

    @Test
    fun `build read DID request`() {
        assertArrayEquals(
            byteArrayOf(0x22, 0xF1.toByte(), 0x90.toByte()),
            UdsCodec.readDataByIdentifier(0xF190),
        )
        assertArrayEquals(
            byteArrayOf(0x22, 0xF1.toByte(), 0x90.toByte(), 0xF1.toByte(), 0x87.toByte()),
            UdsCodec.readDataByIdentifier(0xF190, 0xF187),
        )
    }

    @Test
    fun `build clear DTC request`() {
        assertArrayEquals(
            byteArrayOf(0x14, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()),
            UdsCodec.clearDiagnosticInformation(),
        )
    }

    @Test
    fun `build routine control request`() {
        assertArrayEquals(
            byteArrayOf(0x31, 0x01, 0xFF.toByte(), 0x00),
            UdsCodec.routineControl(1, 0xFF00),
        )
    }

    @Test
    fun `build security access request with key`() {
        assertArrayEquals(
            byteArrayOf(0x27, 0x02, 0x12, 0x34),
            UdsCodec.securityAccess(2, byteArrayOf(0x12, 0x34)),
        )
    }

    @Test
    fun `DTC status flags`() {
        val status = DtcStatus(0x2F)
        assertTrue(status.testFailed)
        assertTrue(status.pendingDtc)
        assertTrue(status.confirmedDtc)
        assertTrue(status.testFailedSinceLastClear)
        assertFalse(status.warningIndicatorRequested)
        assertTrue(status.toString().contains("confirmed"))
    }

    @Test
    fun `parse DTC list`() {
        // 59 (service) 02 (report type) 01 (status availability mask),
        // then two 4-byte records: DTC bytes 1-3 plus status-of-DTC.
        val payload = byteArrayOf(
            0x59, 0x02, 0x01,
            0x01, 0x23, 0x45, 0x2F,
            0x06, 0x78, 0x9A.toByte(), 0x08,
        )
        val records = UdsDtcParser.parseDtcList(payload)
        assertEquals("record count ${records.map { it.dtc }}", 2, records.size)
        assertEquals("P0123", records[0].dtc)
        assertEquals(0x45, records[0].failureType)
        assertEquals(0x2F, records[0].status)
        assertTrue(records[0].statusFlags.confirmedDtc)
        assertEquals("P0678", records[1].dtc)
        assertEquals(0x08, records[1].status)
    }

    @Test
    fun `decode 3-byte DTC with failure type byte`() {
        assertEquals("P0142", UdsDtcParser.decodeDtc(0x014211))
        assertEquals(0x11, UdsDtcParser.failureTypeByte(0x014211))
        assertEquals("U0100", UdsDtcParser.decodeDtc(0xC10000))
        assertEquals("C0035", UdsDtcParser.decodeDtc(0x403500))
    }

    @Test
    fun `snapshot header parse`() {
        val header = UdsDtcParser.parseSnapshotHeader(
            byteArrayOf(0x01, 0x23, 0x45, 0x2F, 0x12, 0x34),
        )!!
        assertEquals("P0123", header.dtc)
        assertEquals(0x2F, header.status)
        assertArrayEquals(byteArrayOf(0x12, 0x34), header.payload)
    }

    @Test
    fun `DTC list with no records`() {
        assertTrue(UdsDtcParser.parseDtcList(byteArrayOf(0x59, 0x02, 0x01)).isEmpty())
    }
}
