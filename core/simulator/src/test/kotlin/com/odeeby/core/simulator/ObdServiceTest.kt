package com.odeeby.core.simulator

import com.odeeby.core.obd.AdapterSession
import com.odeeby.core.obd.ObdService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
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
            // Fixture A=00 (MIL off, no codes), B=07, C=65.
            assertEquals(0, status!!.dtcCount)
            assertTrue("MIL must be off when bit 7 of A is clear", !status.milOn)
            val misfire = status.monitors.first { it.name == "Misfire" }
            assertTrue(misfire.supported)
            assertTrue("bit 0 of C is clear, so misfire is complete", misfire.complete)
            val fuel = status.monitors.first { it.name == "Fuel system" }
            assertTrue("C has bit 1 set, so fuel is still incomplete", fuel.supported && !fuel.complete)
            val components = status.monitors.first { it.name == "Components" }
            assertTrue(components.supported && components.complete)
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
    fun `reads the freeze frame behind the stored code`() = runTest {
        val fake = car(rpm = 3200)
        service(fake) { obd, _ ->
            val frame = obd.freezeFrame()
            assertNotNull(frame)
            assertEquals("P0301", frame!!.dtc?.code)
            val rpm = frame.values.firstOrNull { it.pid == 0x02 }
            assertNotNull("freeze frame must carry the captured rpm, got ${frame.values.map { it.pid }}", rpm)
            assertEquals("freeze frame rpm is the captured value, not live", 3200.0, rpm!!.value!!, 0.001)
        }
    }

    @Test
    fun `reads mode 06 test results`() = runTest {
        val fake = car()
        service(fake) { obd, _ ->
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
    fun `reads vin calibration and ecu name`() = runTest {
        val fake = car()
        service(fake) { obd, _ ->
            val info = obd.vehicleInfo()
            assertEquals("1HGCM82633A004352", info.vin)
            assertEquals(listOf("CAL-001"), info.calibrationIds)
            assertEquals(listOf("12345678"), info.calibrationVerificationNumbers)
            assertEquals("ECM", info.ecuName)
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
}
