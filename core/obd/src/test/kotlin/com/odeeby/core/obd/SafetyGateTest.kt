package com.odeeby.core.obd

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class SafetyGateTest {

    private val now = Instant.parse("2026-01-01T10:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private fun preconditions(
        voltage: Double? = 12.6,
        ignition: Boolean? = true,
        engineRunning: Boolean? = false,
        stationary: Boolean? = true,
    ): Preconditions = Preconditions(voltage, ignition, engineRunning, stationary, now)

    private fun gate(expert: Boolean = true, confirmed: Boolean = true, preconditions: Preconditions = preconditions()): SafetyGate {
        val g = SafetyGate(
            clock = clock,
            expertMode = { expert },
            preconditionProvider = { preconditions },
        )
        g.setConfirmationHandler { confirmed }
        return g
    }

    private fun clearRequest() = WriteRequest.ClearDtc(
        ecuId = "7E8",
        protocolId = "elm-6",
        payload = byteArrayOf(0x04),
    )

    @Test
    fun `read mode never needs a grant`() = runTest {
        val g = gate()
        assertNull(g.consume("missing", AccessMode.READ, "7E8", byteArrayOf(0x01, 0x00), "elm-6"))
    }

    @Test
    fun `expert mode is required`() = runTest {
        val g = gate(expert = false)
        val decision = g.evaluate(clearRequest())
        assertTrue(decision is GateDecision.Denied)
        assertTrue((decision as GateDecision.Denied).reason.contains("Expert"))
    }

    @Test
    fun `unknown preconditions fail`() = runTest {
        val g = gate(preconditions = Preconditions.unknown(now))
        val decision = g.evaluate(clearRequest())
        assertTrue(decision is GateDecision.Denied)
        assertTrue((decision as GateDecision.Denied).reason.contains("voltage"))
    }

    @Test
    fun `low battery fails`() = runTest {
        val g = gate(preconditions = preconditions(voltage = 11.2))
        assertTrue(g.evaluate(clearRequest()) is GateDecision.Denied)
    }

    @Test
    fun `running engine blocks clear`() = runTest {
        val g = gate(preconditions = preconditions(engineRunning = true))
        val decision = g.evaluate(clearRequest())
        assertTrue(decision is GateDecision.Denied)
        assertTrue((decision as GateDecision.Denied).reason.contains("Engine"))
    }

    @Test
    fun `moving vehicle blocks clear`() = runTest {
        val g = gate(preconditions = preconditions(stationary = false))
        assertTrue(g.evaluate(clearRequest()) is GateDecision.Denied)
    }

    @Test
    fun `confirmation is required`() = runTest {
        val g = gate(confirmed = false)
        assertTrue(g.evaluate(clearRequest()) is GateDecision.Denied)
    }

    @Test
    fun `valid clear produces a one-shot grant`() = runTest {
        val g = gate()
        val decision = g.evaluate(clearRequest())
        assertTrue(decision is GateDecision.Allowed)
        val grant = (decision as GateDecision.Allowed).grant
        assertEquals(AccessMode.CLEAR_DTC, grant.mode)
        assertEquals("7E8", grant.ecuId)

        val consumed = g.consume(grant.id, AccessMode.CLEAR_DTC, "7E8", byteArrayOf(0x04), "elm-6")
        assertNotNull(consumed)
        // One-shot: a second consume of the same grant must fail.
        assertNull(g.consume(grant.id, AccessMode.CLEAR_DTC, "7E8", byteArrayOf(0x04), "elm-6"))
    }

    @Test
    fun `grant is bound to exact bytes`() = runTest {
        val g = gate()
        val grant = (g.evaluate(clearRequest()) as GateDecision.Allowed).grant
        assertNull(g.consume(grant.id, AccessMode.CLEAR_DTC, "7E8", byteArrayOf(0x14, 0xFF.toByte()), "elm-6"))
    }

    @Test
    fun `grant expires after 60 seconds`() = runTest {
        var current = now
        val mutableClock = object : Clock() {
            override fun getZone(): java.time.ZoneId = ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId?): Clock = this
            override fun instant(): Instant = current
        }
        val g = SafetyGate(
            clock = mutableClock,
            expertMode = { true },
            preconditionProvider = { Preconditions(12.6, true, false, true, current) },
        )
        g.setConfirmationHandler { true }
        val grant = (g.evaluate(clearRequest()) as GateDecision.Allowed).grant
        current = now.plusSeconds(61)
        assertNull(g.consume(grant.id, AccessMode.CLEAR_DTC, "7E8", byteArrayOf(0x04), "elm-6"))
        assertTrue(g.activeGrants().isEmpty())
    }

    @Test
    fun `stale preconditions are refused`() = runTest {
        val stale = Preconditions(12.6, true, false, true, now.minusSeconds(30))
        val g = gate(preconditions = stale)
        val decision = g.evaluate(clearRequest())
        assertTrue(decision is GateDecision.Denied)
        assertTrue((decision as GateDecision.Denied).reason.contains("stale"))
    }

    @Test
    fun `identification DIDs are protected except F198 F199`() = runTest {
        val g = gate()
        for (did in 0xF180..0xF19F) {
            val request = WriteRequest.Coding(
                ecuId = "7E1",
                protocolId = "stn-33",
                did = did,
                payload = byteArrayOf(0x2E, (did ushr 8).toByte(), did.toByte(), 0x00),
                backupRef = "backup-1",
            )
            val decision = g.evaluate(request)
            if (did == 0xF198 || did == 0xF199) {
                assertTrue("DID ${Integer.toHexString(did)} should be writable", decision is GateDecision.Allowed)
            } else {
                assertTrue("DID ${Integer.toHexString(did)} must be blocked", decision is GateDecision.Denied)
            }
        }
    }

    @Test
    fun `actuator duration is capped at 120 seconds`() = runTest {
        val g = gate()
        val tooLong = WriteRequest.Actuator("7E1", "stn-33", byteArrayOf(0x2F, 0x01, 0x02, 0x03), 121)
        val zero = WriteRequest.Actuator("7E1", "stn-33", byteArrayOf(0x2F, 0x01, 0x02, 0x03), 0)
        val ok = WriteRequest.Actuator("7E1", "stn-33", byteArrayOf(0x2F, 0x01, 0x02, 0x03), 120)
        assertTrue(g.evaluate(tooLong) is GateDecision.Denied)
        assertTrue(g.evaluate(zero) is GateDecision.Denied)
        assertTrue(g.evaluate(ok) is GateDecision.Allowed)
    }

    @Test
    fun `terminal blocklist blocks adapter-altering commands`() {
        listOf(
            "ATZ", "ATPP 2E SV", "ATPP2ESV", "ATBR1", "STSL", "STSLEEP", "VTFACT", "VTBOOT", "ATWS",
        ).forEach { assertTrue("$it should be blocked", CommandBlocklist.isBlocked(it)) }
    }

    @Test
    fun `terminal blocklist allows reads and diagnostic payloads`() {
        listOf(
            "ATRV", "ATDP", "ATDPN", "ATSH7E0", "ATSP6", "STP51", "VTVERS", "STPRS",
            "0100", "010C", "0902", "22F190", "3E00", "1902FF",
        ).forEach { assertFalse("$it should be allowed", CommandBlocklist.isBlocked(it)) }
        assertTrue("session control is not a read", CommandBlocklist.isBlocked("1003"))
    }

    @Test
    fun `terminal refuses flow-control authoring`() {
        // ATFCSD sets the data bytes the adapter puts on the bus and ATFCSM2/3
        // make it transmit without a request. A "read-only" terminal must not
        // be able to author a frame, whatever the header is.
        listOf("ATFCSD000000", "ATFCSD300000", "ATFCSH7E0", "ATFCSM1", "ATFCSM2", "ATFCSM3").forEach {
            assertTrue("$it should be blocked", CommandBlocklist.isBlocked(it))
        }
        assertTrue(CommandBlocklist.reasonFor("ATFCSM2").contains("Flow-control"))
    }

    @Test
    fun `terminal refuses receive filters and automatic flow-control toggles`() {
        // ATCF specifies raw filter bytes; ATCFC0/1 toggle automatic flow
        // control. Neither is a read, so neither belongs in a read-only tool.
        // The session sends ATCFC1 itself when restoring a neutral bus state.
        listOf("ATCF7E8", "ATCFC0", "ATCFC1", "ATFCR7E8").forEach {
            assertTrue("$it should be blocked", CommandBlocklist.isBlocked(it))
        }
    }

    @Test
    fun `terminal still allows the read-only addressing it needs`() {
        // Dropping ATFCS* must not cost a mechanic the routing commands.
        listOf("ATSH7E0", "ATCRA7E8", "ATSP6", "ATAL", "ATST64", "ATRV").forEach {
            assertFalse("$it should be allowed", CommandBlocklist.isBlocked(it))
        }
    }

    @Test
    fun `terminal blocks state-changing diagnostic payloads`() {
        // Payload to reason; every entry must be refused by the raw terminal.
        val payloads = mapOf(
            "04" to "OBD clear",
            "08" to "OBD test control",
            "14FFFFFF" to "UDS clear DTC",
            "1101" to "ECU reset",
            "2701" to "security access",
            "2800" to "communication control",
            "2EF19801" to "write DID",
            "2F010203" to "input/output control",
            "3101FF00" to "routine control",
            "34001122" to "request download",
            "360102" to "transfer data",
            "8501" to "DTC setting",
            "3B01" to "KWP write",
        )
        payloads.forEach { (payload, reason) ->
            assertTrue("$payload ($reason) should be blocked", CommandBlocklist.isBlocked(payload))
        }
    }

    @Test
    fun `every block has a reason`() {
        assertTrue(CommandBlocklist.reasonFor("ATBR1").contains("Baud"))
        assertTrue(CommandBlocklist.reasonFor("VTFACT").contains("Factory"))
        assertTrue(CommandBlocklist.reasonFor("STSL").contains("Sleep"))
    }

    @Test
    fun `terminal refuses commands that only start like a read`() {
        listOf(
            // STIFI sends a frame, STIP and ATIIA change how a module is woken.
            "STIFI 81", "STIP 4", "ATIIA 13",
            // With a value these change the live bus.
            "STCTR 031A00", "STCSWM 2", "STFAFC", "STFAP 7E8,7FF",
            // These change what the typed bytes mean or who sends them.
            "ATCAF0", "STCAF 1", "STCSEGT 0", "STCFCPA 7E0,7E8", "STPX H:7E0,D:04", "ATPB C001",
            "ATWM 04", "ATRTR", "STPTO 0", "STPTO 00",
        ).forEach { assertTrue("$it should be blocked", CommandBlocklist.isBlocked(it)) }
        assertTrue(CommandBlocklist.reasonFor("STPTO 0").contains("forever"))
        listOf("ATI", "STI", "STIX", "STCTR", "STCTRR", "STCSWM", "STFA", "ATCAF1", "STPTO 100").forEach {
            assertFalse("$it should be allowed", CommandBlocklist.isBlocked(it))
        }
    }

    @Test
    fun `on a raw protocol the second byte is the service`() {
        fun blocked(line: String) = CommandBlocklist.isBlocked(line, rawFrames = true)
        // One byte of payload, service 04: this clears the codes.
        assertFalse(CommandBlocklist.isBlocked("0104"))
        assertTrue(blocked("0104"))
        assertTrue(CommandBlocklist.reasonFor("0104", rawFrames = true).contains("raw frames"))
        assertTrue("clear DTC", blocked("0414FFFFFF"))
        assertTrue("write DID", blocked("052EF19001"))
        assertTrue("first frame of a longer message", blocked("1014221234"))
        assertTrue("fewer bytes than declared", blocked("0322F1"))
        assertTrue("a second meaning behind the message", blocked("0201000414FFFFFF"))
        assertTrue("longer than a CAN frame", blocked("0322F1900000000000"))
        assertFalse(blocked("0322F190"))
        assertFalse(blocked("02 01 00 55 55 55 55 55"))
        assertFalse(blocked("0103"))
        assertFalse("adapter commands are judged as before", blocked("ATRV"))
    }
}
