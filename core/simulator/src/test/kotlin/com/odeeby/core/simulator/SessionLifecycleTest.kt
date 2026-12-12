@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.odeeby.core.simulator

import com.odeeby.core.obd.AdapterLink
import com.odeeby.core.obd.AdapterManager
import com.odeeby.core.obd.AdapterSelfTest
import com.odeeby.core.obd.AdapterSession
import com.odeeby.core.obd.BusFamily
import com.odeeby.core.obd.CodeMode
import com.odeeby.core.obd.LinkState
import com.odeeby.core.obd.ObdService
import com.odeeby.core.obd.Protocols
import com.odeeby.core.obd.ReadState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionLifecycleTest {
    /** Only the specified bytes are intercepted; everything else uses the real simulator. */
    private class Link(val adapter: FakeAdapter = FakeAdapter()) : AdapterLink by adapter {
        var intercept: suspend (String) -> Boolean = { false }
        val sent = mutableListOf<String>()

        init {
            adapter.connect()
        }

        override suspend fun write(bytes: ByteArray) {
            val text = bytes.decodeToString().trim()
            sent.add(text)
            if (!intercept(text)) adapter.write(bytes)
        }

        // ATI returns the injected deviceId verbatim, under the normal prompt.
        suspend fun substitute(): Boolean {
            adapter.write("ATI\r".encodeToByteArray())
            return true
        }

        suspend fun refuse(): Boolean {
            adapter.write("ATINVALID\r".encodeToByteArray())
            return true
        }
    }

    private fun preset(id: String) = requireNotNull(Protocols.byId(id))

    @Test
    fun `refusal of any mandatory setting stops setup without sending a vehicle probe`() = runTest {
        for (setting in listOf("ATH1", "ATSP0", "ATCAF1")) {
            val link = Link()
            link.intercept = { it == setting && link.refuse() }
            val manager = AdapterManager(backgroundScope)
            assertFalse(manager.connect(link))
            assertEquals(setting, link.sent.last())
            assertTrue(link.adapter.busWrites.isEmpty())
            assertNull(manager.currentSession)
            assertFalse(link.isConnected)
        }
    }

    @Test
    fun `loss during setup cannot finish connected even after required commands succeeded`() = runTest {
        for (step in listOf("ATZ", "ATH1", "ATSP0", "ATCAF1", "ATI", "0100", "ATDPN", "ATAL")) {
            val link = Link()
            link.intercept = {
                if (it == step) {
                    link.adapter.dropLink()
                    yield()
                }
                it == step
            }
            val manager = AdapterManager(backgroundScope)
            assertFalse(step, manager.connect(link))
            runCurrent()
            assertEquals(step, link.sent.last())
            assertFalse(step, manager.state.value.link == LinkState.CONNECTED)
            assertNull(manager.currentSession)
            assertNull(manager.state.value.voltage)
            assertNull(manager.state.value.capabilities)
        }
    }

    @Test
    fun `a superseded connection cannot close or overwrite its successor`() = runTest {
        val first = Link()
        val next = Link()
        val waiting = CompletableDeferred<Unit>()
        first.intercept = {
            if (it == "ATI") waiting.await()
            false
        }
        val manager = AdapterManager(backgroundScope)
        val initial = async { manager.connect(first) }
        runCurrent()
        assertNull(manager.currentSession)
        val originalId = manager.state.value.sessionId
        assertTrue(manager.connect(next))
        waiting.complete(Unit)
        runCurrent()
        assertFalse(initial.await())
        assertFalse(first.isConnected)
        assertTrue(next.isConnected)
        assertTrue(manager.currentSession?.id != originalId)
        assertEquals(LinkState.CONNECTED, manager.state.value.link)
        assertEquals("A6", manager.state.value.capabilities?.protocolNumber)
        manager.disconnect()
        assertFalse(next.isConnected)
    }

    @Test
    fun `cancelled setup and physical loss both release the generation`() = runTest {
        val manager = AdapterManager(backgroundScope)
        val link = Link()
        link.intercept = { CompletableDeferred<Boolean>().await() }
        val attempt = launch { manager.connect(link) }
        runCurrent()
        attempt.cancelAndJoin()
        assertFalse(link.isConnected)
        assertNull(manager.currentSession)
        val replacement = Link()
        assertTrue(manager.connect(replacement))
        replacement.intercept = { it == "ATRV" && replacement.refuse() }
        assertNull(manager.refreshVoltage())
        assertNull(manager.state.value.voltage)
        replacement.adapter.dropLink()
        runCurrent()
        assertNull(manager.currentSession)
        assertNull(manager.state.value.capabilities)
    }

    @Test
    fun `self-test restores exact selector and the automatic negotiation before capture`() = runTest {
        for (id in listOf("elm-0", "elm-8", "elm-9", "elm-5", "stn-33")) {
            val link = Link()
            val session = AdapterSession(link, backgroundScope)
            assertTrue(session.initialize())
            if (id != "elm-0") assertTrue(session.selectProtocol(preset(id)).acknowledged)
            val before = link.adapter.state
            val bus = session.activeBus
            val report = AdapterSelfTest(session).run(listOf(preset("elm-1")))
            assertEquals(id, before, link.adapter.state)
            assertEquals(id, session.protocol.value?.id)
            assertEquals(bus, session.activeBus)
            if (id == "elm-0") assertTrue(report.captures.all { it.state["ATDPN"] == "A6" })
            session.close()
        }
    }

    @Test
    fun `a progress error restores but a refused restore closes without capture`() = runTest {
        val link = Link()
        val session = AdapterSession(link, backgroundScope)
        session.initialize()
        session.selectProtocol(preset("elm-8"))
        val test = AdapterSelfTest(session)
        val protocols = listOf(preset("elm-1"))
        val callbackError = runCatching { test.run(protocols) { _, _, _ -> error("interrupt") } }
        assertEquals("interrupt", callbackError.exceptionOrNull()?.message)
        assertEquals("8", link.adapter.state.atSp)
        link.intercept = { it == "ATSP8" && link.refuse() }
        assertTrue(runCatching { test.run(protocols) }.isFailure)
        assertFalse(link.isConnected)
        assertFalse("010C" in link.sent)
    }

    @Test
    fun `live and terminal reads wait until the sweep and all captures finish`() = runTest {
        val link = Link()
        val session = AdapterSession(link, backgroundScope)
        session.initialize()
        val wait = CompletableDeferred<Unit>()
        link.intercept = {
            if (it == "ATSP1") wait.await()
            false
        }
        val test = async { AdapterSelfTest(session).run(listOf(preset("elm-1"))) }
        runCurrent()
        val live = async { ObdService(session).readPid(0x0D) }
        val terminal = async { session.sendRaw("ATRV") }
        runCurrent()
        assertEquals("ATSP1", link.sent.last())
        wait.complete(Unit)
        assertTrue(test.await().captures.isNotEmpty())
        assertNotNull(live.await())
        assertEquals("12.6V", terminal.await().firstLine)
        assertEquals(listOf("090A", "010D", "ATRV"), link.sent.takeLast(3))
        assertEquals(BusFamily.CAN_11BIT, session.activeBus)
        session.close()
    }

    @Test
    fun `self-test aborts on loss and never executes unknown vendor macros`() = runTest {
        val link = Link()
        val manager = AdapterManager(backgroundScope)
        assertTrue(manager.connect(link))
        val report = manager.runSelfTest()
        assertNotNull(report)
        val automatic = requireNotNull(report).entries.single { it.protocolId == "elm-0" }
        assertEquals("A6", automatic.atdpn)
        assertTrue(automatic.probe.answered)
        assertEquals(1, link.sent.count { it == "STP51" })
        assertTrue(link.sent.none { it.startsWith("VT") && it != "VTVERS" })
        link.intercept = {
            if (it == "ATSP1") link.adapter.dropLink()
            it == "ATSP1"
        }
        assertNull(manager.runSelfTest(listOf(preset("elm-1"))))
        assertFalse(manager.state.value.selfTestRunning)
        assertEquals("ATSP1", link.sent.last())
    }

    @Test
    fun `vehicle traffic requires an acknowledged OBD selector even outside the UI`() = runTest {
        val link = Link()
        val session = AdapterSession(link, backgroundScope)
        session.start()
        assertTrue(session.sendRaw("010C").cancelled)
        assertNull(ObdService(session).readPid(0x0C))
        assertTrue(link.sent.isEmpty())
        assertTrue(session.sendRaw("ATI").completed)
        for (id in listOf("elm-a", "elm-b", "elm-c", "stn-31", "stn-32", "stn-51", "stn-61")) {
            assertTrue(session.selectProtocol(preset(id)).acknowledged)
            assertTrue(session.sendRaw("010C").cancelled)
            assertTrue(session.sendRaw("22F190").cancelled)
            assertNull(ObdService(session).readPid(0x0C))
        }
        assertTrue(link.adapter.busWrites.isEmpty())
        session.close()
    }

    @Test
    fun `an ambiguous or malformed voltage cannot authorize the sweep`() = runTest {
        for (answer in listOf("12.6V\r10.5V", "12.6V\rERROR", "1.26E1V", "12.6fV")) {
            val link = Link(FakeAdapter(deviceId = answer))
            val manager = AdapterManager(backgroundScope)
            assertTrue(manager.connect(link))
            link.sent.clear()
            link.intercept = { it == "ATRV" && link.substitute() }
            assertNull(answer, manager.refreshVoltage())
            assertNull(answer, manager.runSelfTest(listOf(preset("elm-1"))))
            assertEquals(answer, listOf("ATRV", "ATRV"), link.sent)
            manager.disconnect()
        }
    }

    @Test
    fun `a changed automatic selector retires the session before the next capture`() = runTest {
        // A8 and A6 are both CAN 11-bit. Equal framing does not imply equal bit rate.
        for (reply in listOf("A8", "AA", "AB", "A6\rERROR")) {
            val link = Link(FakeAdapter(deviceId = reply))
            val session = AdapterSession(link, backgroundScope)
            assertTrue(session.initialize())
            link.sent.clear()
            var reads = 0
            link.intercept = { it == "ATDPN" && ++reads == 4 && link.substitute() }
            // Start, restore, first capture, then a different selector before RPM.
            assertTrue(reply, runCatching { AdapterSelfTest(session).run(emptyList()) }.isFailure)
            assertFalse(reply, session.isOpen)
            assertEquals(reply, "ATDPN", link.sent.last())
            assertFalse(reply, "010C" in link.sent)
        }
    }

    @Test
    fun `a non OBD auto result cannot be used for a sweep or standard capture`() = runTest {
        for (dpn in listOf("AA", "AB", "AC")) {
            val link = Link(FakeAdapter(deviceId = dpn))
            link.intercept = { it == "ATDPN" && link.substitute() }
            val session = AdapterSession(link, backgroundScope)
            assertTrue(session.initialize())
            link.sent.clear()
            assertTrue(session.sendRaw("010C").cancelled)
            assertTrue(dpn, runCatching { AdapterSelfTest(session).run(listOf(preset("elm-1"))) }.isFailure)
            assertTrue(dpn, link.sent.none { it.startsWith("ATSP") || it.first().isDigit() })
            session.close()
        }
    }

    @Test
    fun `conflicting protocol evidence suppresses the probe on the affected preset`() = runTest {
        val link = Link(FakeAdapter(deviceId = "7\rERROR"))
        val session = AdapterSession(link, backgroundScope)
        assertTrue(session.initialize())
        link.sent.clear()
        link.intercept = { it == "ATDPN" && link.adapter.state.atSp == "7" && link.substitute() }
        val report = AdapterSelfTest(session).run(listOf(preset("elm-7")))
        assertEquals("none", report.entries.single().probe.kind)
        assertFalse("0100" in link.sent.takeWhile { it != "ATSP0" })
        assertTrue(session.isOpen)
        session.close()
    }

    @Test
    fun `abandoning a configuration change never leaves the previous routing available`() = runTest {
        val link = Link()
        val session = AdapterSession(link, backgroundScope)
        assertTrue(session.initialize())
        link.sent.clear()
        link.intercept = { text ->
            if (text == "ATSP7") CompletableDeferred<Unit>().await()
            false
        }
        val change = launch { session.selectProtocol(preset("elm-7")) }
        runCurrent()
        assertEquals(listOf("ATSP7"), link.sent)
        change.cancelAndJoin()
        assertFalse(session.isOpen)
        assertTrue(session.sendRaw("010C").cancelled)
        assertEquals(listOf("ATSP7"), link.sent)
    }

    @Test
    fun `automatic selection needs one verified OBD protocol before any further vehicle traffic`() = runTest {
        for (answer in listOf("A6\rA8", "A6\rERROR", "?", "0", "A0", "6", "invalid")) {
            val link = Link(FakeAdapter(deviceId = answer))
            link.intercept = { it == "ATDPN" && link.substitute() }
            val session = AdapterSession(link, backgroundScope)
            assertTrue(session.initialize())
            link.sent.clear()
            // The adapter itself is still usable; a bus frame is not a safe fallback.
            assertTrue(session.sendRaw("ATRV").completed)
            assertTrue(answer, session.sendRaw("010C").cancelled)
            val service = ObdService(session)
            assertNull(answer, service.readPid(0x0C))
            val codes = service.readCodes(CodeMode.STORED)
            assertEquals(answer, ReadState.NOT_READ, codes.state)
            assertNull(codes.verifiedCount)
            assertEquals(answer, listOf("ATRV"), link.sent)
            session.close()
        }
    }

    @Test
    fun `ambiguous routing changes cannot silently retain the previous bus header or filter`() = runTest {
        for (command in listOf("ATSP7", "ATSH7E0", "ATCRA7E8")) {
            val link = Link(FakeAdapter(deviceId = "OK\rERROR"))
            val session = AdapterSession(link, backgroundScope)
            assertTrue(session.initialize())
            link.sent.clear()
            link.intercept = { it == command && link.substitute() }
            val result = when (command) {
                "ATSP7" -> session.selectProtocol(preset("elm-7"))
                "ATSH7E0" -> session.setHeader("7E0")
                else -> session.setReceiveFilter("7E8")
            }
            assertFalse(result.acknowledged)
            assertFalse(command, session.isOpen)
            assertNull(command, ObdService(session).readPid(0x0C))
            assertEquals(command, listOf(command), link.sent)
        }
    }

    @Test
    fun `a terminal protocol query that contradicts negotiation retires the session`() = runTest {
        for (answer in listOf("A8", "AA", "A6\rA9")) {
            val link = Link(FakeAdapter(deviceId = answer))
            val session = AdapterSession(link, backgroundScope)
            assertTrue(session.initialize())
            link.sent.clear()
            link.intercept = { it == "ATDPN" && link.substitute() }
            assertTrue(session.sendRaw("AT DPN").completed)
            assertFalse(answer, session.isOpen)
            assertTrue(session.sendRaw("010C").cancelled)
            assertEquals(answer, listOf("ATDPN"), link.sent)
        }
    }

    @Test
    fun `no vehicle found is distinguishable from a lost adapter`() = runTest {
        val link = Link(FakeAdapter(ecuFactory = { emptyList() }))
        val manager = AdapterManager(backgroundScope)
        assertTrue(manager.connect(link))
        assertEquals(LinkState.CONNECTED, manager.state.value.link)
        assertTrue(manager.state.value.lastError.orEmpty().contains("No verified OBD protocol"))
        assertEquals(12.6, manager.refreshVoltage())
        assertNull(manager.runSelfTest())
        assertEquals(listOf("0100"), link.adapter.busWrites)
        manager.disconnect()
    }
}
