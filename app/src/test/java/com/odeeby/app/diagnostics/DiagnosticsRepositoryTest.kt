package com.odeeby.app.diagnostics

import com.odeeby.core.obd.AdapterSession
import com.odeeby.core.obd.ObdService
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
 * The repository against the simulated car, through the real read path.
 *
 * These are the two things the screen depends on and that used to be dropped
 * on the floor: the ECU behind each code, and the decode problems the read
 * path refused to trust.
 */
class DiagnosticsRepositoryTest {

    /** A session on [fake], with the repository reading through a fresh ObdService. */
    private suspend fun repositoryFor(fake: FakeAdapter): Pair<DiagnosticsRepository, AdapterSession> {
        fake.connect()
        val session = AdapterSession(fake, CoroutineScope(Dispatchers.Unconfined))
        session.initialize()
        return DiagnosticsRepository { ObdService(session) } to session
    }

    @Test
    fun `codes keep the ECU that reported them`() = runTest {
        val fake = FakeAdapter(
            ecuFactory = { selection ->
                val id = "elm-${selection.atSp.lowercase()}"
                listOf(
                    ObdEcu(protocolId = id, name = "Engine", canResponseId = "7E8", dtc = listOf("P0301")),
                    ObdEcu(
                        protocolId = id,
                        name = "Transmission",
                        canResponseId = "7E9",
                        dtc = listOf("P0700"),
                        pendingDtc = listOf("P0715"),
                        permanentDtc = listOf("P0716"),
                    ),
                )
            },
        )
        val (repository, session) = repositoryFor(fake)
        try {
            repository.readIdentityAndCodes()
            val snapshot = repository.snapshot.value
            assertEquals(
                listOf("P0301" to "7E8", "P0700" to "7E9"),
                snapshot.storedCodes.map { it.code to it.ecuId },
            )
            assertEquals(listOf("P0715" to "7E9"), snapshot.pendingCodes.map { it.code to it.ecuId })
            assertEquals(listOf("P0716" to "7E9"), snapshot.permanentCodes.map { it.code to it.ecuId })
            assertEquals("P0301 · ECU 7E8", snapshot.storedCodes.first().label)
            assertNull("a clean read reports no problem", snapshot.lastReadProblem)
        } finally {
            session.close()
        }
    }

    @Test
    fun `a refused decode reaches the screen and a clean read clears it`() = runTest {
        // A stored-codes answer with an even byte count on CAN has no count
        // byte, so the read path refuses to decode it rather than guessing.
        // That refusal has to reach the screen.
        val bad = FakeAdapter(
            ecuFactory = { selection ->
                listOf(ObdEcu(protocolId = "elm-${selection.atSp.lowercase()}", storedCodesAnswer = "430102"))
            },
        )
        val (repository, session) = repositoryFor(bad)
        try {
            repository.readIdentityAndCodes()
            val problem = repository.snapshot.value.lastReadProblem
            assertNotNull("a refused codes answer must be visible", problem)
            assertTrue("the problem names the request, got $problem", problem!!.startsWith("03:"))
        } finally {
            session.close()
        }

        // A car that answers properly reports no problem, and the repository
        // overwrites the old line instead of keeping it on screen.
        val clean = FakeAdapter(
            ecuFactory = { selection ->
                listOf(ObdEcu(protocolId = "elm-${selection.atSp.lowercase()}", dtc = listOf("P0301")))
            },
        )
        val (cleanRepository, cleanSession) = repositoryFor(clean)
        try {
            cleanRepository.readIdentityAndCodes()
            val snapshot = cleanRepository.snapshot.value
            assertNull("a clean read reports no problem", snapshot.lastReadProblem)
            assertEquals(listOf("P0301"), snapshot.storedCodes.map { it.code })
        } finally {
            cleanSession.close()
        }
    }
}
