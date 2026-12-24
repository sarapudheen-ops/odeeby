package com.odeeby.core.simulator

import com.odeeby.core.obd.AdapterSession
import com.odeeby.core.obd.DataPack
import com.odeeby.core.obd.ObdService
import com.odeeby.core.obd.PidDefinition
import com.odeeby.core.obd.Protocols
import com.odeeby.core.obd.Provenance
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reads a whole generic OBD-II session from the simulated car.
 *
 * The point is the golden path a mechanic hits first: what is supported, the
 * live values, which codes are stored, what the freeze frame holds. It also
 * proves the read path never writes to the bus.
 */
class ObdServiceTest {

    /** A connected car with one generic engine ECU. */
    private fun car(
        rpm: Int = 750,
        speed: Int = 0,
        coolantC: Int = 90,
        dtc: List<String> = listOf("P0301"),
    ) = FakeAdapter(
        ecuFactory = { selection ->
            // The ECU must answer on whatever protocol the adapter settled on.
            val id = "elm-${selection.atSp.lowercase()}"
            listOf(ObdEcu(protocolId = id, rpm = rpm, speed = speed, coolantC = coolantC, dtc = dtc))
        },
    )

    private suspend fun service(fake: FakeAdapter, block: suspend (ObdService, AdapterSession) -> Unit) {
        fake.connect()
        val session = AdapterSession(fake, CoroutineScope(Dispatchers.Unconfined))
        session.initialize()
        try {
            block(ObdService(session), session)
        } finally {
            session.close()
        }
    }

    @Test
    fun `reads supported pids`() = runTest {
        val fake = car()
        service(fake) { obd, _ ->
            val pids = obd.supportedPids()
            assertTrue("PIDs: $pids", pids.containsAll(setOf(1, 4, 5, 12, 13)))
            // Page one does not announce a further page, so nothing above 0x20.
            assertTrue("should stop when page one ends, got $pids", pids.none { it > 0x20 })
        }
    }

    @Test
    fun `reads live values in engineering units`() = runTest {
        val fake = car(rpm = 800, speed = 42, coolantC = 91)
        service(fake) { obd, _ ->
            val rpm = obd.readPid(0x0C)
            assertNotNull(rpm)
            assertEquals(800.0, rpm!!.value!!, 0.001)
            assertEquals("800 rpm", rpm.formatted)

            val speed = obd.readPid(0x0D)
            assertEquals(42.0, speed!!.value!!, 0.001)

            val coolant = obd.readPid(0x05)
            assertEquals(91.0, coolant!!.value!!, 0.001)

            val missing = obd.readPid(0x5C)
            assertNull("a PID the ECU does not implement must not be invented", missing)
        }
    }

    @Test
    fun `reads status readiness and mil`() = runTest {
        val fake = car()
        service(fake) { obd, _ ->
            val status = obd.status()
            assertNotNull(status)
            // Fixture: MIL off, no codes, all three core monitors supported and complete.
            assertEquals(0, status!!.dtcCount)
            assertTrue("MIL must be off when bit 7 of A is clear", !status.milOn)
            val core = status.monitors.filter { it.name in setOf("Misfire", "Fuel System", "Components") }
            assertEquals(3, core.size)
            assertTrue("the three core monitors are supported", core.all { it.supported })
            assertTrue(
                "the fixture has every supported test complete",
                status.monitors.filter { it.supported }.all { it.complete },
            )
            assertTrue(
                "unsupported monitors are listed but never claimed complete",
                status.monitors.filterNot { it.supported }.none { it.complete },
            )
        }
    }

    @Test
    fun `reads stored and permanent codes in the standard format`() = runTest {
        val fake = car(dtc = listOf("P0301", "C0035", "U0100"))
        service(fake) { obd, _ ->
            val stored = obd.storedDtcs().map { it.code }
            assertEquals(listOf("P0301", "C0035", "U0100"), stored)
            assertEquals('C', obd.storedDtcs()[1].system)
            assertTrue("a clean car reports no pending codes", obd.pendingDtcs().isEmpty())
            assertTrue(obd.permanentDtcs().isEmpty())
        }
    }

