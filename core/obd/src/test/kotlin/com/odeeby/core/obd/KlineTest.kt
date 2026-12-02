package com.odeeby.core.obd

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KlineTest {

    @Test
    fun `checksum is additive`() {
        assertEquals(0x00.toByte(), KlineFraming.checksum(byteArrayOf(0x01, 0x02, 0xFD.toByte())))
        assertEquals(0xFF.toByte(), KlineFraming.checksum(byteArrayOf(0x01, 0x02, 0xFC.toByte())))
    }

    @Test
    fun `checksum wraps at 8 bits`() {
        assertEquals(0x00.toByte(), KlineFraming.checksum(byteArrayOf(0xFF.toByte(), 0x01)))
    }

    @Test
    fun `verify checksum accepts good frame`() {
        val frame = KlineFraming.withChecksum(byteArrayOf(0x81.toByte(), 0x10, 0xF1.toByte(), 0x01))
        assertTrue(KlineFraming.verifyChecksum(frame))
    }

    @Test
    fun `verify checksum rejects corrupted frame`() {
        val frame = KlineFraming.withChecksum(byteArrayOf(0x81.toByte(), 0x10, 0xF1.toByte(), 0x01))
        frame[2] = 0x00
        assertFalse(KlineFraming.verifyChecksum(frame))
    }

    @Test
    fun `KWP request framing`() {
        val frame = KlineFraming.kwpRequest(
            target = 0x10,
            source = 0xF1.toInt() and 0xFF,
            payload = byteArrayOf(0x01, 0x00),
        )
        assertEquals(0x82.toByte(), frame[0])
        assertEquals(0x10.toByte(), frame[1])
        assertEquals(0xF1.toByte(), frame[2])
        assertEquals(0x01.toByte(), frame[3])
        assertEquals(0x00.toByte(), frame[4])
        assertTrue(KlineFraming.verifyChecksum(frame))
    }

    @Test
    fun `KWP response parse strips header and checksum`() {
        val payload = byteArrayOf(0x50, 0x81.toByte(), 0x0F, 0x01)
        val frame = KlineFraming.kwpRequest(0xF1.toInt() and 0xFF, 0x10, payload)
        val parsed = KlineFraming.parseResponse(frame, KlineFraming.Format.KWP_3_BYTE_HEADER)
        assertArrayEquals(payload, parsed)
    }

    @Test
    fun `KWP response rejects bad checksum`() {
        val frame = KlineFraming.kwpRequest(0xF1.toInt() and 0xFF, 0x10, byteArrayOf(0x50, 0x81.toByte()))
        frame[frame.size - 1] = 0x00
        assertNull(KlineFraming.parseResponse(frame, KlineFraming.Format.KWP_3_BYTE_HEADER))
    }

    @Test
    fun `ISO 9141 request has checksum`() {
        val frame = KlineFraming.iso9141Request(byteArrayOf(0x01, 0x00))
        assertArrayEquals(byteArrayOf(0x01, 0x00, 0x01), frame)
    }

    @Test
    fun `parse KWP positive response`() {
        val response = KwpCodec.parse(byteArrayOf(0x61, 0x9B.toByte(), 0x01, 0x02))
        assertTrue(response is KwpResponse.Positive)
        val positive = response as KwpResponse.Positive
        assertEquals(KwpService.READ_ECU_IDENTIFICATION, positive.service)
        assertArrayEquals(byteArrayOf(0x9B.toByte(), 0x01, 0x02), positive.data)
    }

    @Test
    fun `parse KWP negative response`() {
        val response = KwpCodec.parse(byteArrayOf(0x7F, 0x21, 0x31))
        assertTrue(response is KwpResponse.Negative)
        val negative = response as KwpResponse.Negative
        assertEquals(KwpService.READ_DATA_BY_LOCAL_IDENTIFIER, negative.service)
        assertEquals(0x31, negative.errorCode)
        assertEquals("Request out of range", negative.message)
    }

    @Test
    fun `KWP error descriptions`() {
        assertEquals("Busy, repeat request", KwpCodec.kwpError(0x21))
        assertEquals("Invalid key", KwpCodec.kwpError(0x35))
        assertEquals("Response pending", KwpCodec.kwpError(0x78))
        assertTrue(KwpCodec.kwpError(0xEE).startsWith("KWP error"))
    }

    @Test
    fun `build KWP requests`() {
        assertArrayEquals(byteArrayOf(0x1A, 0x9B.toByte()), KwpCodec.readEcuIdentification())
        assertArrayEquals(byteArrayOf(0x21, 0x0C), KwpCodec.readDataByLocalIdentifier(0x0C))
        assertArrayEquals(byteArrayOf(0x22, 0xF1.toByte(), 0x90.toByte()), KwpCodec.readDataByIdentifier(0xF190))
        assertArrayEquals(byteArrayOf(0x10, 0x81.toByte()), KwpCodec.startSession(0x81))
        assertArrayEquals(byteArrayOf(0x3E, 0x01), KwpCodec.testerPresent())
    }

    @Test
    fun `brand init addresses`() {
        assertEquals(0x01, KlineInitAddresses.forBrand("VW"))
        assertEquals(0x12, KlineInitAddresses.forBrand("BMW"))
        assertEquals(0x33, KlineInitAddresses.forBrand("Mercedes-Benz"))
        assertEquals(0x10, KlineInitAddresses.forBrand("Toyota"))
        assertEquals(0x33, KlineInitAddresses.forBrand("unknown"))
    }
}
