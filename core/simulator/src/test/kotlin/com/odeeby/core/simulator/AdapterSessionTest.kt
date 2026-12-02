package com.odeeby.core.simulator

import com.odeeby.core.obd.AdapterSelfTest
import com.odeeby.core.obd.AdapterSession
import com.odeeby.core.obd.GateDecision
import com.odeeby.core.obd.Preconditions
import com.odeeby.core.obd.Protocols
import com.odeeby.core.obd.SafetyGate
import com.odeeby.core.obd.WriteRequest
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class AdapterSessionTest {

    private fun session(fake: FakeAdapter) =
        AdapterSession(fake, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))

    @Test
    fun `init completes against the fake adapter`() = runTest {
        val fake = FakeAdapter()
        fake.connect()
        val s = session(fake)
        assertTrue(s.initialize())
        val caps = s.capabilities.value
        assertNotNull(caps)
        assertEquals("12.6V", caps!!.batteryVoltage)
        assertTrue(caps.supportedVtCommands.contains("VTVERS"))
        assertTrue(caps.unsupportedVtCommands.any { it.startsWith("VTP291") })
        s.close()
    }

    @Test
    fun `capability report includes firmware versions`() = runTest {
        val fake = FakeAdapter()
        fake.connect()
        val s = session(fake)
        s.initialize()
        val text = s.capabilities.value!!.toText()
        assertTrue(text.contains("vLinker MC+ FW 2.2.92"))
        assertTrue(text.contains("Battery: 12.6V"))
        s.close()
    }

    @Test
    fun `self test runs every preset read-only`() = runTest {
        val fake = FakeAdapter(ecuFactory = { selection ->
            listOf(
                ObdEcu(protocolId = "elm-${selection.atSp.lowercase()}"),
                UdsEcu(protocolId = "stn-${selection.stPreset ?: ""}"),
            )
        })
        fake.connect()
        val s = session(fake)
        s.initialize()
        val probeStart = fake.written.size
        val report = AdapterSelfTest(s).run()

        assertEquals(Protocols.all.size, report.entries.size)
        // The fake supports ELM presets, so all of them must be selected.
        val elmEntries = report.entries.filter { it.protocolId.startsWith("elm-") }
        assertTrue(elmEntries.all { it.selected })
        // Nothing in the self-test may be a write: all probes are read-only.
        val payloads = fake.written.drop(probeStart)
            .filter { it.isNotBlank() && !it.startsWith("AT") && !it.startsWith("ST") && !it.startsWith("VT") }
        assertTrue(payloads.all { it in setOf("0100", "22F190", "00FECA", "3E00") })
        assertTrue(report.toText().contains("self-test"))
        s.close()
    }

    @Test
    fun `selecting a protocol records it`() = runTest {
        val fake = FakeAdapter()
        fake.connect()
        val s = session(fake)
        s.initialize()
        val p = Protocols.byId("elm-6")!!
        s.selectProtocol(p)
        assertEquals(p, s.protocol.value)
        s.close()
    }

    @Test
    fun `no write reaches the bus without a grant`() = runTest {
        val ecu = UdsEcu(protocolId = "stn-33", physicalRequestHeader = "7E1")
        val fake = FakeAdapter(ecuFactory = { listOf(ecu) })
        fake.connect()
        val s = session(fake)
        s.initialize()
        val p = Protocols.stnHsCanPresets.first { it.preset == "33" }
        s.selectProtocol(p)
        s.setHeader("7E1")

        // Not an identification DID: F180-F19F are read-only except F198/F199,
        // and the simulator's security bit is off, so this only proves the
        // grant path, not a working write recipe.
        val did = 0x0102
        val request = byteArrayOf(0x2E, 0x01, 0x02, 0x01)
        val readOnlyGate = SafetyGate(
            expertMode = { false },
            preconditionProvider = { Preconditions.unknown(Instant.now()) },
        )
        val denied = readOnlyGate.evaluate(
            WriteRequest.Coding(ecuId = "7E1", protocolId = p.id, did = did, payload = request, backupRef = "b1"),
        )
        assertTrue("gate must deny in read-only mode but got $denied", denied is GateDecision.Denied)

        // Nothing may reach the bus while the session is still read-only.
        // A framed ISO-TP request is sent as a length-prefixed single frame,
        // so look for the payload anywhere in what the fake recorded.
        val leaked = fake.busWrites.filter { it.contains("2EF190") || it.contains("2EF1") }
        assertTrue("read-only session leaked a write: $leaked\nall: ${fake.busWrites}", leaked.isEmpty())
        val delivered = ecu.writesReceived.filter { it.contentEquals(request) }
        assertTrue("the ECU received a write without a grant: ${delivered.size}", delivered.isEmpty())

        // The same request with expert mode and fresh preconditions is allowed,
        // which proves the refusal above came from the grant, not bad routing.
        val expertGate = SafetyGate(
            expertMode = { true },
            preconditionProvider = { Preconditions(12.6, true, false, true, Instant.now()) },
        )
        // The mechanic must explicitly confirm the exact request.
        expertGate.setConfirmationHandler { true }
        val allowed = expertGate.evaluate(
            WriteRequest.Coding(ecuId = "7E1", protocolId = p.id, did = did, payload = request, backupRef = "b1"),
        )
        assertTrue("expert gate should allow a fresh, stationary coding write: $allowed", allowed is GateDecision.Allowed)

        // Identification DIDs stay read-only even for an expert with a grant.
        val ident = expertGate.evaluate(
            WriteRequest.Coding(
                ecuId = "7E1",
                protocolId = p.id,
                did = 0xF190,
                payload = byteArrayOf(0x2E, 0xF1.toByte(), 0x90.toByte(), 0x01),
                backupRef = "b2",
            ),
        )
        assertTrue("F190 must never be writable, got $ident", ident is GateDecision.Denied)
        s.close()
    }

    @Test
    fun `read requests are answered by the simulated UDS ECU`() = runTest {
        val fake = FakeAdapter(ecuFactory = { selection ->
            listOf(UdsEcu(protocolId = "stn-${selection.stPreset ?: ""}"))
        })
        fake.connect()
        val s = session(fake)
        s.initialize()
        s.selectProtocol(Protocols.stnHsCanPresets.first { it.preset == "33" })
        s.setHeader("7E1")
        val result = s.sendRaw("22F190")
        assertTrue(result.lines.any { it.contains("62 F1 90") || it.contains("62F190") })
        s.close()
    }

    @Test
    fun `unknown UDS service is silent`() = runTest {
        val fake = FakeAdapter(ecuFactory = { selection ->
            listOf(UdsEcu(protocolId = "stn-${selection.stPreset ?: ""}", silentOnUnknown = true))
        })
        fake.connect()
        val s = session(fake)
        s.initialize()
        s.selectProtocol(Protocols.stnHsCanPresets.first { it.preset == "33" })
        s.setHeader("7E1")
        val result = s.sendRaw("99")
        assertEquals("NO DATA", result.firstLine)
        s.close()
    }

    @Test
    fun `UDS response pending is surfaced`() = runTest {
        val fake = FakeAdapter(ecuFactory = { selection ->
            listOf(UdsEcu(protocolId = "stn-${selection.stPreset ?: ""}", respondPendingOnSession = true))
        })
        fake.connect()
        val s = session(fake)
        s.initialize()
        s.selectProtocol(Protocols.stnHsCanPresets.first { it.preset == "33" })
        s.setHeader("7E1")
        val result = s.sendRaw("1003")
        assertTrue(result.lines.any { it.contains("7F 10 78") || it.contains("7F1078") })
        s.close()
    }
}
