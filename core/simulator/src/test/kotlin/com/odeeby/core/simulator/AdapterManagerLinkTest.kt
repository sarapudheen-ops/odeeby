package com.odeeby.core.simulator

import com.odeeby.core.obd.AdapterIdentity
import com.odeeby.core.obd.AdapterManager
import com.odeeby.core.obd.LinkState
import com.odeeby.core.obd.Transport
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The link state change must be visible to the app, not only to the transport. */
class AdapterManagerLinkTest {

    @Test
    fun `physical link drop clears the active session`() = runTest {
        val fake = FakeAdapter()
        fake.connect()
        val manager = AdapterManager(this)

        manager.connect(
            fake,
            AdapterIdentity(transport = Transport.SPP, name = "vLinker MC+", address = "00:11:22:33:44:55"),
        )
        advanceUntilIdle()
        assertEquals(LinkState.CONNECTED, manager.state.value.link)

        fake.dropLink()
        advanceUntilIdle()

        assertEquals(LinkState.DISCONNECTED, manager.state.value.link)
        assertNull("the dropped session must not stay reachable", manager.currentSession)
    }
}
