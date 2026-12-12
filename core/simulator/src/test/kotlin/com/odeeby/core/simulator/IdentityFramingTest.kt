package com.odeeby.core.simulator

import com.odeeby.core.obd.AdapterSession
import com.odeeby.core.obd.BusFamily
import com.odeeby.core.obd.CommandQueue
import com.odeeby.core.obd.Hex
import com.odeeby.core.obd.ObdService
import com.odeeby.core.obd.Protocols
import com.odeeby.core.obd.ResponseAssembler
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentityFramingTest {
    @Test
    fun `CAN and legacy return one complete identity rather than joined modules`() = runTest {
        val fake = FakeAdapter()
        fake.connect()
        val session = AdapterSession(fake, backgroundScope)
        check(session.initialize())
        for (id in listOf("elm-6", "elm-7", "elm-8", "elm-9", "elm-1", "elm-2", "elm-3", "elm-4", "elm-5")) {
            check(session.selectProtocol(requireNotNull(Protocols.byId(id))).acknowledged)
            val service = ObdService(session)
            val info = service.vehicleInfo()
            assertEquals(id, "1HGCM82633A004352", info.vin)
            assertEquals(id, "ECM", info.ecuName)
            assertEquals(id, listOf("CAL-001"), info.calibrationIds)
            assertEquals(id, listOf("12345678"), info.calibrationVerificationNumbers)
            assertEquals(id, 750.0, service.readPid(12)?.value)
            assertEquals(id, 200, fake.state.timeoutMs)
        }
        session.close()
    }

    @Test
    fun `VPW check and headerless STN segments match independent known bytes`() {
        val vpw = AdapterFraming.legacyFrame("2", 0x10, Hex.decode("410C1AF8"))
        assertEquals("486B10410C1AF8B2", Hex.encode(vpw))
        val vin = Hex.decode("490201") + "1G1JC5444R7252367".encodeToByteArray()
        assertEquals(listOf("014", "0: 490201314731", "1: 4A433534343452", "2: 37323532333637"), AdapterFraming.stnSegments(vin))
    }

    @Test
    fun `ST queries reach the command handler and extended selectors use two distinct 29-bit IDs`() = runTest {
        val fake = FakeAdapter(supportedVtCommands = emptySet())
        fake.connect()
        val session = AdapterSession(fake, backgroundScope)
        check(session.initialize())
        val capabilities = requireNotNull(session.capabilities.value)
        assertEquals("STN2100", capabilities.stnDevice)
        assertEquals("5.6.20", capabilities.stnFirmware)
        assertTrue(capabilities.supportedStCommands.containsAll(listOf("STI", "STDI", "STVR", "STSN")))
        assertTrue(capabilities.supportedVtCommands.isEmpty())
        check(session.selectProtocol(requireNotNull(Protocols.byId("elm-7"))).acknowledged)
        assertEquals(listOf("18DAF110", "18DAF118"), ObdService(session).storedDtcs().map { it.ecuId })
        session.close()
    }

    @Test
    fun `explicitly simulated VT selector supersedes ST without inventing a successful OBD reply`() = runTest {
        val fake = FakeAdapter(supportedVtCommands = setOf("VTP291"))
        fake.connect()
        val queue = CommandQueue(fake, backgroundScope)
        queue.start()
        assertTrue(queue.send("STP33").acknowledged)
        assertTrue(queue.send("VTP291").acknowledged)
        assertNull(fake.state.stPreset)
        assertEquals("291", fake.state.vtPreset)
        assertEquals("NO DATA", queue.send("0100").firstLine)
        assertTrue(queue.send("ATSP0").acknowledged)
        assertNull(fake.state.vtPreset)
        queue.close()
    }

    @Test
    fun `headerless single ECU VIN and long responses use unframed segments`() = runTest {
        val fake = FakeAdapter(ecuFactory = { listOf(ObdEcu(protocolId = "elm-0")) })
        fake.connect()
        val session = AdapterSession(fake, backgroundScope)
        check(session.initialize())
        fake.write("ATH0\r".encodeToByteArray())
        assertEquals("1HGCM82633A004352", ObdService(session).vehicleInfo().vin)
        session.close()
        val bytes = ByteArray(4095) { it.toByte() }
        val response = ResponseAssembler.assemble(AdapterFraming.stnSegments(bytes), BusFamily.CAN_11BIT)
        assertArrayEquals(bytes, response.answers.single().payload)
    }
}