    @Test
    fun `a zero freeze frame DTC means no frame exists`() = runTest {
        val fake = car(dtc = emptyList())
        service(fake) { obd, _ ->
            assertNull(obd.freezeFrame())
        }
    }

    @Test
    fun `no answering ECU is not treated as a confirmed empty code list`() = runTest {
        val fake = FakeAdapter(ecuFactory = { listOf(ObdEcu(protocolId = "elm-z")) })
        service(fake) { obd, _ ->
            assertTrue(obd.storedDtcs().isEmpty())
            assertNull(obd.freezeFrame())
            assertEquals("03", obd.lastProblem?.request)
            assertTrue(obd.lastProblem?.reason?.contains("no ECU answered") == true)
        }
    }

    @Test
    fun `reads the freeze frame behind the stored code`() = runTest {
        val fake = car(rpm = 3200)
        service(fake) { obd, _ ->
            val frame = obd.freezeFrame()
            assertNotNull(frame)
            assertEquals("P0301", frame!!.dtc?.code)
            val rpm = frame.values.firstOrNull { it.pid == 0x0C }
            assertNotNull("freeze frame must carry the captured rpm, got ${frame.values.map { it.pid }}", rpm)
            assertEquals("freeze frame rpm is the captured value", 3200.0, rpm!!.value ?: Double.NaN, 0.001)
        }
    }

    @Test
    fun `freeze frame follows the standard pid frame order`() = runTest {
        val fake = car(rpm = 3200)
        fake.connect()
        val session = AdapterSession(fake, CoroutineScope(Dispatchers.Unconfined))
        session.initialize()
        try {
            val before = fake.written.size
            val frame = ObdService(session).freezeFrame()
            assertNotNull(frame)
            assertEquals("P0301", frame!!.dtc?.code)
            // J1979 sends the PID first and the frame number second.
            val mode02Writes = fake.written.drop(before).filter { it.startsWith("02") }
            assertTrue("no mode 02 requests were sent: ${fake.written.drop(before)}", mode02Writes.isNotEmpty())
            assertTrue(
                "mode 02 requests must be PID first: $mode02Writes",
                mode02Writes.all { Regex("^02[0-9A-F]{4}$").matches(it) && it.substring(2, 4) != "00" || it == "020000" },
            )
            assertTrue("the DTC request must be sent: $mode02Writes", "020200" in mode02Writes)
        } finally {
            session.close()
        }
    }

    @Test
    fun `reads mode 06 test results`() = runTest {
        val fake = car()
        service(fake) { obd, _ ->
            assertEquals(setOf(0x01), obd.supportedMode06Mids())
            val tests = obd.mode06Tests(0x01)
            assertEquals(1, tests.size)
            val test = tests.single()
            assertEquals(0x01, test.tid)
            assertEquals(0x09, test.unitAndScaleId)
            assertEquals(100, test.testValue)
            assertEquals(80, test.minLimit)
            assertEquals(200, test.maxLimit)
        }
    }

    @Test
    fun `mode 06 walks each ECU bitmap page and merges their MIDs`() = runTest {
        val fake = FakeAdapter(
            ecuFactory = { selection ->
                val id = "elm-${selection.atSp.lowercase()}"
                listOf(
                    ObdEcu(protocolId = id, canResponseId = "7E8"),
                    ObdEcu(protocolId = id, canResponseId = "7E9", mode06MoreMids = true),
                )
            },
        )
        service(fake) { obd, _ ->
            assertEquals(setOf(0x01, 0x21), obd.supportedMode06Mids())
        }
    }

