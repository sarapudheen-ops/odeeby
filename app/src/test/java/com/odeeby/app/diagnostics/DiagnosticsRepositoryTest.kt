package com.odeeby.app.diagnostics

import com.odeeby.core.obd.AdapterSession
import com.odeeby.core.obd.ObdService
import com.odeeby.core.simulator.Codes
import com.odeeby.core.simulator.FakeAdapter
import com.odeeby.core.simulator.ObdEcu
import com.odeeby.core.simulator.ScriptedAdapter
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
            assertEquals("MID 01 · TID 01 · 100 km/h (limits 80..200 km/h) · ECU 7E8", snapshot.mode06.single().label)
            // Mode 09: calibration ID, CVN and ECU name.
            assertEquals(listOf("CAL-001"), snapshot.calibrationIds)
            assertEquals(listOf("12345678"), snapshot.calibrationVerificationNumbers)
            assertEquals("ECM", snapshot.ecuName)
        } finally {
            session.close()
        }
    }

    @Test
    fun `failed reads keep valid values and are marked unavailable`() = runTest {
        lateinit var ecu: ObdEcu
        val fake = FakeAdapter(
            ecuFactory = { selection ->
                ecu = ObdEcu(protocolId = "elm-${selection.atSp.lowercase()}")
                listOf(ecu)
            },
        )
        val (repository, session) = repositoryFor(fake)
        try {
            repository.readIdentityAndCodes()
            val original = repository.snapshot.value
            assertTrue(original.supported.isNotEmpty())
            assertNotNull(original.vin)
            assertTrue(original.storedCodes.isNotEmpty())

            ecu.supportedPidsAvailable = false
            ecu.vehicleInfoAvailable = false
            ecu.storedCodesAvailable = false
            repository.readIdentityAndCodes()

            val snapshot = repository.snapshot.value
            assertEquals(original.supported, snapshot.supported)
            assertEquals(original.vin, snapshot.vin)
            assertEquals(original.storedCodes, snapshot.storedCodes)
            assertEquals(
                setOf(
                    DiagnosticsRepository.ReadSection.SUPPORTED_PIDS,
                    DiagnosticsRepository.ReadSection.VEHICLE_INFO,
                    DiagnosticsRepository.ReadSection.STORED_CODES,
                ),
                snapshot.failedReads,
            )
        } finally {
            session.close()
        }
    }

    @Test
    fun `a pid that stops answering becomes a dash instead of a stale value`() = runTest {
        lateinit var ecu: ObdEcu
        val fake = FakeAdapter(
            ecuFactory = { selection ->
                ecu = ObdEcu(protocolId = "elm-${selection.atSp.lowercase()}")
                listOf(ecu)
            },
        )
        val (repository, session) = repositoryFor(fake)
        val requested = listOf(0x0C, 0x0D)
        try {
            repository.readLiveValues(requested)
            assertEquals(requested.toSet(), repository.snapshot.value.values.keys)

            ecu.unansweredPids = setOf(0x0C)
            repository.readLiveValues(requested)
            assertEquals(setOf(0x0D), repository.snapshot.value.values.keys)

            val lastAnswer = repository.snapshot.value.lastReadAtMs
            ecu.unansweredPids = requested.toSet()
            repository.readLiveValues(requested)
            assertTrue(repository.snapshot.value.values.keys.none { it in requested })
            assertEquals("silence must not advance the answer timestamp", lastAnswer, repository.snapshot.value.lastReadAtMs)
        } finally {
            session.close()
        }
    }

    @Test
    fun `missing mode 06 results are reported instead of looking like no tests`() = runTest {
        val fake = FakeAdapter(
            ecuFactory = { selection ->
                listOf(
                    ObdEcu(protocolId = "elm-${selection.atSp.lowercase()}").apply {
                        mode06ResultsAvailable = false
                    },
                )
            },
        )
        val (repository, session) = repositoryFor(fake)
        try {
            repository.readIdentityAndCodes()
            val snapshot = repository.snapshot.value
            assertTrue(snapshot.mode06.isEmpty())
            assertEquals("Mode 06 results could not be read for MID 01.", snapshot.mode06Problem)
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
            repository.readLiveValues()
            assertTrue(
                "the fake answers the dashboard PIDs, so the merge path ran",
                repository.snapshot.value.values.isNotEmpty(),
            )
            assertEquals(problem, repository.snapshot.value.lastReadProblem)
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

    @Test
    fun `clear invalidates work that belongs to the previous connection`() = runTest {
        val fake = FakeAdapter()
        fake.connect()
        val session = AdapterSession(fake, CoroutineScope(Dispatchers.Unconfined))
        session.initialize()
        var cleared = false
        lateinit var repository: DiagnosticsRepository
        repository = DiagnosticsRepository {
            ObdService(session).also {
                // The connection drops right after the read captured its
                // generation - the race a real disconnect produces.
                if (!cleared) {
                    cleared = true
                    repository.clear()
                }
            }
        }
        try {
            val stale = runCatching { repository.readLiveValues() }
            assertTrue(
                "the stale read must abandon itself at the generation check",
                stale.exceptionOrNull() is kotlinx.coroutines.CancellationException,
            )
            assertEquals(
                "the cleared snapshot must stay empty",
                DiagnosticsRepository.Snapshot(),
                repository.snapshot.value,
            )

            // The next read belongs to the new generation and must work, so
            // clearing invalidates old work without poisoning new reads.
            repository.readLiveValues()
            assertTrue(
                "the new generation must be able to read",
                repository.snapshot.value.values.isNotEmpty(),
            )
        } finally {
            session.close()
        }
    }

    @Test
    fun `live ECU is the module that actually answered status`() = runTest {
        val fake = FakeAdapter(
            ecuFactory = { selection ->
                listOf(ObdEcu(protocolId = "elm-${selection.atSp.lowercase()}", canResponseId = "7E9"))
            },
        )
        val (repository, session) = repositoryFor(fake)
        try {
            repository.readIdentityAndCodes()
            assertEquals("7E9", repository.snapshot.value.liveEcuId)
        } finally {
            session.close()
        }
    }

    /** A CAN car that answers with exactly these lines, and a repository on it. */
    private suspend fun scriptedCar(replies: MutableMap<String, List<String>>): DiagnosticsRepository {
        val session = AdapterSession(ScriptedAdapter { replies[it] }, CoroutineScope(Dispatchers.Unconfined))
        session.initialize()
        return DiagnosticsRepository { ObdService(session) }
    }

    private val answering = mapOf(
        "0100" to listOf("7E8 06 41 00 98 18 00 00"),
        "ATDPN" to listOf("A6"),
        "0101" to listOf("7E8 06 41 01 81 07 E5 00"),
        "0900" to listOf("7E8 06 49 00 00 00 00 01"),
        "03" to listOf("7E8 04 43 01 03 01"),
        "07" to listOf("7E8 02 47 00"),
        "0A" to listOf("7E8 02 4A 00"),
    )

    @Test
    fun `a silent car is said to be silent and found once it answers`() = runTest {
        val replies = mutableMapOf<String, List<String>>()
        val repository = scriptedCar(replies)
        repository.readIdentityAndCodes()
        val silent = repository.snapshot.value
        assertEquals(DiagnosticsRepository.CAR_SILENT, silent.problem)
        assertEquals(DiagnosticsRepository.ReadSection.entries.toSet(), silent.failedReads)
        assertNull("no light state may be claimed", silent.milOn)
        assertTrue(!silent.reading)

        replies.putAll(answering)
        repository.readIdentityAndCodes()
        val found = repository.snapshot.value
        assertNull(found.problem)
        assertEquals(listOf("P0301"), found.storedCodes.map { it.code })
        assertEquals(true, found.milOn)
        assertTrue(found.failedReads.isEmpty())
    }

    @Test
    fun `a module that counts more codes than it sent is reported`() = runTest {
        val replies = answering.toMutableMap()
        replies["0101"] = listOf("7E8 06 41 01 81 07 E5 00", "7E9 06 41 01 82 00 00 00")
        val repository = scriptedCar(replies)
        repository.readIdentityAndCodes()
        val snapshot = repository.snapshot.value
        assertEquals("01: ECU 7E9 counts 2 stored codes but sent 0", snapshot.lastReadProblem)
        assertEquals(listOf("7E8", "7E9"), snapshot.milEcuIds)
    }

    @Test
    fun `codes that did arrive survive a partly failed read`() = runTest {
        val replies = answering.toMutableMap()
        val repository = scriptedCar(replies)
        repository.readIdentityAndCodes()

        // The engine now has a second code and the gearbox refuses.
        replies["03"] = listOf("7E8 06 43 02 03 01 01 71", "7E9 03 7F 03 22")
        repository.readIdentityAndCodes()

        val snapshot = repository.snapshot.value
        assertEquals(listOf("P0301", "P0171"), snapshot.storedCodes.map { it.code })
        assertEquals(setOf(DiagnosticsRepository.ReadSection.STORED_CODES), snapshot.failedReads)
        assertTrue(snapshot.lastReadProblem!!.contains("ECU 7E9 refused"))
    }

    @Test
    fun `a car without permanent codes is not a failed read`() = runTest {
        val replies = (answering - "0A").toMutableMap()
        val repository = scriptedCar(replies)
        repository.readIdentityAndCodes()
        val snapshot = repository.snapshot.value
        assertTrue(snapshot.failedReads.isEmpty())
        assertEquals(setOf(DiagnosticsRepository.ReadSection.PERMANENT_CODES), snapshot.notOffered)
        assertNull(snapshot.lastReadProblem)
    }
}
