@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.odeeby.app.diagnostics

import com.odeeby.core.obd.AdapterLink
import com.odeeby.core.obd.AdapterManager
import com.odeeby.core.obd.AdapterSession
import com.odeeby.core.obd.BusFamily
import com.odeeby.core.obd.BusFraming
import com.odeeby.core.obd.CodeMode
import com.odeeby.core.obd.Hex
import com.odeeby.core.obd.LinkState
import com.odeeby.core.obd.ObdDecode
import com.odeeby.core.obd.ObdService
import com.odeeby.core.obd.Protocols
import com.odeeby.core.obd.ReadState
import com.odeeby.core.obd.ResponseAssembler
import com.odeeby.core.simulator.AdapterFraming
import com.odeeby.core.simulator.FakeAdapter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Wire-level regressions. Unscripted vehicle requests return NO DATA, never invented values. */
class DiagnosticContractsTest {
    private class Link(val reply: suspend Link.(String) -> String?) : AdapterLink {
        override val connectionState = MutableStateFlow(LinkState.CONNECTED)
        override val isConnected get() = connectionState.value == LinkState.CONNECTED
        private val input = Channel<ByteArray>(Channel.UNLIMITED)
        val sent = mutableListOf<String>()

        override fun incoming() = input.receiveAsFlow()

        override suspend fun close() {
            connectionState.value = LinkState.DISCONNECTED
        }

        suspend fun emit(text: String) = input.send("$text\r>".encodeToByteArray())

        override suspend fun write(bytes: ByteArray) {
            val text = bytes.decodeToString().trim()
            sent += text
            if (text.startsWith("ATSP")) emit("OK") else reply(text)?.let { emit(it) }
        }
    }

    private suspend fun TestScope.session(link: Link, selector: String = "elm-6"): AdapterSession {
        val session = AdapterSession(link, backgroundScope)
        session.start()
        check(session.selectProtocol(requireNotNull(Protocols.byId(selector))).acknowledged)
        return session
    }

    private fun frames(ecu: String, bytes: ByteArray): String =
        AdapterFraming.canFrames(bytes).joinToString("\r") { "$ecu ${Hex.encode(it)}" }

    private fun vin(ecu: String, value: String) = frames(ecu, Hex.decode("490201") + value.encodeToByteArray())

    @Test
    fun `only a verified empty reply means zero for each code mode`() = runTest {
        val cases = mapOf(
            "NO DATA" to ReadState.NO_DATA,
            "?" to ReadState.UNSUPPORTED,
            "CAN ERROR" to ReadState.ADAPTER_ERROR,
            "7E8 03 7F 03 11" to ReadState.NEGATIVE,
            "7E8 07 43 01" to ReadState.MALFORMED,
            "7E8 02 43 01" to ReadState.MALFORMED,
            "7E8 02 43 00" to ReadState.VERIFIED_EMPTY,
            "7E8 04 43 01 03 01" to ReadState.DATA,
        )
        for ((line, state) in cases) {
            val current = session(
                Link {
                    when (it) {
                        "03" -> line
                        "07" -> "7E8 02 47 00"
                        "0A" -> "7E8 02 4A 00"
                        else -> "NO DATA"
                    }
                },
            )
            val repo = DiagnosticsRepository { ObdService(current) }
            assertEquals("not read", repo.snapshot.value.countLabel(CodeMode.STORED))
            repo.readIdentityAndCodes()
            val scan = repo.snapshot.value
            val result = scan.codeReads.getValue(CodeMode.STORED)
            assertEquals(line, state, result.state)
            assertEquals(line, state == ReadState.VERIFIED_EMPTY, scan.countLabel(CodeMode.STORED) == "0")
            assertEquals("0", scan.countLabel(CodeMode.PENDING))
            assertEquals("0", scan.countLabel(CodeMode.PERMANENT))
            assertEquals(line, result.verifiedCount != null, scan.lastReadAtMs != null)
            if (result.verifiedCount == null) assertNotNull(line, scan.lastReadProblem)
            current.close()
        }
    }