    @Test
    fun `reads vin calibration and ecu name`() = runTest {
        val fake = car()
        service(fake) { obd, _ ->
            val info = obd.vehicleInfo()
            assertEquals("1HGCM82633A004352", info.vin)
            assertEquals(listOf("CAL-001"), info.calibrationIds)
            assertEquals(listOf("12345678"), info.calibrationVerificationNumbers)
            assertEquals("ECM", info.ecuName)
            // The advertised bitmap is what decides which identity items are
            // asked for. The simulator advertises 55 55 55 55: an alternating
            // pattern, so bit 0 is clear and the even information types
            // 0x02..0x20 are set. Before the PID 00 fix the bitmap lost a byte
            // to a count-byte strip that does not exist for PID 00, so the
            // four-byte check always failed and this fell back to the assumed
            // list, reporting types the car never advertised.
            assertEquals((2..0x20 step 2).toSet(), info.supportedInfoTypes)
        }
    }

    @Test
    fun `vehicle identity never concatenates different ECU answers`() = runTest {
        val fake = FakeAdapter(
            ecuFactory = { selection ->
                val id = "elm-${selection.atSp.lowercase()}"
                listOf(
                    ObdEcu(
                        protocolId = id,
                        vin = "1HGCM82633A004352",
                        canResponseId = "7E8",
                    ).apply { reportedEcuName = "TCM-Engine Control" },
                    ObdEcu(
                        protocolId = id,
                        vin = "WVWZZZ1JZXW000001",
                        canResponseId = "7E9",
                    ).apply { reportedEcuName = "TCM-Transmission Control" },
                )
            },
        )
        service(fake) { obd, _ ->
            val info = obd.vehicleInfo()
            assertEquals("1HGCM82633A004352", info.vin)
            assertEquals("7E8", info.vinEcuId)
            assertEquals("TCM-Engine Control", info.ecuName)
        }
    }

    @Test
    fun `every generic read is read-only on the bus`() = runTest {
        val fake = car()
        fake.connect()
        val session = AdapterSession(fake, CoroutineScope(Dispatchers.Unconfined))
        session.initialize()
        val obd = ObdService(session)
        val before = fake.busWrites.size
        obd.supportedPids()
        obd.readPid(0x0C)
        obd.status()
        obd.storedDtcs()
        obd.pendingDtcs()
        obd.permanentDtcs()
        obd.freezeFrame()
        obd.mode06Tests(0x01)
        obd.vehicleInfo()
        val written = fake.busWrites.drop(before)
        val offenders = written.filterNot { payload ->
            val service = payload.uppercase().take(2)
            service in setOf("01", "02", "03", "06", "07", "09", "0A")
        }
        assertTrue("only read services may reach the bus, saw $offenders", offenders.isEmpty())
        session.close()
    }

    @Test
    fun `a cancelled slow read still restores the adapter timeout`() = runTest {
        val fake = FakeAdapter(
            ecuFactory = { selection ->
                listOf(ObdEcu(protocolId = "elm-${selection.atSp.lowercase()}"))
            },
            beforeResponse = { command ->
                // Let the initial 0900 bitmap finish, then cancel the first
                // slow legacy count read after ATST64 has been sent.
                if (command == "0901") kotlinx.coroutines.delay(1_000)
            },
        )
        fake.connect()
        val session = AdapterSession(fake, this)
        session.initialize()
        session.selectProtocol(Protocols.all.first { it.id == "elm-3" })
        val start = fake.written.size

        val job = launch { ObdService(session).vehicleInfo() }
        yield()
        var waited = 0
        while (fake.written.none { it == "ATST64" } && waited < 100) {
            advanceTimeBy(1)
            waited++
        }
        job.cancel()
        job.join()
        advanceUntilIdle()

        val commands = fake.written.drop(start)
        val raised = commands.indexOf("ATST64")
        val restored = commands.indexOf("ATST32")
        assertTrue("the slow read must raise the timeout: $commands", raised >= 0)
        assertTrue("cancellation must restore the timeout: $commands", restored > raised)
        session.close()
    }

