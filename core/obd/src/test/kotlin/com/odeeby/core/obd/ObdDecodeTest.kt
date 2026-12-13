package com.odeeby.core.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Decoder rules, fed the payloads the assembler produces from real captures.
 *
 * These are the message shapes that differ between CAN and the legacy
 * protocols, plus the standard tables the display depends on.
 */
class ObdDecodeTest {

    // Test 11: `46 01 01 09 00 64 00 50 00 C8`.
    @Test
    fun `mode 06 reports the OBD MID, not the service id`() {
        val payload = Hex.decode("460101090064005000C8")
        val result = ObdDecode.mode06(payload, "7E8").single()
        assertEquals(0x01, result.obdMid)
        assertEquals(0x01, result.tid)
        assertEquals(0x09, result.unitAndScaleId)
        assertEquals(100, result.testValue)
        assertEquals(80, result.minLimit)
        assertEquals(200, result.maxLimit)
        assertEquals("7E8", result.ecuId)
        assertEquals(Hex.encode(payload.copyOfRange(1, 10)), Hex.encode(result.raw))
    }

    @Test
    fun `mode 06 handles several TIDs in one answer`() {
        // CAN sends 46 once, then repeats the MID in every nine-byte record.
        val payload = Hex.decode("460101090064005000C8" + "01020A0064003200C8")
        val results = ObdDecode.mode06(payload, "7E8")
        assertEquals(2, results.size)
        assertEquals(listOf(0x01, 0x01), results.map { it.obdMid })
        assertEquals(listOf(0x01, 0x02), results.map { it.tid })
        assertEquals(listOf(0x09, 0x0A), results.map { it.unitAndScaleId })
        assertEquals(listOf(100, 100), results.map { it.testValue })
        assertEquals(listOf(80, 50), results.map { it.minLimit })
        assertEquals(listOf(200, 200), results.map { it.maxLimit })
    }

    @Test
    fun `mode 06 ignores an incomplete trailing record`() {
        val complete = "460101090064005000C8"
        val results = ObdDecode.mode06(Hex.decode(complete + "01020A0064"), "7E8")
        assertEquals(1, results.size)
        assertEquals(0x01, results.single().tid)
    }

    // Test 12: readiness tables.
    @Test
    fun `readiness reports only the incomplete monitor for a spark engine`() {
        val status = ObdDecode.readiness(Hex.decode("0007E704"))!!
        assertEquals(0, status.dtcCount)
        assertFalse(status.milOn)
        val incomplete = status.monitors.filter { it.supported && !it.complete }.map { it.name }
        assertEquals(listOf("Evaporative System"), incomplete)
        assertTrue("all four raw bytes are kept", status.raw.size == 4)
    }

    @Test
    fun `readiness reports only the incomplete monitor for a diesel`() {
        val status = ObdDecode.readiness(Hex.decode("000FEB40"))!!
        val incomplete = status.monitors.filter { it.supported && !it.complete }.map { it.name }
        assertEquals(listOf("PM Filter"), incomplete)
        assertEquals(
            "spark-only monitors are not listed on a diesel",
            false,
            status.monitors.any { it.name == "Catalyst" },
        )
    }

    @Test
    fun `a diesel with stored codes still decodes a known layout`() {
        // A=0x07 (7 codes). This tripped the removed heuristic: the diesel bit
        // is set, the support bits are clear, and A carries a non-zero count.
        val status = ObdDecode.readiness(Hex.decode("07080000"))!!
        assertFalse(status.milOn)
        assertEquals(7, status.dtcCount)
        assertTrue("the compression-ignition table is in use", status.monitors.none { it.name == "Catalyst" })
        assertTrue("no support bits, so nothing is claimed complete", status.monitors.none { it.complete })
        assertEquals(4, status.raw.size)
    }

