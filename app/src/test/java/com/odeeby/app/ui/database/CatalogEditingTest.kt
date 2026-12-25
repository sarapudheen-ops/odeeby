package com.odeeby.app.ui.database

import com.odeeby.core.data.vehicle.Brand
import com.odeeby.core.data.vehicle.CatalogStats
import com.odeeby.core.data.vehicle.DtcRecord
import com.odeeby.core.data.vehicle.PidDetails
import com.odeeby.core.data.vehicle.PidRecord
import com.odeeby.core.data.vehicle.ProfileSummary
import com.odeeby.core.data.vehicle.VehicleModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * The sequencing rules the database screen depends on.
 *
 * The fake store can hold one profile's query open on a latch, which is how the
 * "select A, then B, while A is still loading" race is reproduced
 * deterministically instead of being timed by sleeping. The worker is a real
 * dispatcher and the assertions poll the real clock, so what is exercised here
 * is the same threading model the app uses.
 */
class CatalogEditingTest {
    private val scope = CoroutineScope(Dispatchers.Default + Job())
    private val profileA = ProfileSummary(shard = 90, docKey = "1", profileId = null, pidCount = 1, aliases = listOf("A"))
    private val profileB = ProfileSummary(shard = 90, docKey = "2", profileId = null, pidCount = 1, aliases = listOf("B"))

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `a slow result for the old profile never lands after another profile is selected`() {
        val store = BlockingStore().apply {
            putPid(profileA, name = "From A")
            putPid(profileB, name = "From B")
        }
        val editing = editingOf(store)
        store.hold(profileA)
        editing.selectProfile(profileA)
        awaitUntil { store.started.contains(profileA.key()) }

        // B is selected while A's query is still blocked inside the store. This
        // is the exact race: A's rows would otherwise arrive after B is chosen.
        store.hold(profileB)
        editing.selectProfile(profileB)
        assertEquals("B's heading must appear immediately", profileB, editing.ui.value.selection.profile)
        store.release(profileA)

        // A's query finishes late; its result must be discarded, not painted.
        awaitUntil { store.finished.contains(profileA.key()) }
        assertEquals("A's late rows must never appear", emptyList<PidRecord>(), editing.ui.value.pids)
        assertEquals(profileB, editing.ui.value.selection.profile)

        store.release(profileB)
        awaitUntil { editing.ui.value.pids.isNotEmpty() }
        assertEquals(
            "only B's rows may be shown once B is selected",
            listOf(profileB.docKey),
            editing.ui.value.pids.map { it.docKey }.distinct(),
        )
        assertEquals(listOf("From B"), editing.ui.value.pids.map { it.name })
    }

    @Test
    fun `two catalog operations never run at once`() {
        val store = BlockingStore().apply { putPid(profileA, name = "From A") }
        val editing = editingOf(store)
        store.hold(profileA)
        editing.selectProfile(profileA)
        awaitUntil { store.started.contains(profileA.key()) }

        // A second read is requested while A is blocked. It must not enter the
        // store until the first one leaves: that is the mutex doing its work.
        editing.filterPids("engine")
        repeat(20) { Thread.sleep(10) }
        assertEquals("the second read must wait for the first", 1, store.inside.get())

        store.release(profileA)
        awaitUntil { store.inside.get() == 0 && store.finished.isNotEmpty() }
    }

    @Test
    fun `switching profile clears the previous rows before the new ones arrive`() {
        val store = BlockingStore().apply {
            putPid(profileA, name = "From A")
            putPid(profileB, name = "From B")
        }
        val editing = editingOf(store)
        editing.selectProfile(profileA)
        awaitUntil { editing.ui.value.pids.isNotEmpty() }
        assertEquals(profileA, editing.ui.value.selection.profile)

        store.hold(profileB)
        editing.selectProfile(profileB)
        awaitUntil { store.started.contains(profileB.key()) }

        assertEquals("B's rows must not appear before its query returns", emptyList<PidRecord>(), editing.ui.value.pids)
        assertEquals(profileB, editing.ui.value.selection.profile)

        store.release(profileB)
        awaitUntil { editing.ui.value.pids.isNotEmpty() }
        assertEquals(listOf("From B"), editing.ui.value.pids.map { it.name })
    }

    @Test
    fun `a save goes to the profile that was selected when it was submitted`() {
        val store = BlockingStore().apply {
            putPid(profileA, name = "From A")
            putPid(profileB, name = "From B")
        }
        val editing = editingOf(store)
        editing.selectProfile(profileB)
        awaitUntil { editing.ui.value.selection.profile == profileB }

        val saved = AtomicBoolean(false)
        editing.savePid(null, PidForm(command = "010C", name = "Engine speed")) { saved.set(true) }
        // The user moves away while the save is still queued.
        editing.selectProfile(profileA)

        awaitUntil { saved.get() }
        assertEquals("the write must keep its own profile", profileB.docKey, store.saved.toList().single().docKey)
        assertEquals(profileB.shard, store.saved.toList().single().shard)
        assertEquals("navigation must not be undone by the save", profileA, editing.ui.value.selection.profile)
        awaitUntil { editing.ui.value.pids.isNotEmpty() }
        assertEquals(
            "B's saved rows must never be published beneath A's heading",
            listOf("From A"),
            editing.ui.value.pids.map { it.name },
        )
        assertEquals(listOf(profileA.docKey), editing.ui.value.pids.map { it.docKey }.distinct())
    }