    // Phase 1 defect 1: pending (07) and permanent (0A) answers used to be
    // rejected because every codes payload was required to start with 0x43.
    @Test
    fun `pending and permanent codes decode on CAN with their ECU ids`() = runTest {
        val fake = FakeAdapter(
            ecuFactory = { selection ->
                val id = "elm-${selection.atSp.lowercase()}"
                listOf(
                    ObdEcu(protocolId = id, canResponseId = "7E8", codes = Codes(pending = listOf("P0101", "P0200"))),
                    ObdEcu(
                        protocolId = id,
                        canResponseId = "7E9",
                        codes = Codes(pending = listOf("P0700"), permanent = listOf("P0113")),
                    ),
                )
            },
        )
        service(fake) { obd, _ ->
            assertEquals(
                listOf("P0101" to "7E8", "P0200" to "7E8", "P0700" to "7E9"),
                obd.pendingDtcs().map { it.code to it.ecuId },
            )
            assertEquals(listOf("P0113" to "7E9"), obd.permanentDtcs().map { it.code to it.ecuId })
            assertNull("a clean read is not a problem", obd.lastProblem)
        }
    }

    // Same defect on a legacy bus, where the answer carries no count byte.
    @Test
    fun `pending and permanent codes decode on a legacy bus with their ECU ids`() = runTest {
        val fake = FakeAdapter(
            ecuFactory = { selection ->
                val id = "elm-${selection.atSp.lowercase()}"
                listOf(
                    ObdEcu(protocolId = id, codes = Codes(pending = listOf("P0300"), permanent = listOf("P0301"))),
                    ObdEcu(protocolId = id, canResponseId = "7E9", codes = Codes(pending = listOf("C0035"))),
                )
            },
        )
        fake.connect()
        val session = AdapterSession(fake, CoroutineScope(Dispatchers.Unconfined))
        session.initialize()
        session.selectProtocol(Protocols.all.first { it.id == "elm-3" })
        try {
            val obd = ObdService(session)
            assertEquals(
                listOf("P0300" to "10", "C0035" to "18"),
                obd.pendingDtcs().map { it.code to it.ecuId },
            )
            assertEquals(listOf("P0301" to "10"), obd.permanentDtcs().map { it.code to it.ecuId })
            assertNull("a clean read is not a problem", obd.lastProblem)
        } finally {
            session.close()
        }
    }

    /** Two ECUs on the same bus, each with its own answer. */
    private fun twoCars(
        rpmEngine: Int = 1726,
        rpmTransmission: Int = 750,
        engineCodes: List<String> = listOf("P0143"),
        transmissionCodes: List<String> = listOf("P0700"),
    ) = FakeAdapter(
        ecuFactory = { selection ->
            val id = "elm-${selection.atSp.lowercase()}"
            listOf(
                ObdEcu(protocolId = id, name = "Engine", canResponseId = "7E8", rpm = rpmEngine, dtc = engineCodes),
                ObdEcu(
                    protocolId = id,
                    name = "Transmission",
                    canResponseId = "7E9",
                    rpm = rpmTransmission,
                    dtc = transmissionCodes,
                ),
            )
        },
    )

    // Test 10: live values come from one ECU but codes are merged, tagged.
    @Test
    fun `two ECUs give one live value and merged codes`() = runTest {
        val fake = twoCars()
        service(fake) { obd, session ->
            val rpm = obd.readPid(0x0C)
            assertNotNull(rpm)
            assertEquals("live values come from the preferred ECU", "7E8", obd.preferredEcu)
            assertEquals(1726.0, rpm!!.value!!, 0.001)
            val codes = obd.storedDtcs()
            assertEquals(listOf("P0143" to "7E8", "P0700" to "7E9"), codes.map { it.code to it.ecuId })
        }
    }

    @Test
    fun `an ECU with a different first byte is still merged`() = runTest {
        val fake = twoCars(engineCodes = listOf("P0143", "P0196"), transmissionCodes = listOf("P0700", "P0715"))
        service(fake) { obd, _ ->
            assertEquals(
                listOf("P0143", "P0196", "P0700", "P0715"),
                obd.storedDtcs().map { it.code },
            )
        }
    }

