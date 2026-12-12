package com.odeeby.core.data.vehicle

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Actual compressed app asset, including the 23-model profile used in the audit. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BundledCatalogTest {
    @Test
    fun a_model_local_copy_preserves_the_bundled_profile_every_alias_and_hidden_metadata() {
        val context: Context = RuntimeEnvironment.getApplication()
        val file = context.getDatabasePath("vehicle_catalog.db")
        context.deleteDatabase(file.name)
        file.parentFile?.mkdirs()
        val interrupted = File(file.parentFile, "${file.name}.installing")
        interrupted.writeText("partial")
        try {
            exercise(context, file)
            assertFalse(interrupted.exists())
            VehicleCatalog(context).use { reopened ->
                val copied = reopened.profilesForModel(JUNIOR).single { it.editable }
                assertEquals(178, copied.pidCount)
                assertTrue(reopened.profilesForModel(JUMPY).none { it.editable })
                assertEquals(179, reopened.pids(1, "51").size)
            }
        } finally {
            context.deleteDatabase(file.name)
            interrupted.delete()
        }
    }

    private fun exercise(context: Context, file: File) {
        VehicleCatalog(context).use { catalog ->
            assertEquals(CatalogStats(189, 2863, 1338, 128915, 51294), catalog.stats())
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
