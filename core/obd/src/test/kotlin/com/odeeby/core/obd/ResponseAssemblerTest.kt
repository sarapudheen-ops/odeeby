package com.odeeby.core.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Captures use real adapter output; tests marked "sanitized" replace only
 * vehicle-identifying text while preserving the captured frame bytes and layout.
 *
 * The old AdapterLine tests fed the parser a shape no real adapter produces
 * with headers on (`7E8 41 0C 1A F8`, no PCI byte). These use the real shapes:
 * a CAN id, the ISO-TP PCI byte(s), the data and the padding.
 */
class ResponseAssemblerTest {

    private fun can(vararg lines: String) =
        ResponseAssembler.assemble(lines.toList(), BusFamily.CAN_11BIT)

    private fun hex(answer: EcuAnswer) = Hex.encode(answer.payload)

    // Test 1: `7E8 04 41 0C 1A F8` decodes to 1726 rpm.
    @Test
    fun `single CAN frame carries a live value`() {
        val response = can("7E8 04 41 0C 1A F8")
        assertEquals(1, response.answers.size)
        assertEquals("7E8", response.answers[0].ecuId)
        assertEquals("410C1AF8", hex(response.answers[0]))
        val value = ObdPids.decode(0x0C, response.answers[0].payload.copyOfRange(2, 4))
        assertEquals(1726.0, value!!.value!!, 0.001)
    }

    // Test 2: the supported-PID bitmap and its "more pages" announcement.
    @Test
    fun `supported pid bitmap announces the next page`() {
        val response = can("7E8 06 41 00 BE 3F A8 13")
        val answer = response.answers.single()
        assertEquals(0x41, answer.payload[0].toInt() and 0xFF)
        val mask = ((answer.payload[2].toInt() and 0xFF) shl 24) or
            ((answer.payload[3].toInt() and 0xFF) shl 16) or
            ((answer.payload[4].toInt() and 0xFF) shl 8) or
            (answer.payload[5].toInt() and 0xFF)
        val expected = setOf(
            0x01, 0x03, 0x04, 0x05, 0x06, 0x07, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F,
            0x10, 0x11, 0x13, 0x15, 0x1C, 0x1F, 0x20,
        )
        assertEquals(expected, ObdPids.supportedPids(0x00, mask).toSet())
        assertTrue("bit 0 announces the next page", mask and 1 != 0)
    }

    @Test
    fun `supported pid pages match the Car Scanner capture`() {
        // Verbatim generic-OBD responses from the user's Car Scanner log.
        // Both ECUs advertise pages 00, 20 and 40 with different capabilities.
        val first = can(
            "7E9 06 41 00 98 18 80 01",
            "7E8 06 41 00 BE 3E A8 13",
        )
        val second = can(
            "7E9 06 41 20 00 18 00 01",
            "7E8 06 41 20 80 05 A0 11",
        )
        val third = can(
            "7E9 06 41 40 E0 80 00 00",
            "7E8 06 41 40 FE D0 04 00",
        )
        assertEquals(listOf("7E9", "7E8"), first.answers.map { it.ecuId })

        fun supported(ecu: String): Set<Int> = listOf(first, second, third).flatMapIndexed { page, response ->
            val answer = response.answers.single { it.ecuId == ecu }
            val mask = ((answer.payload[2].toInt() and 0xFF) shl 24) or
                ((answer.payload[3].toInt() and 0xFF) shl 16) or
                ((answer.payload[4].toInt() and 0xFF) shl 8) or
                (answer.payload[5].toInt() and 0xFF)
            ObdPids.supportedPids(page * 0x20, mask)
        }.toSet()

        assertEquals(
            setOf(0x01, 0x04, 0x05, 0x0C, 0x0D, 0x11, 0x20, 0x2C, 0x2D, 0x40, 0x41, 0x42, 0x43, 0x49),
            supported("7E9"),
        )
        assertEquals(
            setOf(
                0x01, 0x03, 0x04, 0x05, 0x06, 0x07, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x11,
                0x13, 0x15, 0x1C, 0x1F, 0x20, 0x21, 0x2E, 0x30, 0x31, 0x33, 0x3C, 0x40,
                0x41, 0x42, 0x43, 0x44, 0x45, 0x46, 0x47, 0x49, 0x4A, 0x4C, 0x56,
            ),
            supported("7E8"),
        )
    }

