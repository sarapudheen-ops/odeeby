package com.odeeby.core.data.vehicle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The conversion the custom dashboard is allowed to apply.
 *
 * Only multiplier, divisor and offset are used, in that order, because those
 * are the fields whose meaning the bundled data establishes. Anything the data
 * does not explain — bit masks, function strings, text tables — must be shown
 * as metadata, never applied, and a short or unreadable answer must produce a
 * problem rather than a number.
 */
class PidConversionTest {

    private fun record(details: PidDetails) = PidRecord(
        shard = 0,
        docKey = "0",
        seq = 0,
        command = "010C",
        name = "Test",
        shortName = null,
        header = null,
        details = details,
    )

    @Test
    fun `a multiplier and offset are applied in order`() {
        val result = PidConversion.apply(
            record(PidDetails(multiplier = 0.25, dataLength = 2)),
            byteArrayOf(0x1A, 0xF8.toByte()),
        )
        assertEquals(1726.0, result.value!!, 0.0001)
        assertNull(result.problem)
    }

    @Test
    fun `a divisor is applied and the offset comes last`() {
        val result = PidConversion.apply(
            record(PidDetails(multiplier = 1000.0, divisor = 10000.0, offset = 6.0, dataLength = 2)),
            byteArrayOf(0x0B, 0xB8.toByte()),
        )
        assertEquals(300.0 + 6.0, result.value!!, 0.0001)
    }

    @Test
    fun `temperature style offsets keep the fraction`() {
        val result = PidConversion.apply(
            record(PidDetails(multiplier = 0.023437, offset = -273.0, dataLength = 2)),
            byteArrayOf(0x4E, 0x20),
        )
        assertEquals(20000.0 * 0.023437 - 273.0, result.value!!, 0.0001)
    }

    @Test
    fun `a zero multiplier is treated as absent`() {
        val result = PidConversion.apply(
            record(PidDetails(multiplier = 0.0, dataLength = 2)),
            byteArrayOf(0x00, 0x64),
        )
        assertEquals(100.0, result.value!!, 0.0001)
    }

    @Test
    fun `a zero divisor is treated as absent`() {
        val result = PidConversion.apply(
            record(PidDetails(divisor = 0.0, dataLength = 1)),
            byteArrayOf(0x40),
        )
        assertEquals(64.0, result.value!!, 0.0001)
    }

    @Test
    fun `a short answer is a problem, not a zero`() {
        val result = PidConversion.apply(
            record(PidDetails(multiplier = 0.25, dataLength = 2)),
            byteArrayOf(0x1A),
        )
        assertNull(result.value)
        assertTrue(result.problem!!.contains("2 bytes"))
    }

    @Test
    fun `a signed value is decoded as two's complement when the catalog says so`() {
        val signed = PidConversion.apply(
            record(PidDetails(signed = true, dataLength = 2)),
            byteArrayOf(0xFF.toByte(), 0x9C.toByte()),
        )
        assertEquals(-100.0, signed.value!!, 0.0001)
        val unsigned = PidConversion.apply(
            record(PidDetails(dataLength = 2)),
            byteArrayOf(0xFF.toByte(), 0x9C.toByte()),
        )
        assertEquals(65436.0, unsigned.value!!, 0.0001)
    }

    @Test
    fun `a missing data length uses the whole answer`() {
        val result = PidConversion.apply(record(PidDetails()), byteArrayOf(0x01, 0x02, 0x03))
        assertEquals(0x010203.toDouble(), result.value!!, 0.0)
    }

    @Test
    fun `an unreasonably long value is refused`() {
        val result = PidConversion.apply(record(PidDetails(dataLength = 12)), ByteArray(12))
        assertNull(result.value)
        assertFalse(result.ok)
    }

    @Test
    fun `formatting shows the raw unit code and never a guessed name`() {
        val record = record(PidDetails(multiplier = 0.25, dataLength = 2, unit = 6))
        val result = PidConversion.apply(record, byteArrayOf(0x1A, 0xF8.toByte()))
        assertEquals("1726 (unit 6)", PidConversion.format(result, record))
        assertEquals("1726", PidConversion.format(result, record.copy(details = PidDetails(multiplier = 0.25, dataLength = 2))))
        val failed = PidConversion.Result(null, "unavailable", ByteArray(0))
        assertEquals("unavailable", PidConversion.format(failed, record))
    }

    @Test
    fun `integer helpers round trip the extremes`() {
        assertEquals(0L, PidConversion.unsignedInteger(ByteArray(0)))
        assertEquals(255L, PidConversion.unsignedInteger(byteArrayOf(0xFF.toByte())))
        assertEquals(-128L, PidConversion.signedInteger(byteArrayOf(0x80.toByte())))
        assertEquals(-1L, PidConversion.signedInteger(byteArrayOf(0xFF.toByte(), 0xFF.toByte())))
    }
}
