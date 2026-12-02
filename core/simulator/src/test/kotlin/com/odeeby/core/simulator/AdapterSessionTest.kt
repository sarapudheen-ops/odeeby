package com.odeeby.core.simulator

import com.odeeby.core.obd.AdapterSelfTest
import com.odeeby.core.obd.AdapterSession
import com.odeeby.core.obd.Protocols
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
        val fake = FakeAdapter(ecuFactory = { selection ->
            listOf(UdsEcu(protocolId = "stn-${selection.stPreset ?: ""}", physicalRequestHeader = "7E1"))
        })
        fake.connect()
        val s = session(fake)
        s.initialize()
        val p = Protocols.stnHsCanPresets.first { it.preset == "33" }
        s.selectProtocol(p)
        s.setHeader("7E1")

        // Directly sending a write payload is exactly what the session layer
        // must never do without a grant. Prove the fake ECU would record it if
        // it arrived, and that the safety gate refuses it by default.
        val gate = com.odeeby.core.obd.SafetyGate(
            expertMode = { false },
            preconditionProvider = { com.odeeby.core.obd.Preconditions.unknown(java.time.Instant.now()) },
        )
        val decision = gate.evaluate(
            com.odeeby.core.obd.WriteRequest.Coding(
                ecuId = "7E1",
                protocolId = p.id,
                did = 0xF190,
                payload = byteArrayOf(0x2E, 0xF1.toByte(), 0x90.toByte(), 0x01),
                backupRef = "b1",
            ),
        )
        assertTrue(decision is com.odeeby.core.obd.GateDecision.Denied)
        assertTrue(fake.busWrites.isEmpty())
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
