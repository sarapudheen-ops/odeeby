@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.odeeby.core.simulator

import com.odeeby.core.obd.AdapterLink
import com.odeeby.core.obd.AdapterManager
import com.odeeby.core.obd.AdapterSelfTest
import com.odeeby.core.obd.AdapterSession
import com.odeeby.core.obd.BusFamily
import com.odeeby.core.obd.LinkState
import com.odeeby.core.obd.ObdService
import com.odeeby.core.obd.Protocols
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

        suspend fun refuse(): Boolean {
            adapter.write("ATINVALID\r".encodeToByteArray())
            return true
        }
    }

    private fun preset(id: String) = requireNotNull(Protocols.byId(id))

    @Test
    fun `refusal of either mandatory setting stops setup without sending a vehicle probe`() = runTest {
        for (setting in listOf("ATH1", "ATSP0")) {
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
        for (step in listOf("ATZ", "ATH1", "ATSP0", "ATI", "0100", "ATDPN", "ATAL")) {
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
}
