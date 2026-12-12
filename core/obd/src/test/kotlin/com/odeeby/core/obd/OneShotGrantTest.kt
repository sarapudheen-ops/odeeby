package com.odeeby.core.obd

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit

/** Policy-only checks: no link, adapter or write dispatch. */
class OneShotGrantTest {
    private val now = Instant.parse("2026-01-01T10:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val original = WriteContext(101, "test-vehicle", "7E8", "elm-6")
    private var context: WriteContext? = original
    private var expert = true
    private var evidence = Preconditions(12.6, true, false, true, now)
    private var sample: suspend () -> Preconditions = { evidence }
    private val gate = SafetyGate(
        clock = clock,
        expertMode = { expert },
        preconditionProvider = { sample() },
        currentContext = { context },
    ).apply { setConfirmationHandler { true } }

    private fun request() = WriteRequest.ClearDtc("7E8", "elm-6", byteArrayOf(0x04))

    private suspend fun issue() = (gate.evaluate(request()) as GateDecision.Allowed).grant

    private suspend fun claim(grant: WriteGrant) = gate.consume(grant.id, grant.mode, "7E8", byteArrayOf(0x04), "elm-6")

    @Test
    fun `only one concurrent consumer can claim a receipt after both recheck the vehicle`() = runTest {
        val receipt = issue()
        val barrier = CyclicBarrier(2)
        sample = {
            barrier.await(5, TimeUnit.SECONDS)
            evidence
        }
        val results = List(2) { async(Dispatchers.IO) { claim(receipt) } }.awaitAll()
        assertEquals(listOf(receipt), results.filterNotNull())
        assertTrue(gate.activeGrants().isEmpty())
    }

    @Test
    fun `neither caller nor receipt can change confirmed bytes`() = runTest {
        val input = request()
        val receipt = (gate.evaluate(input) as GateDecision.Allowed).grant
        input.payload[0] = 0x11
        receipt.request[0] = 0x11
        gate.activeGrants().single().request[0] = 0x11
        assertArrayEquals(byteArrayOf(0x04), claim(receipt)?.request)
        gate.setConfirmationHandler {
            (it as WriteRequest.ClearDtc).payload[0] = 0x11
            true
        }
        assertTrue(gate.evaluate(request()) is GateDecision.Denied)
    }

    @Test
    fun `no confirmation for mismatched declared DID service or target`() = runTest {
        var confirmed = false
        gate.setConfirmationHandler {
            confirmed = true
            true
        }
        val coding = WriteRequest.Coding("7E8", "elm-6", 0x0102, Hex.decode("2EF19001"), "backup")
        for (bad in listOf(
            coding,
            coding.copy(payload = Hex.decode("2F010201")),
            coding.copy(payload = Hex.decode("2E0102")),
            coding.copy(payload = Hex.decode("2E010201"), backupRef = ""),
            request().copy(payload = coding.payload),
            request().copy(ecuId = "7E9"),
            request().copy(protocolId = "elm-7"),
        )) {
            assertTrue(gate.evaluate(bad) is GateDecision.Denied)
        }
        assertEquals(false, confirmed)
    }

    @Test
    fun `non-finite unknown and stale evidence never issue a receipt`() = runTest {
        for (voltage in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, null)) {
            evidence = evidence.copy(batteryVoltage = voltage)
            assertTrue(gate.evaluate(request()) is GateDecision.Denied)
        }
        evidence = evidence.copy(batteryVoltage = 12.6, capturedAt = now.minusSeconds(1))
        assertTrue(gate.evaluate(request()) is GateDecision.Denied)
    }

    @Test
    fun `conditions are measured again after confirmation and immediately before claim`() = runTest {
        gate.setConfirmationHandler {
            evidence = evidence.copy(engineRunning = true)
            true
        }
        assertTrue(gate.evaluate(request()) is GateDecision.Denied)
        evidence = evidence.copy(engineRunning = false)
        gate.setConfirmationHandler { true }
        val receipt = issue()
        evidence = evidence.copy(batteryVoltage = Double.NaN)
        assertNull(claim(receipt))
        evidence = evidence.copy(batteryVoltage = 12.6)
        assertNull(claim(receipt))
    }

    @Test
    fun `expert exit vehicle change and same-address reconnect invalidate all receipts`() = runTest {
        for (replacement in listOf(null, original.copy(sessionId = 102), original.copy(vehicleId = "different"))) {
            val receipt = issue()
            context = replacement
            assertNull(claim(receipt))
            assertTrue(gate.activeGrants().isEmpty())
            context = original
            assertNull(claim(receipt))
        }
        val receipt = issue()
        expert = false
        assertNull(claim(receipt))
    }

    @Test
    fun `revocation while confirmation or consumption is suspended wins`() = runTest {
        gate.setConfirmationHandler {
            gate.revokeAll()
            true
        }
        assertTrue(gate.evaluate(request()) is GateDecision.Denied)
        gate.setConfirmationHandler { true }
        val grant = issue()
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        sample = {
            started.complete(Unit)
            resume.await()
            evidence
        }
        val pending = async { claim(grant) }
        started.await()
        gate.revoke(grant.id)
        resume.complete(Unit)
        assertNull(pending.await())
    }
}