    @Test
    fun `byte B high nibble marks the continuous monitors incomplete`() {
        // B = 0x77: all three supported in the low nibble, none complete in
        // the high nibble. A swapped implementation reports all three ready.
        val status = ObdDecode.readiness(Hex.decode("00770000"))!!
        val core = status.monitors.take(3)
        assertEquals(listOf("Misfire", "Fuel System", "Components"), core.map { it.name })
        assertTrue("all three continuous monitors are supported", core.all { it.supported })
        val incomplete = status.monitors.filter { it.supported && !it.complete }.map { it.name }
        assertEquals(listOf("Misfire", "Fuel System", "Components"), incomplete)
    }

    @Test
    fun `byte B low nibble marks support and bit 7 is ignored`() {
        // B = 0x87: reserved bit 7 set, support bits set, ready bits clear.
        val status = ObdDecode.readiness(Hex.decode("00870000"))!!
        val core = status.monitors.take(3)
        assertEquals(listOf("Misfire", "Fuel System", "Components"), core.map { it.name })
        assertTrue("all three continuous monitors are supported", core.all { it.supported })
        assertTrue("bits 4-6 clear means complete", core.all { it.complete })
    }

    @Test
    fun `unsupported continuous monitors are never claimed complete`() {
        val status = ObdDecode.readiness(Hex.decode("00000000"))!!
        assertTrue(status.monitors.none { it.supported })
        assertTrue(status.monitors.none { it.complete })
    }

    @Test
    fun `mil and count decode from the first byte`() {
        val status = ObdDecode.readiness(Hex.decode("83070000"))!!
        assertTrue(status.milOn)
        assertEquals(3, status.dtcCount)
    }

    @Test
    fun `malformed codes answers are reported, not guessed`() {
        val canOdd = ObdDecode.dtcs(Hex.decode("430101"), "7E8", canBus = true)
        assertNotNull(canOdd.malformed)
        val legacyOdd = ObdDecode.dtcs(Hex.decode("430101430102"), "10", canBus = false)
        assertNotNull(legacyOdd.malformed)
        val notCodes = ObdDecode.dtcs(Hex.decode("410C1AF8"), "7E8", canBus = true)
        assertNotNull(notCodes.malformed)
    }

    @Test
    fun `pending and permanent answers decode under their own service id`() {
        // CAN shape: service, count, then whole pairs. 0x0101 is P0101.
        val pending = ObdDecode.dtcs(Hex.decode("47010101"), "7E8", canBus = true, service = 0x47)
        assertEquals(listOf("P0101"), pending.codes.map { it.code })
        assertNull(pending.malformed)
        val permanent = ObdDecode.dtcs(Hex.decode("4A00"), "7E8", canBus = true, service = 0x4A)
        assertEquals(emptyList<String>(), permanent.codes.map { it.code })
        assertNull(permanent.malformed)
        // A legacy ECU with nothing to report answers with the service byte
        // alone, and that is zero codes rather than a malformed answer.
        val quietLegacy = ObdDecode.dtcs(Hex.decode("4A"), "18", canBus = false, service = 0x4A)
        assertTrue(quietLegacy.codes.isEmpty())
        assertNull(quietLegacy.malformed)
    }

    @Test
    fun `a wrong service byte is rejected, not decoded`() {
        // A stored-codes answer is not a pending answer, and vice versa.
        val storedAsPending = ObdDecode.dtcs(Hex.decode("43010101"), "7E8", canBus = true, service = 0x47)
        assertNotNull(storedAsPending.malformed)
        assertTrue(storedAsPending.codes.isEmpty())
        val pendingAsStored = ObdDecode.dtcs(Hex.decode("47010101"), "7E8", canBus = true)
        assertNotNull(pendingAsStored.malformed)
        assertTrue(pendingAsStored.codes.isEmpty())
        val garbage = ObdDecode.dtcs(Hex.decode("480101"), "7E8", canBus = true, service = 0x4A)
        assertNotNull(garbage.malformed)
    }

    @Test
    fun `unused code slots are skipped`() {
        val decoded = ObdDecode.dtcs(Hex.decode("4301014300000000"), "7E8", canBus = true)
        assertEquals(listOf("P0143"), decoded.codes.map { it.code })
        assertNull(decoded.malformed)
    }