    // Test 3: a CAN codes answer with a count byte.
    @Test
    fun `CAN codes answer carries a count byte`() {
        val response = can("7E8 06 43 02 01 43 01 96")
        val decoded = ObdDecode.dtcs(response.answers.single().payload, "7E8", canBus = true)
        assertNull(decoded.malformed)
        assertEquals(listOf("P0143", "P0196"), decoded.codes.map { it.code })
    }

    // Test 4: four codes over a first and a consecutive frame.
    @Test
    fun `four codes span two ISO-TP frames`() {
        val response = can("7E8 10 0A 43 04 01 43 01 96", "7E8 21 02 34 04 20 00 00 00")
        assertEquals(1, response.answers.size)
        assertEquals("43040143019602340420", hex(response.answers[0]))
        val decoded = ObdDecode.dtcs(response.answers[0].payload, "7E8", canBus = true)
        assertEquals(listOf("P0143", "P0196", "P0234", "P0420"), decoded.codes.map { it.code })
    }

    // Test 5: the three-frame VIN capture.
    @Test
    fun `VIN arrives as three ISO-TP frames`() {
        val response = can(
            "7E8 10 14 49 02 01 31 47 31",
            "7E8 21 4A 43 35 34 34 34 52",
            "7E8 22 37 32 35 32 33 36 37",
        )
        val answer = response.answers.single()
        val item = ObdDecode.mode09Items(answer.payload, 0x02)
        assertNotNull(item)
        assertEquals("1G1JC5444R7252367", ObdDecode.vin(listOf(item!!)))
    }

    // Test 6: one line per legacy protocol, with its check byte.
    @Test
    fun `legacy frames decode to their live values`() {
        val kwp = ResponseAssembler.assemble(listOf("84 F1 10 41 0C 5F 40 71"), BusFamily.KWP2000)
        val iso = ResponseAssembler.assemble(listOf("48 6B 10 41 0C 5F 40 AF"), BusFamily.ISO_9141_2)
        val pwm = ResponseAssembler.assemble(listOf("41 6B 10 41 0C 00 00 DC"), BusFamily.J1850_PWM)
        assertEquals("10", kwp.answers.single().ecuId)
        assertEquals("10", iso.answers.single().ecuId)
        assertEquals("410C5F40", Hex.encode(kwp.answers.single().payload))
        assertEquals("410C5F40", Hex.encode(iso.answers.single().payload))
        assertEquals(6096.0, rpmOf(kwp.answers.single()), 0.001)
        assertEquals(6096.0, rpmOf(iso.answers.single()), 0.001)
        assertEquals(0.0, rpmOf(pwm.answers.single()), 0.001)
    }

    private fun rpmOf(answer: EcuAnswer): Double {
        val value = ObdPids.decode(0x0C, answer.payload.copyOfRange(2, 4))
        return value!!.value!!
    }

    // Test 7: two J1850 PWM messages, no count byte.
    @Test
    fun `legacy codes answers have no count byte`() {
        val response = ResponseAssembler.assemble(
            listOf(
                "41 6B 10 43 01 00 02 00 03 00 43",
                "41 6B 10 43 43 00 82 00 C1 00 11",
            ),
            BusFamily.J1850_PWM,
        )
        val codes = response.answers.flatMap {
            ObdDecode.dtcs(it.payload, it.ecuId, canBus = false).codes
        }.map { it.code }
        assertEquals(listOf("P0100", "P0200", "P0300", "C0300", "B0200", "U0100"), codes)
    }