    @Test
    fun `partial positive and truncated replies survive a successful unrelated poll`() = runTest {
        var bad = true
        val current = session(
            Link {
                when (it) {
                    "03" -> "7E8 04 43 01 03 01" + if (bad) "\r7E9 07 43 01" else ""
                    "07" -> "7E8 02 47 00"
                    "0A" -> "7E8 02 4A 00"
                    "010D" -> "7E9 03 41 0D 23"
                    else -> "NO DATA"
                }
            },
        )
        val repo = DiagnosticsRepository { ObdService(current) }
        repo.readIdentityAndCodes()
        val partial = repo.snapshot.value
        val result = partial.codeReads.getValue(CodeMode.STORED)
        assertEquals(ReadState.PARTIAL, result.state)
        assertEquals(setOf("7E8"), result.responders)
        assertEquals("7E9", result.issues.single().ecuId)
        assertEquals("P0301", partial.storedCodes.single().code)
        assertNull(result.verifiedCount)
        assertTrue(partial.countLabel(CodeMode.STORED).contains("partial"))
        repo.readLiveValues(listOf(0x0D))
        assertEquals(35.0, repo.snapshot.value.values[0x0D]?.value)
        assertEquals("7E9", repo.snapshot.value.values[0x0D]?.ecuId)
        assertEquals(partial.lastReadProblem, repo.snapshot.value.lastReadProblem)
        assertNull(repo.snapshot.value.lastReadAtMs)
        bad = false
        repo.readIdentityAndCodes()
        assertNull(repo.snapshot.value.lastReadProblem)
        assertNotNull(repo.snapshot.value.lastReadAtMs)
        current.close()
    }

    @Test
    fun `readiness names the responder and follows the actual list after copy`() = runTest {
        val current = session(Link { if (it == "0101") "7E9 06 41 01 81 07 01 01" else "NO DATA" })
        val repo = DiagnosticsRepository { ObdService(current) }
        repo.readIdentityAndCodes()
        val result = repo.snapshot.value
        assertEquals("7E9", result.readinessEcuId)
        assertTrue(result.milOn == true)
        assertEquals(listOf("Catalyst"), result.incompleteMonitors)
        assertTrue(result.copy(monitors = emptyList()).incompleteMonitors.isEmpty())
        assertNull(result.freezeFrame)
        current.close()
    }