    @Test
    fun `CAN code count must match the valid codes in the answer`() {
        val missing = ObdDecode.dtcs(Hex.decode("43020143"), "7E8", canBus = true)
        assertNotNull(missing.malformed)
        assertTrue(missing.codes.isEmpty())

        val extra = ObdDecode.dtcs(Hex.decode("43000143"), "7E8", canBus = true)
        assertNotNull(extra.malformed)
        assertTrue(extra.codes.isEmpty())

        // Count present but no pair bytes at all.
        val truncated = ObdDecode.dtcs(Hex.decode("4301"), "7E8", canBus = true)
        assertNotNull(truncated.malformed)
        assertTrue(truncated.codes.isEmpty())

        val correctlyCounted = ObdDecode.dtcs(Hex.decode("430101430000"), "7E8", canBus = true)
        assertNull(correctlyCounted.malformed)
        assertEquals(listOf("P0143"), correctlyCounted.codes.map { it.code })
    }

    @Test
    fun `VIN must be exactly seventeen alphanumerics`() {
        assertNull(ObdDecode.vin(listOf("1G1JC5444R725236".toByteArray())))
        assertNull(ObdDecode.vin(listOf("1G1JC5444R72523-X".toByteArray())))
        assertEquals("1G1JC5444R7252367", ObdDecode.vin(listOf("1G1JC5444R7252367".toByteArray())))
    }

    @Test
    fun `VIN padding is stripped`() {
        val padded = byteArrayOf(0, 0, 0) + "1G1JC5444R7252367".toByteArray()
        assertEquals("1G1JC5444R7252367", ObdDecode.vin(listOf(padded)))
    }

    @Test
    fun `calibration ids are sixteen byte items with NULs trimmed`() {
        val bytes = "CAL-001".toByteArray() + ByteArray(9) + "CAL-002".toByteArray() + ByteArray(9)
        assertEquals(listOf("CAL-001", "CAL-002"), ObdDecode.calibrationIds(listOf(bytes)))
    }

    @Test
    fun `calibration verification numbers are four byte hex`() {
        assertEquals(
            listOf("12345678", "9ABCDEF0"),
            ObdDecode.calibrationVerificationNumbers(
                listOf(byteArrayOf(0x12, 0x34, 0x56, 0x78, 0x9A.toByte(), 0xBC.toByte(), 0xDE.toByte(), 0xF0.toByte())),
            ),
        )
    }

    @Test
    fun `ecu name removes fixed field NUL padding`() {
        assertEquals("ECM", ObdDecode.ecuName(listOf("ECM".toByteArray() + ByteArray(2))))
        val padded = "TCM".toByteArray() + byteArrayOf(0) + "-EngineControl".toByteArray() + ByteArray(3)
        assertEquals("TCM-EngineControl", ObdDecode.ecuName(listOf(padded)))
    }

    @Test
    fun `mode 09 PID 00 keeps all four bitmap bytes`() {
        // PID 00 reports the supported-information-type bitmap and, unlike the
        // data PIDs, carries no item-count byte: "49 00" is followed by the
        // four bitmap bytes directly. Stripping a count byte here left three
        // bytes, so the caller's ">= 4" check always failed and every vehicle
        // fell back to the assumed type list.
        val payload = Hex.decode("49002A000000")
        val bitmap = ObdDecode.mode09Items(payload, 0x00)
        assertNotNull(bitmap)
        assertEquals("2A000000", Hex.encode(bitmap!!))
    }

    @Test
    fun `mode 09 data PIDs still strip the item count`() {
        // VIN carries "<service> <pid> <count> <data>", so the count byte is
        // not data and the existing behaviour must not change.
        val payload = Hex.decode("490205314731")
        assertEquals("314731", Hex.encode(ObdDecode.mode09Items(payload, 0x02)!!))
    }

    @Test
    fun `echo stripping keeps only the data bytes`() {
        val payload = Hex.decode("410C1AF8")
        assertEquals("1AF8", Hex.encode(ObdDecode.stripEcho(payload, 2)!!))
        assertNull(ObdDecode.stripEcho(Hex.decode("410C"), 2))
    }
}