    // Test 8: the five J1850 PWM VIN lines.
    @Test
    fun `legacy VIN arrives as numbered messages`() {
        val response = ResponseAssembler.assemble(
            listOf(
                "41 6B 10 49 02 01 00 00 00 31 2F",
                "41 6B 10 49 02 02 47 31 4A 43 1D",
                "41 6B 10 49 02 03 35 34 34 34 EC",
                "41 6B 10 49 02 04 52 37 32 35 E9",
                "41 6B 10 49 02 05 32 33 36 37 4C",
            ),
            BusFamily.J1850_PWM,
        )
        assertEquals(5, response.answers.size)
        val chunks = response.answers.mapNotNull { ObdDecode.mode09Items(it.payload, 0x02) }
        assertEquals("1G1JC5444R7252367", ObdDecode.vin(chunks))
    }

    // Test 9: a wrong check byte is rejected with a reason, never repaired.
    @Test
    fun `wrong check byte is rejected with a reason`() {
        val response = ResponseAssembler.assemble(
            listOf("48 6B 10 41 0C 5F 40 AE"),
            BusFamily.ISO_9141_2,
        )
        assertTrue("no answer may be produced", response.answers.isEmpty())
        assertEquals(1, response.rejected.size)
        assertEquals("check byte AE, expected AF", response.rejected.single().reason)
    }

    // Test 10 (assembly half): two ECUs keep their own answers and ISO-TP state.
    @Test
    fun `two ECUs keep separate answers`() {
        val response = can("7E8 04 41 0C 1A F8", "7E9 04 41 0C 0B B8")
        assertEquals(2, response.answers.size)
        assertEquals("7E8", response.answers[0].ecuId)
        assertEquals("410C1AF8", hex(response.answers[0]))
        assertEquals("7E9", response.answers[1].ecuId)
        assertEquals("410C0BB8", hex(response.answers[1]))
        val codes = can(
            "7E8 06 43 01 01 43 00 00",
            "7E9 06 43 01 07 00 00 00",
        ).answers.map { answer ->
            ObdDecode.dtcs(answer.payload, answer.ecuId, canBus = true).codes.map { it.code to it.ecuId }
        }
        assertEquals(listOf("P0143" to "7E8"), codes[0])
        assertEquals(listOf("P0700" to "7E9"), codes[1])
    }

    // Test 11 (assembly half): the mode 06 payload keeps its raw bytes.
    @Test
    fun `mode 06 payload is carried whole`() {
        val response = can("7E8 0A 46 01 01 09 00 64 00 50 00 C8")
        val answer = response.answers.single()
        assertEquals("460101090064005000C8", hex(answer))
    }

    @Test
    fun `status words are reported, never treated as data`() {
        val response = can("NO DATA")
        assertTrue(response.answers.isEmpty())
        assertEquals("NO DATA", response.status.single().text)
        val error = can("CAN ERROR")
        assertTrue(error.answers.isEmpty())
        assertEquals("CAN ERROR", error.status.single().text)
        assertTrue(can("BUS INIT: ...ERROR").answers.isEmpty())
        assertEquals("?", can("?").status.single().text)
    }

    @Test
    fun `STN auto-format with headers off reassembles the segments`() {
        val response = can(
            "014",
            "0: 49 02 01 31 47 31",
            "1: 4A 43 35 34 34 34 52",
            "2: 37 32 35 32 33 36 37",
        )
        val answer = response.answers.single()
        val item = ObdDecode.mode09Items(answer.payload, 0x02)!!
        assertEquals("1G1JC5444R7252367", ObdDecode.vin(listOf(item)))
    }

    @Test
    fun `29-bit CAN ids are grouped per ECU`() {
        val response = ResponseAssembler.assemble(
            listOf("18DAF110 04 41 0C 1A F8", "18DAF118 04 41 0C 0B B8"),
            BusFamily.CAN_29BIT,
        )
        assertEquals(listOf("18DAF110", "18DAF118"), response.answers.map { it.ecuId })
    }

