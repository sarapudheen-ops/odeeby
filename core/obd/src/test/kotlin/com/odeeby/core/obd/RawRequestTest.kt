package com.odeeby.core.obd

import com.odeeby.core.simulator.FakeAdapter
import com.odeeby.core.simulator.ObdEcu
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The raw request path a catalog PID uses.
 *
 * A profile's command is a bare request rather than a mode-01 PID number, so
 * this entry point is the one place where an arbitrary hex string could reach
 * the adapter. Everything here is about it staying a read: the blocklist
 * refuses anything else, and a refusal never reaches the serial queue.
 */
class RawRequestTest {

    private suspend fun serviceFor(fake: FakeAdapter): Pair<ObdService, AdapterSession> {
        fake.connect()
        val session = AdapterSession(fake, CoroutineScope(Dispatchers.Unconfined))
        session.initialize()
        return ObdService(session) to session
    }

    private fun engine() = FakeAdapter(
        ecuFactory = { selection ->
            listOf(ObdEcu(protocolId = "elm-${selection.atSp.lowercase()}", name = "Engine", canResponseId = "7E8"))
        },
    )

    /** The requests the adapter was actually sent, in order. */
    private fun AdapterSession.sentRequests(): List<String> = rawLog.snapshot().map { it.request }

    @Test
    fun `a mode 01 request returns the data bytes without the echo`() = runTest {
        val (service, _) = serviceFor(engine())
        val answer = service.readRawRequest("010C")
        assertNotNull(answer)
        // 41 0C <two bytes>; the stripped payload is the two data bytes.
        assertEquals(2, answer!!.payload.size)
        assertEquals("010C", answer.request)
    }

    @Test
    fun `a write service is refused before it is sent`() = runTest {
        val (service, session) = serviceFor(engine())
        val before = session.sentRequests()
        assertNull(service.readRawRequest("2E0102"))
        assertEquals(before, session.sentRequests())
        assertNotNull(service.lastProblem)
    }

    @Test
    fun `a blocklisted adapter command is refused before it is sent`() = runTest {
        val (service, session) = serviceFor(engine())
        val before = session.sentRequests()
        assertNull(service.readRawRequest("ATE0"))
        assertEquals(before, session.sentRequests())
    }

    @Test
    fun `an empty or non-hex request is refused`() = runTest {
        val (service, _) = serviceFor(engine())
        assertNull(service.readRawRequest(""))
        assertNull(service.readRawRequest("ZZ"))
    }

    @Test
    fun `a header is applied for the request and then released`() = runTest {
        val (service, session) = serviceFor(engine())
        assertNotNull(service.readRawRequest("010C", header = "7E0"))
        val sent = session.sentRequests()
        assertTrue(sent.contains("ATSH7E0"))
        // The neutral state puts the adapter back so a later read is not stuck
        // addressing this module.
        assertTrue(sent.indexOf("ATSH7DF") > sent.indexOf("ATSH7E0"))
    }
}
