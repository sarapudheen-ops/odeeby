package com.odeeby.core.simulator

import com.odeeby.core.obd.AdapterIdentity
import com.odeeby.core.obd.AdapterLink
import com.odeeby.core.obd.AdapterManager
import com.odeeby.core.obd.AdapterSession
import com.odeeby.core.obd.BusFamily
import com.odeeby.core.obd.CommandQueue
import com.odeeby.core.obd.LinkState
import com.odeeby.core.obd.ObdService
import com.odeeby.core.obd.TerminalRefusedException
import com.odeeby.core.obd.Transport
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** What the app does when the adapter is slow, dead, or drops off. */
class LinkRecoveryTest {

    private val identity = AdapterIdentity(Transport.SPP, "vLinker MC+", "00:11:22:33:44:55")

    @Test
    fun `a busy adapter is interrupted instead of ending the connection`() = runTest {
        val adapter = ScriptedAdapter { command ->
            when (command) {
                "0100" -> ScriptedAdapter.HANGS
                "010C" -> listOf("7E8 04 41 0C 0B B8")
                else -> null
            }
        }
        val queue = CommandQueue(adapter, backgroundScope)
        queue.start()

        assertTrue(queue.send("0100", timeoutMs = 2_000).timedOut)
        val next = queue.send("010C")

        // The interrupt's own STOPPED must not be taken for the answer.
        assertEquals(listOf("7E8 04 41 0C 0B B8"), next.lines)
        assertEquals(listOf("0100", ScriptedAdapter.INTERRUPT, "010C"), adapter.written)
        assertFalse(queue.closedState.value)
        queue.close()
    }

    @Test
    fun `an adapter that died behind an open link is shown as failed`() = runTest {
        var dead = false
        val adapter = ScriptedAdapter { if (dead) ScriptedAdapter.HANGS else null }
        val manager = AdapterManager(backgroundScope)
        assertTrue(manager.connect(adapter, identity))
        runCurrent()
        assertEquals(LinkState.CONNECTED, manager.state.value.link)

        dead = true
        adapter.interruptible = false
        val session = manager.currentSession!!
        assertTrue(session.sendRaw("0100").timedOut)
        assertTrue(session.sendRaw("0100").cancelled)
        runCurrent()

        assertTrue("the socket itself never closed", adapter.isConnected)
        assertEquals(LinkState.FAILED, manager.state.value.link)
        assertNull(manager.currentSession)
        assertNotNull(manager.state.value.lastError)
        manager.disconnect()
    }

    @Test
    fun `a link that drops during setup is never reported as connected`() = runTest {
        // The last command of the setup is the interesting one: nothing after it
        // would notice the drop. Any earlier command must fail just the same.
        val probe = ScriptedAdapter()
        AdapterSession(probe, backgroundScope).initialize()
        for (dropAt in probe.written.indices) {
            lateinit var adapter: ScriptedAdapter
            var sent = 0
            adapter = ScriptedAdapter {
                if (sent++ == dropAt) adapter.dropLink()
                null
            }
            val manager = AdapterManager(backgroundScope)

            assertFalse("dropped at command $dropAt", manager.connect(adapter, identity))

            assertEquals(LinkState.FAILED, manager.state.value.link)
            assertNull(manager.currentSession)
            assertNotNull(manager.state.value.lastError)
        }
    }

    @Test
    fun `a cancelled connect leaves nothing behind`() = runTest {
        val adapter = ScriptedAdapter { ScriptedAdapter.HANGS }
        val manager = AdapterManager(backgroundScope)
        var returned = false
        val connecting = backgroundScope.launch {
            manager.connect(adapter, identity)
            returned = true
        }
        runCurrent()
        assertEquals(LinkState.CONNECTING, manager.state.value.link)

        connecting.cancel()
        runCurrent()
        val sent = adapter.written.size
        advanceTimeBy(60_000)

        assertFalse("cancellation must not turn into a failed connect", returned)
        assertEquals(LinkState.DISCONNECTED, manager.state.value.link)
        assertFalse(manager.state.value.initialising)
        assertNull(manager.currentSession)
        assertEquals("nothing may be sent afterwards", sent, adapter.written.size)
    }