    @Test
    fun `a sequence error rejects the whole message`() {
        val response = can("7E8 10 0A 43 04 01 43 01 96", "7E8 22 02 34 04 20 00 00 00")
        assertTrue(response.answers.isEmpty())
        assertTrue(
            "reason: ${response.rejected}",
            response.rejected.any { it.reason?.contains("Sequence error") == true },
        )
    }

    @Test
    fun `a frame after a complete message is not appended`() {
        val response = can("7E8 04 41 0C 1A F8", "7E8 21 00 00 00 00 00 00")
        assertEquals(1, response.answers.size)
        assertEquals("410C1AF8", hex(response.answers[0]))
        assertTrue(response.rejected.isNotEmpty())
    }

    @Test
    fun `a new frame does not hide an incomplete previous message`() {
        val response = can("7E8 10 0A 43 04 01 43 01 96", "7E8 04 41 0C 1A F8")
        assertEquals(1, response.answers.size)
        assertEquals("410C1AF8", hex(response.answers.single()))
        assertTrue(response.rejected.any { it.reason == "incomplete multi-frame message" })
    }

    @Test
    fun `unknown bus still strips bare CAN ISO-TP framing`() {
        val response = ResponseAssembler.assemble(listOf("04410C1AF8"), BusFamily.UNKNOWN)
        assertEquals("410C1AF8", hex(response.answers.single()))
        assertTrue(response.rejected.isEmpty())
    }

    @Test
    fun `identical answers from one ECU are reported once`() {
        val response = can("7E8 04 41 0C 1A F8", "7E8 04 41 0C 1A F8")
        assertEquals(1, response.answers.size)
    }

    @Test
    fun `J1850 VPW uses CRC and not the K-line byte sum`() {
        val response = ResponseAssembler.assemble(
            listOf("48 6B 10 41 0C 1A F8 B2"),
            BusFamily.J1850_VPW,
        )
        assertEquals(1, response.answers.size)
        assertEquals("410C1AF8", hex(response.answers.single()))
    }

    @Test
    fun `unknown bus keeps the legacy shape heuristic`() {
        val iso = ResponseAssembler.assemble(
            listOf("48 6B 10 41 0C 5F 40 AF"),
            BusFamily.UNKNOWN,
        )
        val pwm = ResponseAssembler.assemble(
            listOf("41 6B 10 41 0C 00 00 DC"),
            BusFamily.UNKNOWN,
        )
        assertEquals(1, iso.answers.size)
        assertEquals("410C5F40", hex(iso.answers.single()))
        assertEquals("10", iso.answers.single().ecuId)
        assertEquals(1, pwm.answers.size)
        assertEquals("410C0000", hex(pwm.answers.single()))
    }

    @Test
    fun `real vLinker DTC captures preserve their count and ECU`() {
        val stored = can("7E9024300", "7E8024300")
        assertEquals(listOf("4300", "4300"), stored.answers.map(::hex))

        val pending = can("7E9024700", "7E80447010118")
        val decoded = pending.answers.map {
            ObdDecode.dtcs(it.payload, it.ecuId, canBus = true, service = 0x47)
        }
        assertEquals(emptyList<String>(), decoded[0].codes.map { it.code })
        assertEquals(listOf("P0118"), decoded[1].codes.map { it.code })
        assertEquals("7E8", decoded[1].codes.single().ecuId)
        assertTrue(decoded.all { it.malformed == null })
    }

    @Test
    fun `sanitized real vLinker VIN capture reassembles without identifying data`() {
        val response = can(
            "7E81014490201575657",
            "7E8215A5A5A314A5A58",
            "7E82257303030303031",
        )
        val answer = response.answers.single()
        val item = ObdDecode.mode09Items(answer.payload, 0x02)!!
        assertEquals("WVWZZZ1JZXW000001", ObdDecode.vin(listOf(item)))
        assertEquals("7E8", answer.ecuId)
    }