    @Test
    fun `session switch and late completion cannot transfer any evidence`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val a = session(
            Link {
                when (it) {
                    "010C" -> "7E9 04 41 0C 0F A0"
                    "010D" -> "7E9 03 41 0D 23"
                    "0101" -> "7E9 06 41 01 81 07 01 01"
                    "03" -> "7E9 04 43 01 03 01"
                    "0900" -> "7E9 06 49 00 40 00 00 00"
                    "0902" -> vin("7E9", "TESTCAR0000000001")
                    "0105" -> {
                        gate.await()
                        "7E9 03 41 05 82"
                    }
                    else -> "NO DATA"
                }
            },
        )
        val b = session(Link { if (it == "010C") "7E8 04 41 0C 1F 40" else "NO DATA" })
        var current = a
        val repo = DiagnosticsRepository { ObdService(current) }
        repo.readIdentityAndCodes()
        repo.readLiveValues(listOf(0x0C, 0x0D))
        assertEquals("TESTCAR0000000001", repo.snapshot.value.vin)
        assertEquals(35.0, repo.snapshot.value.values[13]?.value)
        assertEquals("P0301", repo.snapshot.value.storedCodes.single().code)
        val oldPoll = async { repo.readLiveValues(listOf(0x0D, 0x05)) }
        runCurrent()
        current = b
        repo.readLiveValues(listOf(0x0C))
        gate.complete(Unit)
        oldPoll.await()
        runCurrent()
        val result = repo.snapshot.value
        assertEquals(b.id, result.sessionId)
        assertEquals(2000.0, result.values[12]?.value)
        assertEquals(setOf(12), result.values.keys)
        assertNull(result.vin)
        assertNull(result.milOn)
        assertTrue(result.storedCodes.isEmpty())
        assertTrue(result.monitors.isEmpty())
        a.close()
        b.close()
    }

    @Test
    fun `clear invalidates a poll even if the provider still returns its original session`() = runTest {
        val current = session(
            Link {
                delay(100)
                "7E8 03 41 0D 23"
            },
        )
        val repo = DiagnosticsRepository { ObdService(current) }
        val old = launch { repo.readLiveValues(listOf(13)) }
        runCurrent()
        repo.clear()
        old.join()
        delay(200)
        assertEquals(DiagnosticsRepository.Snapshot(), repo.snapshot.value)
        current.close()
    }

    @Test
    fun `physical loss immediately invalidates a completed scan without another UI call`() = runTest {
        lateinit var repo: DiagnosticsRepository
        val manager = AdapterManager(backgroundScope, onSessionEnd = { repo.clear() })
        repo = DiagnosticsRepository { manager.currentSession?.let { ObdService(it) } }
        val link = FakeAdapter()
        link.connect()
        check(manager.connect(link))
        repo.refresh()
        assertNotNull(repo.snapshot.value.vin)
        link.dropLink()
        runCurrent()
        assertEquals(DiagnosticsRepository.Snapshot(), repo.snapshot.value)
    }

    @Test
    fun `one failed PID disappears while its neighbour remains current and expires independently`() = runTest {
        var speed = true
        val current = session(
            Link {
                when (it) {
                    "010C" -> "7E8 04 41 0C 1F 40"
                    "010D" -> if (speed) "7E8 03 41 0D 23" else "NO DATA"
                    else -> "NO DATA"
                }
            },
        )
        val repo = DiagnosticsRepository(clock = { testScheduler.currentTime }) { ObdService(current) }
        repo.readLiveValues(listOf(12, 13))
        assertEquals(35.0, repo.snapshot.value.values[13]?.value)
        speed = false
        delay(2_000)
        repo.readLiveValues(listOf(12, 13))
        assertEquals(setOf(12), repo.snapshot.value.values.keys)
        assertTrue(repo.snapshot.value.fresh(8_001).values.isEmpty())
        assertNull(repo.snapshot.value.lastReadAtMs)
        current.close()
    }

    @Test
    fun `silent ECU gets neither a successful timestamp nor a long chain of reads`() = runTest {
        val link = Link { null }
        val current = session(link)
        val repo = DiagnosticsRepository { ObdService(current) }
        repo.refresh()
        assertNull(repo.snapshot.value.lastReadAtMs)
        assertEquals(listOf("ATSP6", "03"), link.sent)
        assertFalse(current.isOpen)
        assertFalse(repo.snapshot.value.reading)
    }

    @Test
    fun `a late RPM response cannot become speed and a coolant echo cannot satisfy speed`() = runTest {
        val scope = backgroundScope
        val current = session(
            Link {
                val link = this
                scope.launch {
                    delay(2_100)
                    link.emit("7E8 04 41 0C 1F 40")
                }
                null
            },
        )
        val repo = DiagnosticsRepository { ObdService(current) }
        repo.readLiveValues()
        delay(200)
        assertNull(repo.snapshot.value.values[13])
        val wrong = session(Link { if (it == "010D") "7E8 03 41 05 82" else "7E8 06 41 00 98 18 00 00" })
        val service = ObdService(wrong)
        assertNull(service.readPid(13))
        assertNull(service.status())
        assertTrue(service.problemFor("010D")?.reason.orEmpty().contains("Wrong"))
        wrong.close()
    }

    @Test
    fun `two modules never contribute fragments to the same VIN and conflicts are visible`() = runTest {
        var reply = vin("7E8", "ABCDEFGH") + "\r" + vin("7E9", "123456789")
        val current = session(Link { if (it == "0900") "7E8 06 49 00 40 00 00 00" else reply })
        val service = ObdService(current)
        assertNull(service.vehicleInfo().vin)
        reply = vin("7E8", "TESTCAR0000000001") + "\r" + vin("7E9", "TESTCAR0000000002")
        assertNull(service.vehicleInfo().vin)
        assertNotNull(service.problemFor("0902"))
        reply = vin("7E8", "TESTCAR0000000001")
        assertEquals("7E8", service.vehicleInfo().vinEcuId)
        assertNull(service.problemFor("0902"))
        current.close()
    }

    @Test
    fun `slow mode 09 retains the VIN and a second scan or poll cannot interleave`() = runTest {
        val link = Link {
            if (it.startsWith("09")) delay(1_100)
            when (it) {
                "0900" -> "7E8 06 49 00 54 40 00 00"
                "0902" -> vin("7E8", "TESTCAR0000000001")
                "0100" -> "7E8 06 41 00 00 08 00 00"
                "010D" -> "7E8 03 41 0D 23"
                else -> "NO DATA"
            }
        }
        val current = session(link)
        val repo = DiagnosticsRepository { ObdService(current) }
        val scan = launch { repo.refresh() }
        runCurrent()
        repo.refresh()
        repo.readLiveValues()
        assertTrue(repo.snapshot.value.reading)
        delay(2_300)
        assertEquals("TESTCAR0000000001", repo.snapshot.value.vin)
        scan.join()
        assertEquals("TESTCAR0000000001", repo.snapshot.value.vin)
        assertTrue(testScheduler.currentTime >= 5_500)
        assertEquals(1, link.sent.count { it == "03" })
        assertEquals(1, link.sent.count { it == "010D" })
        assertFalse("010C" in link.sent)
        assertFalse(repo.snapshot.value.reading)
        current.close()
    }

    @Test
    fun `cancelled legacy identity restores the timeout before the next request`() = runTest {
        fun legacy(payload: String) = Hex.encode(AdapterFraming.legacyFrame("3", 0x10, Hex.decode(payload)))
        val link = Link {
            when (it) {
                "0900" -> legacy("4900C0000000")
                "0901" -> {
                    delay(300)
                    legacy("490105")
                }
                else -> "OK"
            }
        }
        val current = session(link, "elm-3")
        val read = launch { ObdService(current).vehicleInfo() }
        runCurrent()
        assertEquals("0901", link.sent.last())
        read.cancelAndJoin()
        assertEquals(listOf("ATST64", "0901", "ATST32"), link.sent.takeLast(3))
        assertTrue(current.isOpen)
        current.close()
    }

    @Test
    fun `freeze frame cannot combine other ECUs or other frame numbers`() = runTest {
        var cause = "7E8 05 42 02 00 03 01"
        var rpm = "7E9 05 42 0C 00 1F 40"
        val current = session(
            Link {
                when (it) {
                    "020000" -> "7E8 07 42 00 00 40 10 00 00"
                    "020200" -> cause
                    "020C00" -> rpm
                    else -> "NO DATA"
                }
            },
        )
        val service = ObdService(current)
        val frame = requireNotNull(service.freezeFrame())
        assertEquals("7E8", frame.dtc?.ecuId)
        assertTrue(frame.values.isEmpty())
        rpm = "7E8 05 42 0C 01 1F 40"
        assertTrue(requireNotNull(service.freezeFrame()).values.isEmpty())
        rpm = "7E8 05 42 0C 00 1F 40"
        assertEquals(2000.0, service.freezeFrame()?.values?.single()?.value)
        cause = "7E8 05 42 02 01 03 01"
        assertNull(service.freezeFrame())
        current.close()
    }

    @Test
    fun `bitmap selectors do not become values or wrap to page zero`() = runTest {
        val link = Link {
            val response = if (it.startsWith("01")) "41" else "42"
            frames("7E8", Hex.decode(response + it.drop(2) + "00000001"))
        }
        val current = session(link)
        val service = ObdService(current)
        assertTrue(service.supportedPids().isEmpty())
        assertTrue(service.supportedFreezeFramePids().isEmpty())
        for (prefix in listOf("01", "02")) {
            val sent = link.sent.filter { it.startsWith(prefix) }
            assertEquals(8, sent.size)
            assertEquals(8, sent.distinct().size)
            assertTrue(sent.last().startsWith(prefix + "E0"))
        }
        current.close()
    }

    @Test
    fun `mode 06 follows each responding ECU and rejects truncated or mismatched records`() = runTest {
        val current = session(
            Link {
                when (it) {
                    "0600" -> "7E8 06 46 00 80 00 00 01\r7E9 06 46 00 40 00 00 00"
                    "0620" -> "7E8 06 46 20 80 00 00 00\r7E9 06 46 20 40 00 00 00"
                    "0601" -> frames("7E8", Hex.decode("460201090064005000C8"))
                    "0602" -> frames("7E9", Hex.decode("460201090064005000C801"))
                    "0621" -> frames("7E8", Hex.decode("462101090064005000C8"))
                    else -> "NO DATA"
                }
            },
        )
        val service = ObdService(current)
        assertEquals(setOf(1, 2, 0x21), service.supportedMode06Mids())
        assertTrue(service.mode06Tests(1).isEmpty())
        assertTrue(service.mode06Tests(2).isEmpty())
        assertEquals("7E8", service.mode06Tests(0x21).single().ecuId)
        assertNotNull(service.problemFor("0601"))
        assertNotNull(service.problemFor("0602"))
        current.close()
        val short = session(Link { "7E8 01 46" })
        assertTrue(ObdService(short).supportedMode06Mids().isEmpty())
        short.close()
    }

    @Test
    fun `unknown protocol preserves proven CAN and legacy framing in offline captures`() {
        fun legacy(address: Int) = Hex.encode(AdapterFraming.legacyFrame("3", address, Hex.decode("430301")))
        val can = ResponseAssembler.assemble(listOf("7E9 04 43 01 03 01"), BusFamily.UNKNOWN).answers.single()
        assertEquals(BusFraming.CAN, can.framing)
        assertEquals("7E9", can.ecuId)
        assertEquals("P0301", ObdDecode.dtcs(can.payload, can.ecuId, canBus = true).codes.single().code)
        val replies = ResponseAssembler.assemble(listOf(legacy(0x10), legacy(0x18)), BusFamily.UNKNOWN).answers
        assertEquals(listOf("10", "18"), replies.map { it.ecuId })
        for (answer in replies) {
            assertEquals(BusFraming.LEGACY, answer.framing)
            assertEquals("P0301", ObdDecode.dtcs(answer.payload, answer.ecuId, canBus = false).codes.single().code)
        }
    }

    @Test
    fun `live code reads require a known selector before interpreting vehicle data`() = runTest {
        fun legacy(address: Int) = Hex.encode(AdapterFraming.legacyFrame("3", address, Hex.decode("430301")))
        var reply = "7E9 04 43 01 03 01"
        val link = Link { reply }
        val current = session(link, "elm-0")
        val service = ObdService(current)
        val blocked = service.readCodes(CodeMode.STORED)
        assertEquals(ReadState.NOT_READ, blocked.state)
        assertNull(blocked.verifiedCount)
        assertEquals(listOf("ATSP0"), link.sent)
        assertTrue(current.selectProtocol(requireNotNull(Protocols.byId("elm-6"))).acknowledged)
        assertEquals("7E9", service.storedDtcs().single().ecuId)
        reply = legacy(0x10) + "\r" + legacy(0x18)
        assertTrue(current.selectProtocol(requireNotNull(Protocols.byId("elm-3"))).acknowledged)
        assertEquals(listOf("10", "18"), service.storedDtcs().map { it.ecuId })
        current.close()
    }

    @Test
    fun `legacy VIN requires one ordered sequence with the advertised message count`() = runTest {
        fun legacy(payload: String) = Hex.encode(AdapterFraming.legacyFrame("3", 0x10, Hex.decode(payload)))
        val data = ByteArray(3) + "TESTCAR0000000001".encodeToByteArray()
        val lines = data.toList().chunked(4).mapIndexed { index, bytes -> legacy("49020${index + 1}" + Hex.encode(bytes.toByteArray())) }
        var messages = lines
        val current = session(
            Link {
                when (it) {
                    "0900" -> legacy("4900C0000000")
                    "0901" -> legacy("490105")
                    "0902" -> messages.joinToString("\r")
                    else -> "OK"
                }
            },
            "elm-3",
        )
        val service = ObdService(current)
        assertEquals("TESTCAR0000000001", service.vehicleInfo().vin)
        for (invalid in listOf(lines.reversed(), lines.take(4), lines + lines.last())) {
            messages = invalid
            assertNull(service.vehicleInfo().vin)
            assertNotNull(service.problemFor("0902"))
        }
        current.close()
    }

    @Test
    fun `a missing support page and conflicting speeds do not become verified values`() = runTest {
        val current = session(
            Link {
                when (it) {
                    "0100" -> "7E8 06 41 00 00 08 00 01"
                    "0120" -> "7E9 06 41 20 00 00 00 00"
                    "010D" -> "7E8 03 41 0D 23\r7E8 03 41 0D 24"
                    else -> "NO DATA"
                }
            },
        )
        val repo = DiagnosticsRepository { ObdService(current) }
        repo.readIdentityAndCodes()
        repo.readLiveValues(listOf(13))
        assertFalse(repo.snapshot.value.supportVerified)
        assertTrue(repo.snapshot.value.lastReadProblem.orEmpty().contains("Missing continuation page"))
        assertTrue(repo.snapshot.value.values.isEmpty())
        assertTrue(repo.snapshot.value.liveProblem.orEmpty().contains("Conflicting PID replies"))
        current.close()
    }
}