    @Test
    fun `the protocol label names the bus once the ignition is on`() = runTest {
        var ignition = false
        val adapter = ScriptedAdapter { command ->
            when {
                command == "0100" && ignition -> listOf("SEARCHING...", "7E8 06 41 00 98 18 00 00")
                command == "0100" -> listOf("SEARCHING...", "UNABLE TO CONNECT")
                command == "ATDPN" && ignition -> listOf("A6")
                else -> null
            }
        }
        val manager = AdapterManager(backgroundScope)
        assertTrue(manager.connect(adapter, identity))
        runCurrent()
        assertEquals("Automatic, no car found yet", manager.state.value.protocolLabel)
        val obd = ObdService(manager.currentSession!!)
        assertFalse(obd.findCar())

        ignition = true
        assertTrue(obd.findCar())
        runCurrent()

        assertEquals("ISO 15765-4 CAN 11/500 (automatic)", manager.state.value.protocolLabel)
        assertEquals("the selection itself stays automatic", "elm-0", manager.state.value.protocol?.id)
        manager.disconnect()
    }

    @Test
    fun `a known bus is not searched for again`() = runTest {
        val adapter = ScriptedAdapter { command ->
            when (command) {
                "0100" -> listOf("7E8 06 41 00 98 18 00 00")
                "ATDPN" -> listOf("A6")
                else -> null
            }
        }
        val session = AdapterSession(adapter, backgroundScope)
        session.initialize()
        assertEquals(BusFamily.CAN_11BIT, session.activeBus)
        val sent = adapter.written.size

        assertTrue(session.ensureBus())

        assertEquals(sent, adapter.written.size)
        session.close()
    }

    @Test
    fun `the terminal cannot send a clear request through a raw preset`() = runTest {
        val adapter = ScriptedAdapter { command ->
            when (command) {
                "STP31", "STP33" -> listOf("OK")
                "0104" -> listOf("7E8 03 41 04 1A")
                else -> null
            }
        }
        val session = connected(adapter)
        assertFalse(session.rawFramesPossible)
        assertEquals(listOf("7E8 03 41 04 1A"), session.sendTerminal("0104").lines)

        session.sendTerminal("STP31")
        assertTrue(session.rawFramesPossible)
        val before = adapter.written.count { it == "0104" }
        try {
            session.sendTerminal("0104")
            fail("0104 is a one-byte message with service 04 when the adapter adds no length")
        } catch (e: TerminalRefusedException) {
            assertTrue(e.message!!.contains("raw frames"))
        }
        assertEquals(before, adapter.written.count { it == "0104" })
        session.sendTerminal("0322F190")
        assertTrue("0322F190" in adapter.written)

        session.sendTerminal("STP33")
        assertFalse(session.rawFramesPossible)
        session.close()
    }

    @Test
    fun `a raw preset left by the terminal is not used for vehicle reads`() = runTest {
        val adapter = ScriptedAdapter { command -> if (command == "STP31") listOf("OK") else null }
        val session = connected(adapter)
        session.sendTerminal("STP31")
        assertEquals("stn-31", session.protocol.value?.id)
        val before = adapter.written.size

        ObdService(session).withExclusiveAccess { }

        assertEquals("elm-0", session.protocol.value?.id)
        assertTrue("ATSP0" in adapter.written.drop(before))
        assertFalse(session.rawFramesPossible)
        session.close()
    }

    private suspend fun kotlinx.coroutines.test.TestScope.connected(link: AdapterLink): AdapterSession =
        AdapterSession(link, backgroundScope).also { assertTrue(it.initialize()) }
}
