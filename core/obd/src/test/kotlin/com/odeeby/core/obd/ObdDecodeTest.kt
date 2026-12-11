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
        assertEquals(Hex.encode(payload.copyOfRange(2, 10)), Hex.encode(result.raw))
    }

    @Test
    fun `mode 06 handles several TIDs in one answer`() {
        val payload = Hex.decode("460101090064005000C8" + "020A0064003200C8")
        val results = ObdDecode.mode06(payload, "7E8")
        assertEquals(2, results.size)
        assertEquals(listOf(0x01, 0x02), results.map { it.tid })
        assertEquals(listOf(0x09, 0x0A), results.map { it.unitAndScaleId })
    }

    // Test 12: readiness tables.
    @Test
    fun `readiness reports only the incomplete monitor for a spark engine`() {
        // C=0xE7 supports Catalyst, Heated Catalyst, Evap, O2 Sensor, O2
        // Sensor Heater and EGR/VVT; D=0x04 marks only Evap incomplete, and
        // byte B marks the three continuous monitors incomplete.
        val status = ObdDecode.readiness(Hex.decode("0007E704"))!!
        assertTrue(status.layoutKnown)
        assertEquals(0, status.dtcCount)
        assertFalse(status.milOn)
        val incomplete = status.monitors.filter { it.supported && !it.complete }.map { it.name }
        assertEquals(
            listOf("Misfire", "Fuel System", "Components", "Evaporative System"),
            incomplete,
        )
        assertTrue("all four raw bytes are kept", status.raw.size == 4)
    }

    @Test
    fun `readiness reports only the incomplete monitor for a diesel`() {
        val status = ObdDecode.readiness(Hex.decode("000FEB40"))!!
        assertTrue("diesel bit is set in B", status.layoutKnown)
        val incomplete = status.monitors.filter { it.supported && !it.complete }.map { it.name }
        assertEquals(listOf("Misfire", "Fuel System", "Components", "PM Filter"), incomplete)
        assertEquals(
            "spark-only monitors are not listed on a diesel",
            false,
            status.monitors.any { it.name == "Catalyst" },
        )
    }

    @Test
    fun `bits 4 to 6 of byte B do not affect completeness`() {
        val status = ObdDecode.readiness(Hex.decode("00700000"))!!
        val core = status.monitors.filter { it.name in setOf("Misfire", "Fuel System", "Components") }
        assertEquals(3, core.size)
        assertTrue("the three continuous monitors are supported", core.all { it.supported })
        assertTrue("bits 6-4 of B must not mark them incomplete", core.all { it.complete })
        assertEquals(emptyList<String>(), status.monitors.filter { it.supported && !it.complete }.map { it.name })
    }

    @Test
    fun `B with all three incomplete flags set is not reported ready`() {
        val status = ObdDecode.readiness(Hex.decode("80070000"))!!
        assertTrue(status.milOn)
        assertEquals(0, status.dtcCount)
        val core = status.monitors.filter { it.name in setOf("Misfire", "Fuel System", "Components") }
        assertEquals(3, core.size)
        assertTrue("the three continuous monitors are supported", core.all { it.supported })
        assertTrue("none of them may be complete", core.none { it.complete })
    }

    @Test
    fun `readiness treats a four byte payload as a known layout`() {
        // B=0x08: compression engine, bits 0-2 clear, so all three continuous
        // monitors are complete. The heuristic that used to reject this layout
        // is gone: a four-byte payload is always a known layout.
        val status = ObdDecode.readiness(Hex.decode("07080000"))!!
        assertTrue(status.layoutKnown)
        assertFalse(status.milOn)
        assertEquals(7, status.dtcCount)
        val core = status.monitors.filter { it.name in setOf("Misfire", "Fuel System", "Components") }
        assertTrue("B=0x08 has bits 0-2 clear", core.all { it.complete })
        assertTrue("the compression engine table is in use", core.all { it.supported })
        assertTrue(
            "no spark-only Catalyst monitor on a compression engine",
            status.monitors.none { it.name == "Catalyst" },
        )
        assertEquals(4, status.raw.size)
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
        val pending = ObdDecode.dtcs(Hex.decode("47020101"), "7E8", canBus = true, service = 0x47)
        assertEquals(listOf("P0101"), pending.codes.map { it.code })
        assertNull(pending.malformed)
        val permanent = ObdDecode.dtcs(Hex.decode("4A020000"), "7E8", canBus = true, service = 0x4A)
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
        val storedAsPending = ObdDecode.dtcs(Hex.decode("43020101"), "7E8", canBus = true, service = 0x47)
        assertNotNull(storedAsPending.malformed)
        assertTrue(storedAsPending.codes.isEmpty())
        val pendingAsStored = ObdDecode.dtcs(Hex.decode("47020101"), "7E8", canBus = true)
        assertNotNull(pendingAsStored.malformed)
        assertTrue(pendingAsStored.codes.isEmpty())
        val garbage = ObdDecode.dtcs(Hex.decode("480101"), "7E8", canBus = true, service = 0x4A)
        assertNotNull(garbage.malformed)
    }

    @Test
    fun `unused code slots are skipped`() {
        val decoded = ObdDecode.dtcs(Hex.decode("4304014300000000"), "7E8", canBus = true)
        assertEquals(listOf("P0143"), decoded.codes.map { it.code })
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
    fun `ecu name trims trailing NULs`() {
        assertEquals("ECM", ObdDecode.ecuName(listOf("ECM".toByteArray() + ByteArray(2))))
    }

    @Test
    fun `echo stripping keeps only the data bytes`() {
        val payload = Hex.decode("410C1AF8")
        assertEquals("1AF8", Hex.encode(ObdDecode.stripEcho(payload, 2)!!))
        assertNull(ObdDecode.stripEcho(Hex.decode("410C"), 2))
    }
}
