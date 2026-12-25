package com.odeeby.core.simulator

import com.odeeby.core.obd.AdapterSelfTest
import com.odeeby.core.obd.AdapterSession
import com.odeeby.core.obd.BusFamily
import com.odeeby.core.obd.GateDecision
import com.odeeby.core.obd.ObdService
import com.odeeby.core.obd.Preconditions
import com.odeeby.core.obd.Protocols
import com.odeeby.core.obd.SafetyGate
import com.odeeby.core.obd.SelfTestReport
import com.odeeby.core.obd.WriteRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
        assertTrue(caps.skippedCommands.contains("VTP291"))
        s.close()
    }

    @Test
    fun `init never transmits adapter altering macros`() = runTest {
        val fake = FakeAdapter()
        fake.connect()
        val s = session(fake)
        s.initialize()
        val sent = fake.written.map { it.trim().uppercase() }
        val blocked = listOf("VTFACT", "VTBOOT", "VTBR", "VTIMSP", "VTIIAP", "VTISOSI", "VTP291", "VTISO", "STFA")
        blocked.forEach { command ->
            assertTrue("$command must never be sent during init: $sent", sent.none { it == command })
        }
        // They are still reported, so the handoff document says what was skipped.
        val caps = s.capabilities.value!!
        assertTrue(caps.skippedCommands.containsAll(blocked))
        assertTrue(caps.unsupportedVtCommands.none { it in blocked })
        assertTrue(caps.toText().contains("Commands deliberately skipped:"))
        s.close()
    }

    @Test
    fun `the buffer-size probe sends nothing at all`() = runTest {
        // STBRR is not an STN command (the read-only report is STPBRR, and
        // STBRR matches the blocklisted STBR fragment). The previous code sent
        // it and parsed "no digits" into a silent null, so the "~N bytes"
        // label never had a real number behind it.
        val fake = FakeAdapter()
        fake.connect()
        val s = session(fake)
        s.initialize()
        val sent = fake.written.map { it.trim().uppercase() }
        assertTrue("STBRR must not be sent: $sent", sent.none { it == "STBRR" })
        assertNull("the buffer size is deliberately unknown", s.capabilities.value!!.maxLongRequestBytes)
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
        assertTrue(report.entries.first { it.protocolId == "vt-291" }.note!!.contains("skipped"))
        assertTrue(fake.written.drop(probeStart).none { it == "VTP291" })
        val elmEntries = report.entries.filter { it.protocolId.startsWith("elm-") }
        assertTrue(elmEntries.all { it.selected })
        // Nothing in the self-test may be a write: all probes are read-only.
        val payloads = fake.written.drop(probeStart)
            .filter { it.isNotBlank() && !it.startsWith("AT") && !it.startsWith("ST") && !it.startsWith("VT") }
        val allowedPuts = setOf("0100", "22F190", "0322F190", "CAFE00") + SelfTestReport.CAPTURE_REQUESTS
        assertTrue(
            "unexpected payload: " + payloads.filterNot { it in allowedPuts },
            payloads.all { it in allowedPuts },
        )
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
    fun `selecting automatic protocol redetects the actual bus`() = runTest {
        val fake = FakeAdapter()
        fake.connect()
        val s = session(fake)
        s.initialize()
        s.selectProtocol(Protocols.all.first { it.id == "elm-3" })
        assertEquals(BusFamily.ISO_9141_2, s.activeBus)
        s.selectProtocol(Protocols.all.first { it.id == "elm-0" })
        assertEquals(BusFamily.CAN_11BIT, s.activeBus)
        s.close()
    }

    @Test
    fun `self test restores exact protocol and captures without changing formatting`() = runTest {
        val fake = FakeAdapter()
        fake.connect()
        val s = session(fake)
        s.initialize()
        val previous = Protocols.byId("elm-8")!!
        s.selectProtocol(previous)
        s.sendRaw("ATCAF0")
        val start = fake.written.size
        val report = AdapterSelfTest(s).run(listOf(Protocols.byId("elm-3")!!))
        assertEquals(previous, s.protocol.value)
        assertEquals("8", fake.state.atSp)
        assertEquals(false, fake.state.canAutoFormat)
        assertEquals("8", report.captures.first().state["ATDPN"])
        val writes = fake.written.drop(start)
        assertTrue(writes.indexOf("ATSP8") < writes.lastIndexOf("0100"))
        assertTrue("capture must not change formatting", "ATCAF1" !in writes)
        s.close()
    }

    @Test
    fun `self test restores protocol when progress fails`() = runTest {
        val fake = FakeAdapter()
        fake.connect()
        val s = session(fake)
        s.initialize()
        val previous = Protocols.byId("elm-8")!!
        s.selectProtocol(previous)
        try {
            AdapterSelfTest(s).run(listOf(Protocols.byId("elm-3")!!)) { _, _, _ -> error("progress failed") }
            error("expected failure")
        } catch (e: IllegalStateException) {
            assertEquals("progress failed", e.message)
        }
        assertEquals(previous, s.protocol.value)
        assertEquals("8", fake.state.atSp)
        s.close()
    }

    @Test
    fun `self test restores automatic protocol after cancellation`() = runTest {
        val fake = FakeAdapter()
        fake.connect()
        val s = session(fake)
        s.initialize()
        val job = launch {
            try {
                AdapterSelfTest(s).run(listOf(Protocols.byId("elm-3")!!)) { _, _, _ ->
                    this.cancel(CancellationException("stop sweep"))
                }
            } finally {
                assertEquals("0", fake.state.atSp)
                assertEquals("elm-0", s.protocol.value?.id)
                assertEquals(BusFamily.CAN_11BIT, s.activeBus)
            }
        }
        job.join()
        assertTrue(job.isCancelled)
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

    // Section 4.2: after ATSP0 the adapter is asked what it found.
    @Test
    fun `bus is detected from the ATDPN answer`() = runTest {
        val fake = FakeAdapter(ecuFactory = { selection ->
            listOf(ObdEcu(protocolId = "elm-${selection.atSp.lowercase()}"))
        })
        fake.connect()
        val s = session(fake)
        assertTrue(s.initialize())
        assertEquals(BusFamily.CAN_11BIT, s.activeBus)
        assertEquals("ATDPN=A6", s.busDetectionSource)
        assertTrue(fake.busWrites.contains("0100"))
        s.close()
    }

    @Test
    fun `an explicit protocol fixes the bus without a probe`() = runTest {
        val fake = FakeAdapter()
        fake.connect()
        val s = session(fake)
        s.initialize()
        fake.busWrites.clear()
        s.selectProtocol(Protocols.all.first { it.id == "elm-3" })
        assertEquals(BusFamily.ISO_9141_2, s.activeBus)
        assertTrue("no bus probe may be sent", fake.busWrites.none { it == "0100" })
        s.close()
    }

    @Test
    fun `terminal protocol changes are tracked and routing is restored`() = runTest {
        val fake = FakeAdapter(ecuFactory = { selection ->
            listOf(ObdEcu(protocolId = "elm-${selection.atSp.lowercase()}"))
        })
        fake.connect()
        val s = session(fake)
        s.initialize()
        val start = fake.written.size

        val result = s.sendTerminal("ATSP5")

        assertTrue(result.acknowledged)
        assertEquals("elm-5", s.protocol.value?.id)
        assertEquals(BusFamily.KWP2000, s.activeBus)
        assertTrue("terminal settings must remain for the next terminal read", fake.written.drop(start).none { it == "ATD" })

        val service = ObdService(s)
        val value = service.withExclusiveAccess { service.readPid(0x0C) }

        assertNotNull("the next vehicle read must use the new legacy bus", value)
        val commands = fake.written.drop(start)
        // 7DF means nothing on K-line, so the adapter's own default is restored
        // and the protocol the mechanic picked is selected again.
        assertTrue("ATSH7DF" !in commands)
        assertTrue("ATD" in commands)
        assertTrue("ATH1" in commands)
        assertTrue(commands.lastIndexOf("ATSP5") > commands.indexOf("ATD"))
        assertEquals("elm-5", s.protocol.value?.id)
        s.close()
    }

    @Test
    fun `terminal headers survive terminal reads but reset before vehicle reads`() = runTest {
        val fake = FakeAdapter()
        fake.connect()
        val s = session(fake)
        s.initialize()

        s.sendTerminal("ATSH7E0")
        s.sendTerminal("0100")
        assertEquals("7E0", fake.state.header)

        val service = ObdService(s)
        service.withExclusiveAccess { service.readPid(0x0C) }
        assertEquals("the adapter's own default header is back", null, fake.state.header)
        s.close()
    }

    @Test
    fun `high level operations never overlap`() = runTest {
        val fake = FakeAdapter()
        fake.connect()
        val s = session(fake)
        var active = 0
        var maximum = 0
        val jobs = List(3) {
            launch {
                s.withExclusiveAccess {
                    active++
                    maximum = maxOf(maximum, active)
                    kotlinx.coroutines.delay(20)
                    active--
                }
            }
        }
        jobs.joinAll()
        assertEquals(1, maximum)
        s.close()
    }

    // Section 4.5: the two-ECU fixture keeps its addresses on both buses, so a
    // test can tell the modules apart whether it reads CAN or K-line.
    @Test
    fun `the two ECUs keep their addresses on CAN and on legacy buses`() = runTest {
        val can = FakeAdapter()
        can.connect()
        val canSession = session(can)
        canSession.initialize()
        val canCodes = ObdService(canSession).storedDtcs()
        val canEcus = canCodes.mapNotNull { it.ecuId }.toSet()
        assertEquals(setOf("7E8", "7E9"), canEcus)
        canSession.close()

        val legacy = FakeAdapter()
        legacy.connect()
        val legacySession = session(legacy)
        legacySession.initialize()
        legacySession.selectProtocol(Protocols.all.first { it.id == "elm-3" })
        val legacyCodes = ObdService(legacySession).storedDtcs()
        val legacyEcus = legacyCodes.mapNotNull { it.ecuId }.toSet()
        assertEquals(setOf("10", "18"), legacyEcus)
        legacySession.close()
    }

    // Section 4.7: the long-request probe must not go near the vehicle.
    @Test
    fun `capability probe never sends a padded diagnostic request`() = runTest {
        val fake = FakeAdapter()
        fake.connect()
        val s = session(fake)
        s.initialize()
        val caps = s.capabilities.value!!
        assertTrue(
            "no padded 22F190 may reach the bus: " + fake.busWrites,
            fake.busWrites.none { it.startsWith("22F190") },
        )
        assertEquals(true, caps.longRequestSupported)
        s.close()
    }

    @Test
    fun `no answer leaves the bus unknown`() = runTest {
        // An ECU on a protocol this adapter is not speaking: 0100 gets NO DATA.
        val fake = FakeAdapter(ecuFactory = { listOf(ObdEcu(protocolId = "elm-z")) })
        fake.connect()
        val s = session(fake)
        s.initialize()
        assertEquals(BusFamily.UNKNOWN, s.activeBus)
        assertEquals("no protocol reported", s.busDetectionSource)
        s.close()
    }

    @Test
    fun `an explicit protocol number is accepted by ATDPN parsing`() = runTest {
        val fake = FakeAdapter()
        fake.connect()
        val s = session(fake)
        s.initialize()
        s.selectProtocol(Protocols.all.first { it.id == "elm-5" })
        assertEquals(BusFamily.KWP2000, s.activeBus)
        s.close()
    }

    // Section 6: the report carries the raw lines of each standard read.
    @Test
    fun `self test records the standard reads and the adapter state`() = runTest {
        val fake = FakeAdapter()
        fake.connect()
        val s = session(fake)
        s.initialize()
        val report = AdapterSelfTest(s).run()
        assertEquals(SelfTestReport.CAPTURE_REQUESTS, report.captures.map { it.request })
        val live = report.captures.first { it.request == "010C" }
        assertTrue(
            "010C must have answered: ${live.lines}",
            live.lines.any { it.contains("41 0C") || it.contains("410C") },
        )
        assertEquals("the adapter state is recorded with every read", 2, live.state.size)
        val json = report.toJson()
        assertTrue("the JSON declares its schema version", json.contains("\"schemaVersion\": \"1.1\""))
        assertTrue("the JSON carries the raw capture of each read", json.contains("\"captures\": ["))
        assertTrue("the text report carries the raw lines", report.toText().contains("Raw captures"))
        assertEquals("0", fake.state.atSp)
        assertEquals("elm-0", s.protocol.value?.id)
        s.close()
    }
}