    @Test
    fun `a rejected save leaves the form and the state intact and reports no success`() {
        val store = BlockingStore().apply { putPid(profileA, name = "From A") }
        val editing = editingOf(store)
        editing.selectProfile(profileA)
        awaitUntil { editing.ui.value.selection.profile == profileA }

        val saved = AtomicBoolean(false)
        editing.savePid(null, PidForm(command = "010C", name = "Engine speed", divisor = "0")) { saved.set(true) }

        awaitUntil { editing.ui.value.message != null }
        assertEquals("Divisor must not be zero.", editing.ui.value.message)
        awaitUntil { !editing.ui.value.saving }
        assertFalse("a rejected save must not report success", saved.get())
        assertEquals("the selection must be untouched", profileA, editing.ui.value.selection.profile)
        assertTrue("nothing may reach the store", store.saved.isEmpty())
    }

    @Test
    fun `a database failure is reported and reports no success`() {
        val store = BlockingStore().apply {
            putPid(profileA, name = "From A")
            failSave = "That profile no longer exists."
        }
        val editing = editingOf(store)
        editing.selectProfile(profileA)
        awaitUntil { editing.ui.value.selection.profile == profileA }

        val saved = AtomicBoolean(false)
        editing.savePid(null, PidForm(command = "010C", name = "Engine speed")) { saved.set(true) }

        awaitUntil { editing.ui.value.message != null }
        assertEquals("That profile no longer exists.", editing.ui.value.message)
        assertFalse(saved.get())
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun `editing an existing pid keeps the stored conversion metadata`() {
        val store = BlockingStore().apply { putPid(profileA, name = "From A") }
        val existing = PidRecord(
            shard = profileA.shard,
            docKey = profileA.docKey,
            seq = 0,
            command = "010C",
            name = "From A",
            shortName = null,
            header = null,
            details = PidDetails(pidId = 12, type = 2, unit = 14, multiplier = 0.25, divisor = 2.0),
        )
        val editing = editingOf(store)
        editing.selectProfile(profileA)
        awaitUntil { editing.ui.value.selection.profile == profileA }

        editing.savePid(existing, PidForm(command = "010C", name = "From A"))
        awaitUntil { store.saved.isNotEmpty() }

        val written = store.saved.toList().single().details
        assertEquals(12L, written.pidId)
        assertEquals(2, written.type)
        assertEquals(14, written.unit)
        assertEquals(0.25, written.multiplier!!, 0.0)
        assertEquals(2.0, written.divisor!!, 0.0)
    }

    @Test
    fun `saving a pid preserves the active filter`() {
        val store = BlockingStore().apply { putPid(profileA, name = "Engine speed") }
        val editing = editingOf(store)
        editing.selectProfile(profileA)
        awaitUntil { editing.ui.value.pids.isNotEmpty() }
        editing.filterPids("rpm")
        awaitUntil { editing.ui.value.pidQuery == "rpm" }

        editing.savePid(null, PidForm(command = "010C", name = "Engine speed"))
        awaitUntil { store.saved.isNotEmpty() && store.pidFilters.lastOrNull() == "rpm" }

        assertEquals("rpm", editing.ui.value.pidQuery)
        assertEquals("rpm", store.pidFilters.last())
    }

    @Test
    fun `dtc results keep the executed query and expose a genuine empty result`() {
        val editing = editingOf(BlockingStore())
        editing.findDtc("p0301")
        awaitUntil { editing.ui.value.dtcQuery == "P0301" && !editing.ui.value.loading }

        assertEquals("P0301", editing.ui.value.dtcQuery)
        assertTrue("the completed lookup has no descriptions", editing.ui.value.dtcResults.isEmpty())
    }

    @Test
    fun `deleted records leave the lists they were shown in`() {
        val store = BlockingStore()
        store.models += listOf(VehicleModel(1, 1, "Kept"), VehicleModel(2, 1, "Doomed"))
        store.profiles += listOf(profileA, profileB)
        store.dtcs += listOf(DtcRecord("S", 0, "P0301", "Kept"), DtcRecord("S", 1, "P0301", "Doomed"))
        val editing = editingOf(store)
        editing.selectBrand(Brand(1, "Test brand"))
        awaitUntil { editing.ui.value.models.size == 2 }
        editing.deleteModel(store.models[1])
        awaitUntil { editing.ui.value.models.map { it.name } == listOf("Kept") }

        editing.selectModel(store.models[0])
        awaitUntil { editing.ui.value.profiles.size == 2 }
        editing.removeProfile(profileB)
        awaitUntil { editing.ui.value.profiles == listOf(profileA) }
        assertEquals("the profile is taken off the model it was shown under", listOf(1L to profileB), store.removedProfiles.toList())

        editing.findDtc("P0301")
        awaitUntil { editing.ui.value.dtcResults.size == 2 }
        editing.deleteDtc(store.dtcs[1])
        awaitUntil { editing.ui.value.dtcResults.map { it.description } == listOf("Kept") }
    }

    @Test
    fun `a rejected delete keeps the row and its dialog`() {
        val store = BlockingStore().apply { failDelete = "That brand no longer exists." }
        val editing = editingOf(store)
        val closed = AtomicBoolean(false)
        editing.deleteBrand(Brand(1, "Test brand")) { closed.set(true) }
        awaitUntil { editing.ui.value.message == "That brand no longer exists." && !editing.ui.value.saving }
        assertFalse(closed.get())
    }

    private fun editingOf(store: CatalogStore) = CatalogEditing(store, scope, Dispatchers.Default)

    private fun ProfileSummary.key(): Pair<Int, String> = shard to docKey

    private fun awaitUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(10)
        }
        throw AssertionError("condition never became true")
    }

    /** A store that can hold one profile's query open like a slow SQLite read. */
    private class BlockingStore : CatalogStore {
        private val rows = ConcurrentHashMap<Pair<Int, String>, MutableList<PidRecord>>()
        private val gates = ConcurrentHashMap<Pair<Int, String>, CountDownLatch>()
        val started: MutableSet<Pair<Int, String>> = ConcurrentHashMap.newKeySet()
        val finished: MutableSet<Pair<Int, String>> = ConcurrentHashMap.newKeySet()
        val saved = java.util.Collections.synchronizedList(mutableListOf<PidRecord>())
        val pidFilters = java.util.Collections.synchronizedList(mutableListOf<String>())
        val inside = AtomicInteger(0)
        val brands = java.util.Collections.synchronizedList(mutableListOf<String>())

        val models = java.util.concurrent.CopyOnWriteArrayList<VehicleModel>()
        val profiles = java.util.concurrent.CopyOnWriteArrayList<ProfileSummary>()
        val dtcs = java.util.concurrent.CopyOnWriteArrayList<DtcRecord>()
        val removedProfiles = java.util.concurrent.CopyOnWriteArrayList<Pair<Long, ProfileSummary>>()

        @Volatile var failSave: String? = null

        @Volatile var failDelete: String? = null

        fun putPid(profile: ProfileSummary, name: String) {
            rows[profile.key()] = mutableListOf(
                PidRecord(profile.shard, profile.docKey, 0, "010C", name, null, null, PidDetails()),
            )
        }

        fun hold(profile: ProfileSummary) {
            gates[profile.key()] = CountDownLatch(1)
        }

        fun release(profile: ProfileSummary) {
            gates.remove(profile.key())?.countDown()
        }

        override fun stats(): CatalogStats = CatalogStats(1, 1, 2, rows.values.sumOf { it.size }, 0)

        override fun brands(filter: String): List<Brand> =
            brands.toList().filter { it.contains(filter, ignoreCase = true) }.mapIndexed { i, name -> Brand(i + 1L, name) }
                .ifEmpty { listOf(Brand(1, "Test brand")) }

        override fun models(brandId: Long, filter: String): List<VehicleModel> =
            models.toList().ifEmpty { listOf(VehicleModel(1, brandId, "Test model")) }

        override fun profilesForModel(modelId: Long): List<ProfileSummary> = profiles.toList()

        override fun pids(shard: Int, docKey: String, filter: String): List<PidRecord> {
            val key = shard to docKey
            pidFilters += filter
            inside.incrementAndGet()
            try {
                started += key
                gates[key]?.await(10, TimeUnit.SECONDS)
                finished += key
                return rows[key].orEmpty().toList()
            } finally {
                inside.decrementAndGet()
            }
        }

        override fun findDtc(code: String): List<DtcRecord> = dtcs.toList()

        override fun addBrand(name: String): Long {
            brands += name
            return brands.size.toLong()
        }

        override fun renameBrand(id: Long, name: String) = Unit

        override fun addModel(brandId: Long, name: String): Long = 1

        override fun renameModel(id: Long, name: String) = Unit

        override fun addProfile(modelId: Long, alias: String): ProfileSummary =
            ProfileSummary(90, "9", null, 0, listOf(alias))

        override fun savePid(record: PidRecord) {
            failSave?.let { throw IllegalStateException(it) }
            saved += record
            rows.getOrPut(record.shard to record.docKey) { mutableListOf() } += record
        }

        override fun deletePid(record: PidRecord) = Unit

        override fun deleteBrand(id: Long) {
            failDelete?.let { throw IllegalStateException(it) }
        }

        override fun deleteModel(id: Long) {
            models.removeIf { it.id == id }
        }

        override fun removeProfile(modelId: Long, profile: ProfileSummary) {
            removedProfiles += modelId to profile
            profiles -= profile
        }

        override fun deleteDtc(record: DtcRecord) {
            dtcs -= record
        }

        override fun addDtc(source: String, code: String, description: String): DtcRecord =
            DtcRecord(source, 0, code, description)

        private fun ProfileSummary.key(): Pair<Int, String> = shard to docKey
    }
}