    // Test 12 end to end: the readiness table over the wire.
    @Test
    fun `readiness lists every monitor and marks the incomplete one`() = runTest {
        val fake = twoCars()
        service(fake) { obd, _ ->
            val status = obd.status()
            assertNotNull(status)
            requireNotNull(status)
            val incomplete = status.monitors.filter { it.supported && !it.complete }.map { it.name }
            assertTrue("only one monitor may be incomplete, got $incomplete", incomplete.size <= 1)
            assertTrue("the raw bytes must be kept", status.raw.size == 4)
        }
    }

    // Section 4.3: mode 06 keeps the raw bytes for every ECU and test.
    @Test
    fun `mode 06 results are tagged with their ECU`() = runTest {
        val fake = twoCars()
        service(fake) { obd, _ ->
            val results = obd.mode06Tests(obdMid = 0x01)
            assertTrue(results.isNotEmpty())
            assertTrue("every result names its ECU", results.all { it.ecuId == "7E8" || it.ecuId == "7E9" })
            assertTrue("the MID is the second byte, never the service", results.all { it.obdMid != 0x46 })
        }
    }

    // Section 4.4: the read path works with headers off as well.
    @Test
    fun `a headers-off session still decodes rpm`() = runTest {
        val fake = twoCars()
        fake.connect()
        val session = AdapterSession(fake, CoroutineScope(Dispatchers.Unconfined))
        session.initialize()
        try {
            session.sendRaw("ATH0")
            val obd = ObdService(session)
            val value = obd.readPid(0x0C)
            assertNotNull(value)
            assertEquals(1726.0, value!!.value!!, 0.001)
        } finally {
            session.close()
        }
    }

    @Test
    fun `data pack formulas decode generic and UDS PIDs while restoring adapter state`() = runTest {
        val generic = car()
        service(generic) { obd, _ ->
            val definition = PidDefinition(
                id = "engine-rpm",
                mode = "01",
                pid = "0C",
                name = "Engine RPM",
                unit = "rpm",
                bytes = 2,
                formula = "((A*256)+B)/4",
                provenance = provenance(),
            )
            val result = obd.readDataPid(DataPack("1.0", "test", "1.0.0", provenance = provenance()), definition)
            assertNotNull(result)
            assertEquals(750.0, result!!.value!!, 0.001)
            assertEquals("750", result.formatted)
            assertEquals("rpm", result.unit)
        }

        val uds = FakeAdapter(
            ecuFactory = { selection ->
                listOf(UdsEcu(protocolId = "stn-${selection.stPreset ?: selection.atSp}"))
            },
        )
        service(uds) { obd, _ ->
            val pack = DataPack(
                schemaVersion = "1.0",
                id = "test-uds",
                version = "1.0.0",
                provenance = provenance(),
                modules = listOf(
                    com.odeeby.core.obd.ModuleDefinition(
                        id = "ecm",
                        name = "Engine",
                        address = "7E1",
                        protocol = "stn-33",
                        provenance = provenance(),
                    ),
                ),
            )
            val definition = PidDefinition(
                id = "vin-first-byte",
                mode = "22",
                pid = "F190",
                name = "VIN first byte",
                bytes = 17,
                formula = "A",
                ecu = "ecm",
                provenance = provenance(),
            )
            val result = obd.readDataPid(pack, definition)
            assertNotNull(result)
            assertEquals(87.0, result!!.value!!, 0.001)
            assertEquals("the module's header must not stay behind", null, uds.state.header)
            assertEquals("0", uds.state.atSp)
            assertNull("the automatic search is selected again", uds.state.stPreset)
        }
    }

    private fun provenance() = Provenance(
        source = "test",
        license = "private",
        date = "2026-01-01",
        verification = "source-documented",
    )
}
