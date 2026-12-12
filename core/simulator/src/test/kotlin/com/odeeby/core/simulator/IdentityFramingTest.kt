package com.odeeby.core.simulator

import com.odeeby.core.obd.AdapterSession
import com.odeeby.core.obd.Hex
import com.odeeby.core.obd.ObdService
import com.odeeby.core.obd.Protocols
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class IdentityFramingTest {
    @Test
    fun `CAN and legacy return one complete identity rather than joined modules`() = runTest {
        val fake = FakeAdapter()
        fake.connect()
        val session = AdapterSession(fake, backgroundScope)
        check(session.initialize())
        for (id in listOf("elm-6", "elm-1", "elm-2", "elm-3", "elm-5")) {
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
}
