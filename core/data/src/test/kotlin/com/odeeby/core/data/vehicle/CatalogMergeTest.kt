package com.odeeby.core.data.vehicle

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CatalogMergeTest {
    private lateinit var context: Context
    private lateinit var user: File
    private lateinit var baseline: File
    private lateinit var bundled: File

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        user = context.getDatabasePath("merge-user.db")
        baseline = context.getDatabasePath("merge-baseline.db")
        bundled = context.getDatabasePath("merge-bundled.db")
        listOf(user, baseline, bundled).forEach(File::delete)
        createDatabase(baseline)
        createDatabase(user)
        createDatabase(bundled)

        edit(user) {
            // User renames, additions and deletions must all win over the old baseline.
            execSQL("UPDATE brands SET name = 'User brand' WHERE id = 1")
            execSQL("INSERT INTO brands VALUES (3, 'User added brand')")
            execSQL("DELETE FROM models WHERE id = 11")
            execSQL("DELETE FROM brands WHERE id = 2")
            execSQL("UPDATE models SET name = 'User model' WHERE id = 10")
            execSQL("INSERT INTO models VALUES (30, 3, 'User added model')")
            execSQL("UPDATE pids SET name = 'User PID' WHERE shard = 1 AND doc_key = 'base' AND seq = 0")
            execSQL("INSERT INTO profiles VALUES (90, 'custom', 1, '[\"user-alias\"]', '{\"custom\":true}')")
            execSQL("INSERT INTO pids VALUES (90, 'custom', 0, 'Custom PID', '{}')")
            execSQL("INSERT INTO profile_aliases VALUES ('user-alias', 90, 'custom')")
            execSQL("INSERT INTO catalog VALUES (30, 'user-alias')")
        }
        edit(bundled) {
            // Unedited rows take bundled corrections and additions.
            execSQL("UPDATE brands SET name = 'Corrected bundled brand' WHERE id = 1")
            execSQL("INSERT INTO brands VALUES (4, 'New bundled brand')")
            execSQL("UPDATE models SET name = 'Corrected bundled model' WHERE id = 10")
            execSQL("INSERT INTO models VALUES (40, 4, 'New bundled model')")
            execSQL("UPDATE profiles SET pid_count = 7 WHERE shard = 1 AND doc_key = 'base'")
            execSQL("UPDATE pids SET name = 'Corrected bundled PID' WHERE shard = 1 AND doc_key = 'base' AND seq = 0")
            execSQL("INSERT INTO pids VALUES (1, 'base', 1, 'New bundled PID', '{}')")
            execSQL("UPDATE dtcs SET description = 'Corrected description' WHERE source = 'S' AND seq = 0")
            execSQL("INSERT INTO dtcs VALUES ('S', 1, 'P0002', 'New description')")
        }
    }

    @After
    fun tearDown() {
        listOf(user, baseline, bundled).forEach(File::delete)
    }

    @Test
    fun update_preserves_every_user_edit_and_applies_bundled_changes() {
        CatalogAssetInstaller.mergeUserEdits(user, baseline, bundled)

        assertEquals(listOf(1L, 3L, 4L), longs("SELECT id FROM brands ORDER BY id"))
        assertEquals("User brand", string("SELECT name FROM brands WHERE id = 1"))
        assertEquals(listOf(10L, 30L, 40L), longs("SELECT id FROM models ORDER BY id"))
        assertEquals("User model", string("SELECT name FROM models WHERE id = 10"))
        assertEquals(7, integer("SELECT pid_count FROM profiles WHERE shard = 1 AND doc_key = 'base'"))
        assertEquals("User PID", string("SELECT name FROM pids WHERE shard = 1 AND doc_key = 'base' AND seq = 0"))
        assertEquals("New bundled PID", string("SELECT name FROM pids WHERE shard = 1 AND doc_key = 'base' AND seq = 1"))
        assertEquals("Custom PID", string("SELECT name FROM pids WHERE shard = 90 AND doc_key = 'custom' AND seq = 0"))
        assertEquals("Corrected description", string("SELECT description FROM dtcs WHERE source = 'S' AND seq = 0"))
        assertEquals("New description", string("SELECT description FROM dtcs WHERE source = 'S' AND seq = 1"))
        assertEquals(1, integer("SELECT count(*) FROM profile_aliases WHERE alias = 'user-alias'"))
        assertEquals(1, integer("SELECT count(*) FROM catalog WHERE model_id = 30 AND alias = 'user-alias'"))
        assertFalse("the user-deleted model must stay deleted", exists("SELECT 1 FROM models WHERE id = 11"))
        assertTrue("the new bundled model must be present", exists("SELECT 1 FROM models WHERE id = 40"))
    }

    @Test
    fun an_update_that_extends_deleted_records_leaves_no_orphans() {
        edit(user) {
            execSQL("DELETE FROM catalog WHERE alias = 'base'")
            execSQL("DELETE FROM pids WHERE doc_key = 'base'")
            execSQL("DELETE FROM profile_aliases WHERE doc_key = 'base'")
            execSQL("DELETE FROM profiles WHERE doc_key = 'base'")
        }
        edit(bundled) {
            // The user deleted brand 2 and the base profile; this update extends both.
            execSQL("INSERT INTO models VALUES (50, 2, 'New model of a deleted brand')")
            execSQL("INSERT INTO profile_aliases VALUES ('base-2', 1, 'base')")
            execSQL("INSERT INTO catalog VALUES (50, 'base-2')")
        }

        CatalogAssetInstaller.mergeUserEdits(user, baseline, bundled)

        assertFalse(exists("SELECT 1 FROM models WHERE brand_id = 2"))
        assertFalse(exists("SELECT 1 FROM catalog WHERE model_id = 50"))
        assertFalse(exists("SELECT 1 FROM pids WHERE doc_key = 'base'"))
        assertFalse(exists("PRAGMA foreign_key_check"))
        assertTrue("the user's own model must stay", exists("SELECT 1 FROM models WHERE id = 30"))
        assertTrue("the user's own PID must stay", exists("SELECT 1 FROM pids WHERE doc_key = 'custom'"))
    }

    private fun createDatabase(file: File) {
        file.parentFile?.mkdirs()
        edit(file) {
            SCHEMA.forEach { statement -> execSQL(statement) }
            execSQL("INSERT INTO brands VALUES (1, 'Bundled brand'), (2, 'Delete me')")
            execSQL("INSERT INTO models VALUES (10, 1, 'Bundled model'), (11, 2, 'Deleted model')")
            execSQL("INSERT INTO profiles VALUES (1, 'base', 1, '[\"base\"]', '{}')")
            execSQL("INSERT INTO pids VALUES (1, 'base', 0, 'Bundled PID', '{}')")
            execSQL("INSERT INTO profile_aliases VALUES ('base', 1, 'base')")
            execSQL("INSERT INTO catalog VALUES (10, 'base')")
            execSQL("INSERT INTO dtcs VALUES ('S', 0, 'P0001', 'Old description')")
        }
    }

    private fun edit(file: File, block: SQLiteDatabase.() -> Unit) {
        SQLiteDatabase.openOrCreateDatabase(file, null).use(block)
    }

    private fun string(sql: String): String = SQLiteDatabase.openDatabase(bundled.path, null, SQLiteDatabase.OPEN_READONLY).use {
        it.rawQuery(sql, null).use { cursor ->
            cursor.moveToFirst()
            cursor.getString(0)
        }
    }

    private fun integer(sql: String): Int = SQLiteDatabase.openDatabase(bundled.path, null, SQLiteDatabase.OPEN_READONLY).use {
        it.rawQuery(sql, null).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }
    }

    private fun longs(sql: String): List<Long> = SQLiteDatabase.openDatabase(bundled.path, null, SQLiteDatabase.OPEN_READONLY).use {
        it.rawQuery(sql, null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getLong(0))
            }
        }
    }

    private fun exists(sql: String): Boolean = SQLiteDatabase.openDatabase(bundled.path, null, SQLiteDatabase.OPEN_READONLY).use {
        it.rawQuery(sql, null).use { cursor -> cursor.moveToFirst() }
    }

    companion object {
        private val SCHEMA = listOf(
            "CREATE TABLE brands (id INTEGER PRIMARY KEY, name TEXT NOT NULL)",
            "CREATE TABLE models (id INTEGER PRIMARY KEY, brand_id INTEGER NOT NULL, name TEXT NOT NULL)",
            "CREATE TABLE profiles (shard INTEGER NOT NULL, doc_key TEXT NOT NULL, pid_count INTEGER NOT NULL, " +
                "aliases_json TEXT NOT NULL, metadata_json TEXT NOT NULL, PRIMARY KEY (shard, doc_key))",
            "CREATE TABLE pids (shard INTEGER NOT NULL, doc_key TEXT NOT NULL, seq INTEGER NOT NULL, name TEXT, " +
                "raw_json TEXT NOT NULL, PRIMARY KEY (shard, doc_key, seq), " +
                "FOREIGN KEY (shard, doc_key) REFERENCES profiles(shard, doc_key))",
            "CREATE TABLE profile_aliases (alias TEXT PRIMARY KEY, shard INTEGER NOT NULL, doc_key TEXT NOT NULL, " +
                "FOREIGN KEY (shard, doc_key) REFERENCES profiles(shard, doc_key))",
            "CREATE TABLE catalog (model_id INTEGER NOT NULL, alias TEXT NOT NULL, PRIMARY KEY (model_id, alias))",
            "CREATE TABLE dtcs (source TEXT NOT NULL, seq INTEGER NOT NULL, code TEXT NOT NULL, " +
                "description TEXT NOT NULL, PRIMARY KEY (source, seq))",
        )
    }
}
