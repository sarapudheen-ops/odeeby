package com.odeeby.app.diagnostics

import com.odeeby.core.data.vehicle.CatalogDashboardPlan
import com.odeeby.core.data.vehicle.DtcRecord
import com.odeeby.core.data.vehicle.PidDetails
import com.odeeby.core.data.vehicle.PidRecord
import com.odeeby.core.obd.AdapterSession
import com.odeeby.core.obd.ObdService
import com.odeeby.core.simulator.Codes
import com.odeeby.core.simulator.FakeAdapter
import com.odeeby.core.simulator.ObdEcu
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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
    private suspend fun repositoryFor(
        fake: FakeAdapter,
        dtcLookup: (String) -> List<DtcRecord> = { emptyList() },
        catalogPlan: () -> CatalogDashboardPlan? = { null },
    ): Pair<DiagnosticsRepository, AdapterSession> {
        fake.connect()
        val session = AdapterSession(fake, CoroutineScope(Dispatchers.Unconfined))
        session.initialize()
        return DiagnosticsRepository(dtcLookup, catalogPlan) { ObdService(session) } to session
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

    @Test
    fun `reported codes carry the bundled catalog descriptions`() = runTest {
        val fake = FakeAdapter(
            ecuFactory = { selection ->
                listOf(ObdEcu(protocolId = "elm-${selection.atSp.lowercase()}", dtc = listOf("P0301")))
            },
        )
        val description = DtcRecord(
            source = "TEST",
            seq = 1,
            code = "P0301",
            description = "Cylinder 1 misfire detected",
        )
        val (repository, session) = repositoryFor(fake, dtcLookup = { code ->
            if (code == "P0301") listOf(description) else emptyList()
        })
        try {
            repository.readIdentityAndCodes()
            assertEquals(listOf(description), repository.snapshot.value.storedCodes.single().descriptions)
        } finally {
            session.close()
        }
    }

    @Test
    fun `a watched catalog PID is read through the service without a write`() = runTest {
        val record = PidRecord(
            shard = 0,
            docKey = "watch",
            seq = 0,
            command = "010C",
            name = "Engine speed",
            shortName = null,
            header = null,
            details = PidDetails(dataLength = 2, multiplier = 0.25),
        )
        val fake = FakeAdapter(
            ecuFactory = { selection ->
                listOf(ObdEcu(protocolId = "elm-${selection.atSp.lowercase()}", rpm = 3200))
            },
        )
        val (repository, session) = repositoryFor(
            fake,
            catalogPlan = { CatalogDashboardPlan("Fixture profile", listOf(record)) },
        )
        try {
            repository.readLiveValues()
            val snapshot = repository.snapshot.value
            assertEquals("Fixture profile", snapshot.catalogProfile)
            assertEquals("3200", snapshot.catalogValues.getValue(record.key).formatted)
            assertTrue("the default dashboard is bounded", snapshot.catalogRecords.size <= 12)
        } finally {
            session.close()
        }
    }

    @Test
    fun `catalog commands accept reads and refuse every write service`() = runTest {
        val fake = FakeAdapter(
            ecuFactory = { selection ->
                listOf(ObdEcu(protocolId = "elm-${selection.atSp.lowercase()}", rpm = 3200))
            },
        )
        fake.connect()
        val session = AdapterSession(fake, CoroutineScope(Dispatchers.Unconfined))
        session.initialize()
        try {
            val service = ObdService(session)
            val payload = checkNotNull(service.readCatalogPayload("010C", null))
            assertArrayEquals("a read service returns its payload", byteArrayOf(0x32, 0x00), payload)
            for (write in listOf("04", "2EF19000", "3101AABB", "3E00")) {
                try {
                    service.readCatalogPayload(write, null)
                    fail("$write must not be sent: the catalog dashboard is read-only")
                } catch (expected: IllegalArgumentException) {
                    assertTrue(expected.message.orEmpty().contains("read-only"))
                }
            }
            assertEquals(
                "only the one read reached the bus",
                1,
                fake.busWrites.count { it == "010C" },
            )
        } finally {
            session.close()
        }
    }
}
