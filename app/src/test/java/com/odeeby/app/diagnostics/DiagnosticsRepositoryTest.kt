package com.odeeby.app.diagnostics

import com.odeeby.core.obd.AdapterSession
import com.odeeby.core.obd.ObdService
import com.odeeby.core.simulator.Codes
import com.odeeby.core.simulator.FakeAdapter
import com.odeeby.core.simulator.ObdEcu
import com.odeeby.core.simulator.SimulatedEcu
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
    fun `live ECU is the one that actually answered not the preferred one`() = runTest {
        val fake = FakeAdapter(
            ecuFactory = { selection ->
                val id = "elm-${selection.atSp.lowercase()}"
                listOf(
                    object : SimulatedEcu {
                        override val protocolId = id
                        override val name = "Engine"
                        override fun accepts(header: String?): Boolean = true
                        override fun responseHeader(requestHeader: String?): String = "7E8"
                        override fun handle(request: ByteArray, header: String?): ByteArray? = null
                    },
                    ObdEcu(protocolId = id, name = "Transmission", canResponseId = "7E9", rpm = 900),
                )
            },
        )
        val (repository, session) = repositoryFor(fake)
        try {
            repository.readIdentityAndCodes()
            repository.readLiveValues(listOf(0x0C))
            val snapshot = repository.snapshot.value
            assertEquals("7E9", snapshot.liveEcuId)
            assertEquals("7E9", snapshot.readinessEcuId)
            assertEquals(900.0, snapshot.values[0x0C]?.value!!, 0.001)
        } finally {
            session.close()
        }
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
                        codes = Codes(
                            stored = listOf("P0700"),
                            pending = listOf("P0715"),
                            permanent = listOf("P0716"),
                        ),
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
    fun `freeze frame, mode 06 and the module identity reach the snapshot`() = runTest {
        val fake = FakeAdapter(
            ecuFactory = { selection ->
                listOf(ObdEcu(protocolId = "elm-${selection.atSp.lowercase()}", dtc = listOf("P0301"), rpm = 3200))
            },
        )
        val (repository, session) = repositoryFor(fake)
        try {
            repository.readIdentityAndCodes()
            val snapshot = repository.snapshot.value
            // Mode 02: the frame behind the stored code.
            val freeze = snapshot.freezeFrame
            assertNotNull("the freeze frame must be read", freeze)
            assertEquals("P0301", freeze!!.code)
            assertTrue(
                "the captured rpm must be in the frame, got ${freeze.values.map { it.pid }}",
                freeze.values.any { it.pid == 0x0C },
            )
            // Mode 06: the advertised MID's test record.
            assertEquals(1, snapshot.mode06.size)
            assertEquals(0x01, snapshot.mode06.single().obdMid)
            assertEquals("7E8", snapshot.mode06.single().ecuId)
            assertTrue(snapshot.mode06.single().label.startsWith("MID 01 · TID 01 · 100"))
            // Mode 09: calibration ID, CVN and ECU name.
            assertEquals(listOf("CAL-001"), snapshot.calibrationIds)
            assertEquals(listOf("12345678"), snapshot.calibrationVerificationNumbers)
            assertEquals("ECM", snapshot.ecuName)
        } finally {
            session.close()
        }
    }

    @Test
    fun `freeze frame is not requested when there are no stored codes`() = runTest {
        val requests = mutableListOf<Int>()
        val fake = FakeAdapter(
            ecuFactory = { selection ->
                val id = "elm-${selection.atSp.lowercase()}"
                val real = ObdEcu(protocolId = id, dtc = emptyList())
                listOf(object : SimulatedEcu {
                    override val protocolId = id
                    override val name = real.name
                    override fun accepts(header: String?): Boolean = real.accepts(header)
                    override fun responseHeader(requestHeader: String?): String = real.responseHeader(requestHeader)
                    override fun handle(request: ByteArray, header: String?): ByteArray? {
                        val mode = request.getOrNull(0)?.toInt()?.and(0xFF) ?: -1
                        if (mode == 0x02) requests += mode
                        return real.handle(request, header)
                    }
                })
            },
        )
        val (repository, session) = repositoryFor(fake)
        try {
            repository.readIdentityAndCodes()
            assertTrue("no stored codes means no freeze-frame request, got $requests", requests.isEmpty())
            assertNull(repository.snapshot.value.freezeFrame)
        } finally {
            session.close()
        }
    }

    @Test
    fun `mode 06 probe is capped and stops after two consecutive misses`() = runTest {
        val requestedMids = mutableListOf<Int>()
        val fake = FakeAdapter(
            ecuFactory = { selection ->
                val id = "elm-${selection.atSp.lowercase()}"
                listOf(object : SimulatedEcu {
                    override val protocolId = id
                    override val name = "Engine"
                    override fun accepts(header: String?): Boolean = true
                    override fun responseHeader(requestHeader: String?): String = "7E8"
                    override fun handle(request: ByteArray, header: String?): ByteArray? {
                        val mode = request.getOrNull(0)?.toInt()?.and(0xFF) ?: return null
                        return when (mode) {
                            0x01 -> when (request.getOrNull(1)?.toInt()?.and(0xFF)) {
                                0x00 -> byteArrayOf(0x41, 0x00, 0x00, 0x18, 0x00, 0x00)
                                0x01 -> byteArrayOf(0x41, 0x01, 0x00, 0x07, 0xE7.toByte(), 0x04)
                                0x20 -> byteArrayOf(0x41, 0x20, 0x00, 0x00, 0x00, 0x00)
                                else -> null
                            }
                            0x03, 0x07, 0x0A -> byteArrayOf((mode + 0x40).toByte(), 0x00)
                            0x09 -> when (request.getOrNull(1)?.toInt()?.and(0xFF)) {
                                0x00 -> byteArrayOf(0x49, 0x00, 0x00, 0x00, 0x00, 0x00)
                                else -> null
                            }
                            0x06 -> {
                                val mid = request.getOrNull(1)?.toInt()?.and(0xFF) ?: return null
                                if (mid == 0x00) {
                                    // Advertise MIDs 1-10.
                                    return byteArrayOf(0x46, 0x00, 0xFF.toByte(), 0xC0.toByte(), 0x00, 0x00)
                                }
                                requestedMids += mid
                                // Answer MID 1 only; MIDs 2,3 are silent (two misses) -> probe should stop.
                                if (mid == 0x01) {
                                    byteArrayOf(0x46, 0x01, 0x01, 0x09, 0x00, 0x64, 0x00, 0x50, 0x00, 0xC8.toByte())
                                } else {
                                    null
                                }
                            }
                            else -> null
                        }
                    }
                })
            },
        )
        val (repository, session) = repositoryFor(fake)
        try {
            repository.readIdentityAndCodes()
            val snapshot = repository.snapshot.value
            assertEquals(listOf(0x01), snapshot.mode06.map { it.obdMid })
            // MID 1 answered, MID 2 miss, MID 3 miss => stop. MID 4+ must not be requested.
            assertEquals(listOf(1, 2, 3), requestedMids)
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
                listOf(ObdEcu(protocolId = "elm-${selection.atSp.lowercase()}", codes = Codes(storedAnswer = "430102")))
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