    @Test
    fun `real vLinker ECU names are separate records with NUL padding`() {
        val responses = listOf(
            listOf(
                "7E91017490A0154434D",
                "7E921002D5472616E73",
                "7E9226D69734374726C",
                "7E923000000AAAAAAAA",
            ),
            listOf(
                "7E81017490A0145434D",
                "7E821002D456E67696E",
                "7E82265436F6E74726F",
                "7E8236C000000000000",
            ),
        ).map { lines -> can(*lines.toTypedArray()).answers.single() }
        val names = responses.map { answer ->
            val item = ObdDecode.mode09Items(answer.payload, 0x0A)!!
            ObdDecode.ecuName(listOf(item))
        }
        assertEquals(listOf("TCM-TransmisCtrl", "ECM-EngineControl"), names)
    }

    @Test
    fun `bus family is mapped from the ATDPN answer`() {
        assertEquals(BusFamily.J1850_PWM, busFamilyOfDpn("A1"))
        assertEquals(BusFamily.J1850_VPW, busFamilyOfDpn("A2"))
        assertEquals(BusFamily.ISO_9141_2, busFamilyOfDpn("A3"))
        assertEquals(BusFamily.KWP2000, busFamilyOfDpn("A4"))
        assertEquals(BusFamily.KWP2000, busFamilyOfDpn("A5"))
        assertEquals(BusFamily.CAN_11BIT, busFamilyOfDpn("A6"))
        assertEquals(BusFamily.CAN_29BIT, busFamilyOfDpn("A7"))
        assertEquals(BusFamily.CAN_11BIT, busFamilyOfDpn("A8"))
        assertEquals(BusFamily.CAN_29BIT, busFamilyOfDpn("A9"))
        assertEquals(BusFamily.J1939, busFamilyOfDpn("AA"))
        assertEquals("a lone A is protocol A picked by hand, not a prefix", BusFamily.J1939, busFamilyOfDpn("A"))
        assertEquals(BusFamily.CAN_11BIT, busFamilyOfDpn("6"))
        assertEquals(BusFamily.UNKNOWN, busFamilyOfDpn("A0"))
        assertEquals(BusFamily.UNKNOWN, busFamilyOfDpn("AUTO"))
        assertTrue(isNoProtocol("A0"))
        assertTrue(isNoProtocol("AUTO"))
    }

    @Test
    fun `the protocol number drops only the automatic prefix`() {
        assertEquals("6", protocolNumberOfDpn("A6"))
        assertEquals("A", protocolNumberOfDpn("AA"))
        assertEquals("A", protocolNumberOfDpn(" a "))
        assertEquals("0", protocolNumberOfDpn("A0"))
        assertEquals("", protocolNumberOfDpn(""))
    }

    @Test
    fun `each bus has its own functional header`() {
        assertEquals("7DF", BusFamily.CAN_11BIT.functionalHeader)
        assertEquals("DB33F1", BusFamily.CAN_29BIT.functionalHeader)
        assertEquals("686AF1", BusFamily.ISO_9141_2.functionalHeader)
        assertEquals("686AF1", BusFamily.J1850_VPW.functionalHeader)
        assertEquals("616AF1", BusFamily.J1850_PWM.functionalHeader)
        assertEquals("C233F1", BusFamily.KWP2000.functionalHeader)
        assertEquals("none is known, so none may be sent", null, BusFamily.UNKNOWN.functionalHeader)
    }

    @Test
    fun `adapter complaints are told apart from silence and progress`() {
        fun fault(vararg lines: String) = ResponseAssembler.assemble(lines.toList(), BusFamily.CAN_11BIT).adapterFault
        assertEquals(null, fault("SEARCHING...", "7E8 02 43 00"))
        assertEquals(null, fault("NO DATA"))
        assertEquals(null, fault("BUS INIT: ...OK", "NO DATA"))
        assertEquals("CAN ERROR", fault("CAN ERROR"))
        assertEquals("BUFFER FULL", fault("7E8 02 43 00", "BUFFER FULL"))
        assertEquals("BUS INIT: ...ERROR", fault("BUS INIT: ...ERROR"))
    }
}
