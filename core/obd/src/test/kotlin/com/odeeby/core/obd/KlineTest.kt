package com.odeeby.core.obd

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KlineTest {

    private fun frame(vararg bytes: Int): ByteArray = ByteArray(bytes.size) { bytes[it].toByte() }

    private fun checksumOf(vararg bytes: Int): Int = KlineFraming.withChecksum(frame(*bytes)).last().toInt() and 0xFF

    @Test
    fun `checksum is additive`() {
        assertEquals(0x06, checksumOf(0x01, 0x02, 0x03))
        assertEquals(0x00, checksumOf(0x00))
        assertEquals(0x00, checksumOf(0xFF, 0x01))
    }

    @Test
    fun `checksum wraps at 8 bits`() {
        assertEquals(0x01, checksumOf(0xFF, 0xFF, 0x03))
    }

    @Test
    fun `verify checksum accepts good frame`() {
        val body = frame(0x02, 0x01, 0x10, 0x41)
        assertTrue(KlineFraming.verifyChecksum(KlineFraming.withChecksum(body)))
    }

    @Test
    fun `verify checksum rejects corrupted frame`() {
        val body = frame(0x02, 0x01, 0x10, 0x41)
        val good = KlineFraming.withChecksum(body)
        val bad = good.copyOf()
        bad[bad.lastIndex] = (bad.last() + 1).toByte()
        assertFalse(KlineFraming.verifyChecksum(bad))
    }

    @Test
    fun `ISO 9141 request has checksum`() {
        val request = KlineFraming.iso9141Request(frame(0x01, 0x00))
        assertEquals(3, request.size)
        assertTrue(KlineFraming.verifyChecksum(request))
    }

    @Test
    fun `KWP request framing`() {
        val request = KlineFraming.kwpRequest(target = 0x10, source = 0xF1, payload = frame(0x10, 0x85))
        assertEquals(0x82.toByte(), request[0])
        assertEquals(0x10.toByte(), request[1])
        assertEquals(0xF1.toByte(), request[2])
        assertTrue(KlineFraming.verifyChecksum(request))
    }

    @Test
    fun `KWP response parse strips header and checksum`() {
        val body = frame(0x82, 0xF1, 0x10, 0x50, 0x85)
        val payload = KlineFraming.parseResponse(KlineFraming.withChecksum(body), KlineFraming.Format.KWP_3_BYTE_HEADER)
        assertArrayEquals(frame(0x50, 0x85), payload)
    }

    @Test
    fun `KWP response rejects bad checksum`() {
        val body = frame(0x82, 0xF1, 0x10, 0x50, 0x85)
        val bad = KlineFraming.withChecksum(body)
        bad[bad.lastIndex] = 0x00
        assertNull(KlineFraming.parseResponse(bad, KlineFraming.Format.KWP_3_BYTE_HEADER))
    }

    @Test
    fun `parse KWP positive response`() {
        val parsed = KwpCodec.parse(frame(0x50, 0x85))
        assertTrue(parsed is KwpResponse.Positive)
        val positive = parsed as KwpResponse.Positive
        assertEquals(KwpService.START_DIAGNOSTIC_SESSION, positive.service)
        assertArrayEquals(frame(0x85), positive.data)
    }

    @Test
    fun `parse KWP negative response`() {
        val parsed = KwpCodec.parse(frame(0x7F, 0x10, 0x22))
        assertTrue(parsed is KwpResponse.Negative)
        val negative = parsed as KwpResponse.Negative
        assertEquals(KwpService.START_DIAGNOSTIC_SESSION, negative.service)
        assertEquals(0x22, negative.errorCode)
        assertEquals("Conditions not correct", negative.message)
    }

    @Test
    fun `KWP error descriptions`() {
        assertEquals("Response pending", KwpCodec.kwpError(0x78))
        assertEquals("Security access denied", KwpCodec.kwpError(0x33))
        assertTrue(KwpCodec.kwpError(0x99).contains("0x99"))
    }

    @Test
    fun `build KWP requests`() {
        assertArrayEquals(frame(0x10, 0x85), KwpCodec.startSession(0x85))
        assertArrayEquals(frame(0x1A, 0x9B), KwpCodec.readEcuIdentification(0x9B))
        assertArrayEquals(frame(0x21, 0x01), KwpCodec.readDataByLocalIdentifier(0x01))
        assertArrayEquals(frame(0x3E, 0x01), KwpCodec.testerPresent())
    }

    @Test
    fun `brand init addresses`() {
        assertEquals(0x01, KlineInitAddresses.forBrand("VW"))
        assertEquals(0x12, KlineInitAddresses.forBrand("BMW"))
        assertEquals(0x10, KlineInitAddresses.forBrand("toyota"))
        assertEquals(KlineInitAddresses.OBD_FUNCTIONAL, KlineInitAddresses.forBrand("unknown"))
    }
}
