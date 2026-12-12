package com.odeeby.app

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import com.odeeby.core.data.vehicle.CatalogStats
import com.odeeby.core.data.vehicle.VehicleCatalog
import com.odeeby.core.data.vehicle.WorkshopBackup
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/** Install from the target APK, not the library test harness's asset directory. */
class BundledCatalogTest {
    @Test
    fun a_model_local_copy_preserves_the_bundled_profile_every_alias_and_hidden_metadata() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val assets = app.assets.list("").orEmpty()
        assertTrue(
            "Missing catalog in target APK: ${assets.joinToString()}",
            "vehicle_catalog.db" in assets || "vehicle_catalog.db.gz" in assets,
        )
        // Never open or delete the app's database, even when run on a nonempty installation.
        val folder = File(app.cacheDir, "catalog-install-test")
        folder.deleteRecursively()
        check(folder.mkdirs())
        val context = object : ContextWrapper(app) {
            override fun getDatabasePath(name: String): File = File(folder, name)
        }
        val file = context.getDatabasePath("vehicle_catalog.db")
        val interrupted = File(folder, "${file.name}.installing")
        interrupted.writeText("partial")
        try {
            exercise(context, file)
            assertFalse(interrupted.exists())
            val bytes = ByteArrayOutputStream()
            VehicleCatalog(context).use { reopened ->
                verifyIsolation(reopened)
                reopened.backup().writeTo(bytes)
            }
            // Only three operations, not all 179 source rows or the entire catalog.
            assertTrue(bytes.size() in 1..4096)
            val backup = WorkshopBackup.readFrom(bytes.toByteArray().inputStream())
            assertEquals(3, backup.editCount)
            val second = object : ContextWrapper(app) {
                override fun getDatabasePath(name: String): File = File(folder, "recovery/$name")
            }
            VehicleCatalog(second).use { it.restore(backup) }
            VehicleCatalog(second).use { recovered ->
                verifyIsolation(recovered)
                recovered.backup().verify(bytes.toByteArray().inputStream())
                assertThrows(IllegalStateException::class.java) { recovered.restore(backup) }
            }
        } finally {
            folder.deleteRecursively()
        }
    }

    private fun verifyIsolation(catalog: VehicleCatalog) {
        val copied = catalog.profilesForModel(JUNIOR).single { it.editable }
        assertEquals(178, copied.pidCount)
        assertEquals("Junior workshop", copied.aliases.single())
        assertTrue(catalog.pids(copied.shard, copied.docKey).none { it.seq == 0 })
        assertTrue(catalog.profilesForModel(JUMPY).none { it.editable })
        assertEquals(179, catalog.pids(1, "51").size)
        assertEquals(3L, catalog.stats().trackedEdits)
    }

    private fun exercise(context: Context, file: File) {
        VehicleCatalog(context).use { catalog ->
            assertEquals(CatalogStats(189, 2863, 1338, 128915, 51294, trackedEdits = 0), catalog.stats())
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                assertEquals(2, db.version)
                db.rawQuery("SELECT value FROM odeeby_metadata WHERE key = 'base_sha256'", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("fbdeb4b5ed8112d739793ee523a5995743873d1ac90d4b7459f4843f5347e2c6", cursor.getString(0))
                }
            }
            val source = catalog.profilesForModel(JUNIOR).single { it.shard == 1 && it.docKey == "51" }
            assertTrue(source in catalog.profilesForModel(JUMPY))
            val original = catalog.pids(source.shard, source.docKey).first()
            assertThrows(IllegalArgumentException::class.java) { catalog.savePid(original.copy(name = "Unsafe")) }
            assertThrows(IllegalArgumentException::class.java) { catalog.deletePid(original) }
            assertThrows(IllegalArgumentException::class.java) { catalog.savePid(original.copy(seq = -1)) }
            val copy = catalog.copyProfile(JUNIOR, source, "Junior workshop")
            assertEquals(179, copy.pidCount)
            val row = catalog.pids(copy.shard, copy.docKey).first()
            catalog.savePid(row.copy(name = "Workshop coolant", header = "", details = row.details.copy(unit = null)))
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT bcm, raw_json FROM pids WHERE shard = 90 AND seq = 0", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    val json = JSONObject(cursor.getString(1))
                    assertEquals(cursor.getString(0), json.getString("BCM"))
                    assertEquals("Workshop coolant", json.getString("NM"))
                    assertFalse(json.has("HDR"))
                    assertFalse(json.has("UN"))
                }
            }
            val updated = catalog.pids(copy.shard, copy.docKey).first()
            assertEquals("Workshop coolant", updated.name)
            catalog.deletePid(updated)
            assertEquals(original, catalog.pids(source.shard, source.docKey).first())
        }
    }

    private companion object {
        const val JUNIOR = 12L
        const val JUMPY = 264L
    }
}
