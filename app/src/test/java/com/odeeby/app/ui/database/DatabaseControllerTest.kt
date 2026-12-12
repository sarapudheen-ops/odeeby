package com.odeeby.app.ui.database

import com.odeeby.core.data.vehicle.Brand
import com.odeeby.core.data.vehicle.CatalogStats
import com.odeeby.core.data.vehicle.CatalogStore
import com.odeeby.core.data.vehicle.DtcRecord
import com.odeeby.core.data.vehicle.PidDetails
import com.odeeby.core.data.vehicle.PidRecord
import com.odeeby.core.data.vehicle.ProfileSummary
import com.odeeby.core.data.vehicle.VehicleModel
import com.odeeby.core.data.vehicle.WorkshopBackup
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class DatabaseControllerTest {
    /** Deliberately non-cooperative, like an in-progress SQLite operation. */
    private class Gate {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)

        fun hold() {
            started.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS)) { "Test did not release the query" }
        }
    }

    private class Store : CatalogStore {
        val brand = Brand(1, "Test")
        val model = VehicleModel(2, 1, "Car")
        val rows = mutableListOf(row("a"), row("b"))
        var queries: Gate? = null
        var pendingWrite: Gate? = null
        var attempted = 0
        var failSave = false
        var saved: PidRecord? = null

        private fun row(key: String) = PidRecord(90, key, 1, "010C", "RPM $key", null, "7E0", PidDetails(unit = 2), "revision $key")

        override fun brands(filter: String) = listOf(brand)
        override fun models(brandId: Long, filter: String) = listOf(model)
        override fun stats() = CatalogStats(1, 1, 2, rows.size, 0, workshop?.editCount?.toLong() ?: 0L)

        var workshop: WorkshopBackup? = null
        var restoreAttempts = 0

        override fun backup() = checkNotNull(workshop)

        override fun restore(backup: WorkshopBackup) {
            restoreAttempts++
            check(workshop == null)
            workshop = backup
        }

        override fun profilesForModel(modelId: Long) = listOf("a", "b").map { key ->
            ProfileSummary(90, key, null, rows.count { it.docKey == key }, listOf(key))
        }

        override fun pids(shard: Int, docKey: String, filter: String): List<PidRecord> {
            if (filter == "HOLD") queries?.hold()
            return rows.filter { it.docKey == docKey && it.name.orEmpty().contains(filter) }
        }

        override fun findDtc(code: String): List<DtcRecord> {
            if (code == "P0301") queries?.hold()
            return if (code == "UNKNOWN") emptyList() else listOf(DtcRecord("Test", 0, code, "Description $code"))
        }

        override fun savePid(record: PidRecord) {
            attempted++
            pendingWrite?.hold()
            check(!failSave) { "Write refused" }
            saved = record
            rows[rows.indexOfFirst { it.docKey == record.docKey && it.seq == record.seq }] = record
        }

        override fun deletePid(record: PidRecord) {
            check(rows.remove(record))
        }

        override fun addBrand(name: String) = error("Unexpected add")
        override fun renameBrand(brand: Brand, name: String) = error("Unexpected rename")
        override fun addModel(brandId: Long, name: String) = error("Unexpected add")
        override fun renameModel(model: VehicleModel, name: String) = error("Unexpected rename")
        override fun createProfile(modelId: Long, requestedAlias: String) = error("Unexpected add")
        override fun copyProfile(modelId: Long, source: ProfileSummary, requestedAlias: String) = error("Unexpected copy")
        override fun addDtc(source: String, code: String, description: String) = error("Unexpected add")
    }

    private suspend fun DatabaseController.ready(): CatalogPage = ui.first { !it.loading }.page

    private suspend fun DatabaseController.openFirstProfile() {
        selectBrand(ready().brands.single())
        selectModel(ready().models.single())
        selectProfile(ready().profiles.first())
        assertEquals("a", ready().selection.profile?.docKey)
    }

    @Test
    fun `late lookup cannot relabel another result or erase a newer draft`() = runBlocking {
        withTimeout(8_000) {
            val held = Gate()
            val store = Store().apply { queries = held }
            val controller = DatabaseController(store, this)
            controller.ready()
            assertNull(controller.ui.value.lookup.submitted)
            controller.findDtc("p0301")
            held.started.await()
            controller.findDtc("p0420")
            controller.ready()
            controller.draft("p0500")
            held.release.countDown()
            coroutineContext.job.children.toList().joinAll()
            val result = controller.ui.value.lookup
            assertEquals("P0420", result.submitted)
            assertEquals("P0420", result.results.single().code)
            assertEquals("P0500", result.draft)
            controller.findDtc("unknown")
            controller.ready()
            assertEquals("UNKNOWN", controller.ui.value.lookup.submitted)
            assertTrue(controller.ui.value.lookup.results.isEmpty())
        }
    }

    @Test
    fun `a delayed filter cannot reverse Back or overwrite the next selection`() = runBlocking {
        withTimeout(8_000) {
            val held = Gate()
            val store = Store().apply { queries = held }
            val controller = DatabaseController(store, this)
            controller.openFirstProfile()
            controller.filterPids("HOLD")
            held.started.await()
            controller.backToProfiles()
            assertNull(controller.ready().selection.profile)
            controller.selectProfile(controller.ui.value.page.profiles.last())
            controller.ready()
            held.release.countDown()
            coroutineContext.job.children.toList().joinAll()
            assertEquals("b", controller.ui.value.page.selection.profile?.docKey)
            assertEquals("RPM b", controller.ui.value.page.pids.single().name)
        }
    }

    @Test
    fun `an old form and a stale row never retarget the same sequence in another profile`() = runBlocking {
        withTimeout(8_000) {
            val store = Store()
            val controller = DatabaseController(store, this)
            controller.openFirstProfile()
            val a = controller.ready()
            val editor = CatalogEditor.Pid(requireNotNull(a.selection.profile), a.pids.single())
            controller.open(editor)
            controller.change(1, "Edit A")
            controller.backToProfiles()
            controller.selectProfile(controller.ready().profiles.last())
            val b = controller.ready()
            controller.save(editor)
            assertNotNull(controller.ui.value.formError)
            controller.dismiss()
            controller.open(CatalogEditor.Pid(requireNotNull(b.selection.profile), a.pids.single()))
            controller.save(editor)
            assertNull(controller.ui.value.editor)
            assertEquals(0, store.attempted)
            assertEquals("RPM b", b.pids.single().name)
        }
    }

    @Test
    fun `bad numbers and failed writes preserve the form and blank clears the optional unit`() = runBlocking {
        withTimeout(8_000) {
            val store = Store()
            val controller = DatabaseController(store, this)
            controller.openFirstProfile()
            val page = controller.ready()
            val editor = CatalogEditor.Pid(requireNotNull(page.selection.profile), page.pids.single())
            controller.open(editor)
            for (bad in listOf("error", "123456789123456789", "3.5")) {
                controller.change(4, bad)
                controller.save(editor)
                controller.ready()
                assertSame(editor, controller.ui.value.editor)
                assertNotNull(controller.ui.value.formError)
                assertEquals(bad, controller.ui.value.formValues[4])
            }
            controller.change(4, "")
            controller.change(6, "NaN")
            controller.save(editor)
            controller.ready()
            assertNotNull(controller.ui.value.formError)
            assertEquals(0, store.attempted)
            store.failSave = true
            controller.change(6, "")
            controller.change(1, "Changed")
            controller.save(editor)
            controller.ready()
            assertEquals("Write refused", controller.ui.value.formError)
            assertEquals("Changed", controller.ui.value.formValues[1])
            store.failSave = false
            controller.save(editor)
            controller.ready()
            assertNull(controller.ui.value.editor)
            val saved = requireNotNull(store.saved)
            assertEquals("revision a", saved.revision)
            assertNull(saved.details.unit)
            assertEquals("Changed", saved.name)
        }
    }

    @Test
    fun `duplicate taps and navigation cannot race a pending write and the filter still applies`() = runBlocking {
        withTimeout(8_000) {
            val held = Gate()
            val store = Store().apply { pendingWrite = held }
            val controller = DatabaseController(store, this)
            controller.openFirstProfile()
            controller.filterPids("RPM")
            val page = controller.ready()
            val editor = CatalogEditor.Pid(requireNotNull(page.selection.profile), page.pids.single())
            controller.open(editor)
            controller.change(1, "Speed")
            controller.save(editor)
            held.started.await()
            controller.save(editor)
            controller.dismiss()
            controller.backToBrands()
            assertSame(editor, controller.ui.value.editor)
            assertTrue(controller.ui.value.saving)
            held.release.countDown()
            val saved = controller.ready()
            assertEquals(1, store.attempted)
            assertEquals("RPM", saved.filters.pids)
            assertTrue(saved.pids.isEmpty())
            assertEquals("a", saved.selection.profile?.docKey)
        }
    }

    @Test
    fun `wrong confirmation retains the dialog and successful delete refreshes parent counts`() = runBlocking {
        withTimeout(8_000) {
            val store = Store()
            val controller = DatabaseController(store, this)
            controller.openFirstProfile()
            val page = controller.ready()
            val editor = CatalogEditor.Delete(requireNotNull(page.selection.profile), page.pids.single())
            controller.open(editor)
            controller.change(0, "REMOVE")
            controller.save(editor)
            controller.ready()
            assertSame(editor, controller.ui.value.editor)
            assertNotNull(controller.ui.value.formError)
            assertEquals(2, store.rows.size)
            controller.change(0, "DELETE")
            controller.save(editor)
            assertEquals(0, controller.ready().selection.profile?.pidCount)
            assertEquals(1, controller.ui.value.stats?.pids)
            controller.backToProfiles()
            assertEquals(listOf(0, 1), controller.ready().profiles.map { it.pidCount })
            assertFalse(controller.ui.value.saving)
        }
    }

    private fun workshopFile(): ByteArray {
        val base = "fbdeb4b5ed8112d739793ee523a5995743873d1ac90d4b7459f4843f5347e2c6"
        val brand = """{"type":"brand","id":190,"before":null,"name":"Workshop"}"""
        val payload = "$base\n$brand".encodeToByteArray()
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use {
            it.writeBytes("ODEEBY-WORKSHOP/1\n")
            it.writeInt(payload.size)
            it.write(MessageDigest.getInstance("SHA-256").digest(payload))
            it.write(payload)
        }
        return buffer.toByteArray()
    }

    @Test
    fun `restore needs the reviewed bytes and confirmation once and refreshes both panels`() = runBlocking {
        withTimeout(8_000) {
            val store = Store()
            val controller = DatabaseController(store, this)
            controller.openFirstProfile()
            controller.findDtc("P0301")
            controller.ready()
            controller.reviewBackup { workshopFile().inputStream() }
            controller.ready()
            val dismissed = requireNotNull(controller.ui.value.backup.pending)
            controller.dismissBackup()
            controller.restoreBackup(dismissed)
            val source = workshopFile()
            controller.reviewBackup { source.inputStream() }
            controller.ready()
            controller.restoreBackup(dismissed)
            assertEquals(0, store.restoreAttempts)
            source.fill(0)
            val approved = requireNotNull(controller.ui.value.backup.pending)
            controller.restoreBackup(approved)
            controller.restoreBackup(approved)
            controller.open(CatalogEditor.BrandName())
            val page = controller.ready()
            assertEquals(1, store.restoreAttempts)
            assertSame(approved, store.workshop)
            assertEquals(CatalogSelection(), page.selection)
            assertEquals(DtcLookup(), controller.ui.value.lookup)
            assertEquals(1L, controller.ui.value.stats?.trackedEdits)
            assertNull(controller.ui.value.editor)
            assertNull(controller.ui.value.backup.pending)
            assertNotNull(controller.ui.value.backup.notice)
            controller.reviewBackup { throw AssertionError("Should not import over existing edits") }
        }
    }

    @Test
    fun `corrupt files and provider errors never cause a restore or expose untrusted text`() = runBlocking {
        withTimeout(8_000) {
            val store = Store()
            val controller = DatabaseController(store, this)
            controller.ready()
            controller.reviewBackup { byteArrayOf(1, 2, 3).inputStream() }
            controller.ready()
            assertNull(controller.ui.value.backup.pending)
            assertNotNull(controller.ui.value.backup.problem)
            controller.reviewBackup { error("sensitive provider message") }
            controller.ready()
            assertFalse(requireNotNull(controller.ui.value.backup.problem).contains("sensitive"))
            assertEquals(0, store.restoreAttempts)
        }
    }

    @Test
    fun `export reports success only after reading the saved file back intact`() = runBlocking {
        withTimeout(8_000) {
            val store = Store().apply { workshop = WorkshopBackup.readFrom(workshopFile().inputStream()) }
            val controller = DatabaseController(store, this)
            controller.ready()
            controller.exportBackup({ ByteArrayOutputStream() }) { byteArrayOf().inputStream() }
            controller.ready()
            assertNotNull(controller.ui.value.backup.problem)
            assertNull(controller.ui.value.backup.notice)
            val saved = ByteArrayOutputStream()
            controller.exportBackup({ saved }) { saved.toByteArray().inputStream() }
            controller.ready()
            assertTrue(workshopFile().contentEquals(saved.toByteArray()))
            assertNull(controller.ui.value.backup.problem)
            assertNotNull(controller.ui.value.backup.notice)
        }
    }
}
