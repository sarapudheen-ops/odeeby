package com.odeeby.core.data.vehicle

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * Exercises editing against a small real SQLite database, not mocks.
 *
 * The SDK is pinned because the build stages exactly one android-all jar (see
 * `robolectricSdkJars` in the module build file) instead of downloading one at test time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VehicleCatalogTest {
    private lateinit var context: Context
    private lateinit var databaseFile: File

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        databaseFile = context.getDatabasePath(DATABASE_NAME)
        databaseFile.parentFile?.mkdirs()
        databaseFile.delete()
        SQLiteDatabase.openOrCreateDatabase(databaseFile, null).use { database ->
            SCHEMA.forEach(database::execSQL)
            // These editing tests use an already-current database, not the
            // large packaged-asset upgrade path covered by CatalogMergeTest.
            database.execSQL("PRAGMA user_version = 1")
        }
    }

    @After
    fun tearDown() {
        databaseFile.delete()
    }

    @Test
    fun custom_records_are_saved_and_can_be_read_again() {
        val catalog = VehicleCatalog(context)
        val brandId = catalog.addBrand("Test brand")
        val modelId = catalog.addModel(brandId, "Test model")
        val profile = catalog.createProfile(modelId, "test-alias")
        catalog.savePid(
            PidRecord(
                shard = profile.shard,
                docKey = profile.docKey,
                seq = -1,
                command = "010c",
                name = "Engine speed",
                shortName = "RPM",
                header = "7E0",
                details = PidDetails(multiplier = 0.25, unit = 12),
            ),
        )
        catalog.addDtc("custom", "p1234", "Test trouble code")
        catalog.close()

        val reopened = VehicleCatalog(context)
        assertEquals(1, reopened.brands().size)
        assertEquals(1, reopened.models(brandId).size)
        val profiles = reopened.profilesForModel(modelId)
        assertEquals(1, profiles.size)
        assertEquals(1, profiles[0].pidCount)
        val pids = reopened.pids(profile.shard, profile.docKey)
        assertEquals("010C", pids[0].command)
        assertEquals(0.25, pids[0].details.multiplier!!, 0.0001)
        assertEquals("Test trouble code", reopened.findDtc("P1234")[0].description)
        assertTrue(reopened.stats().pids == 1)
        reopened.close()
    }

    @Test
    fun editing_a_pid_preserves_its_original_metadata() {
        val catalog = VehicleCatalog(context)
        val brandId = catalog.addBrand("Test brand")
        val modelId = catalog.addModel(brandId, "Test model")
        val profile = catalog.createProfile(modelId, "test-alias")
        val original = PidRecord(
            profile.shard,
            profile.docKey,
            -1,
            "010C",
            "Engine speed",
            "RPM",
            "7E0",
            PidDetails(pidId = 77, type = 3, multiplier = 1.0),
        )
        catalog.savePid(original)
        SQLiteDatabase.openDatabase(databaseFile.path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("UPDATE pids SET raw_json = '{\"CMD\":\"010C\",\"CUSTOM\":\"keep\"}'")
        }
        catalog.savePid(original.copy(seq = 0, details = PidDetails(multiplier = 2.0)))

        val edited = catalog.pids(profile.shard, profile.docKey)[0]
        assertEquals(77L, edited.details.pidId)
        assertEquals(3, edited.details.type)
        SQLiteDatabase.openDatabase(databaseFile.path, null, SQLiteDatabase.OPEN_READONLY).use {
            val json = it.rawQuery("SELECT raw_json FROM pids", null).use { cursor ->
                cursor.moveToFirst()
                cursor.getString(0)
            }
            assertTrue(json.contains("CUSTOM"))
            assertTrue(json.contains("keep"))
        }
        catalog.close()
    }

    @Test
    fun a_failed_profile_count_update_rolls_back_the_pid_write() {
        val catalog = VehicleCatalog(context)
        val brandId = catalog.addBrand("Test brand")
        val modelId = catalog.addModel(brandId, "Test model")
        val profile = catalog.createProfile(modelId, "rollback-alias")
        SQLiteDatabase.openDatabase(databaseFile.path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL(
                "CREATE TRIGGER reject_count_update BEFORE UPDATE ON profiles " +
                    "BEGIN SELECT RAISE(ABORT, 'count update rejected'); END;",
            )
        }
        var rejected = false
        try {
            catalog.savePid(pid(profile, seq = -1, command = "010C", name = "Engine speed"))
        } catch (_: Exception) {
            rejected = true
        }
        assertTrue("the write must fail when the count cannot be updated", rejected)
        assertTrue("the inserted PID must roll back", catalog.pids(profile.shard, profile.docKey).isEmpty())
        assertEquals(0, catalog.profilesForModel(modelId).single().pidCount)
        catalog.close()
    }

    @Test
    fun a_failed_profile_count_update_rolls_back_a_pid_delete() {
        val catalog = VehicleCatalog(context)
        val brandId = catalog.addBrand("Test brand")
        val modelId = catalog.addModel(brandId, "Test model")
        val profile = catalog.createProfile(modelId, "rollback-alias")
        catalog.savePid(pid(profile, seq = -1, command = "010C", name = "Engine speed"))
        val stored = catalog.pids(profile.shard, profile.docKey).single()
        SQLiteDatabase.openDatabase(databaseFile.path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL(
                "CREATE TRIGGER reject_count_update BEFORE UPDATE ON profiles " +
                    "BEGIN SELECT RAISE(ABORT, 'count update rejected'); END;",
            )
        }
        var rejected = false
        try {
            catalog.deletePid(stored)
        } catch (_: Exception) {
            rejected = true
        }
        assertTrue("the delete must fail when the count cannot be updated", rejected)
        assertEquals("the deleted PID must roll back", 1, catalog.pids(profile.shard, profile.docKey).size)
        assertEquals(1, catalog.profilesForModel(modelId).single().pidCount)
        catalog.close()
    }

    @Test
    fun a_pid_cannot_be_saved_for_a_missing_profile() {
        val catalog = VehicleCatalog(context)
        try {
            val missing = ProfileSummary(shard = 90, docKey = "missing", profileId = null, pidCount = 0, aliases = emptyList())
            catalog.savePid(pid(missing, seq = -1, command = "010C", name = "Engine speed"))
        } catch (error: IllegalArgumentException) {
            assertEquals("That profile no longer exists.", error.message)
        } finally {
            SQLiteDatabase.openDatabase(databaseFile.path, null, SQLiteDatabase.OPEN_READONLY).use {
                assertEquals(
                    "an orphan PID must never be written",
                    0,
                    it.rawQuery("SELECT count(*) FROM pids", null).use { cursor ->
                        cursor.moveToFirst()
                        cursor.getInt(0)
                    },
                )
            }
            catalog.close()
        }
    }

    @Test
    fun a_pid_cannot_be_deleted_for_a_missing_profile() {
        val catalog = VehicleCatalog(context)
        try {
            val missing = ProfileSummary(shard = 90, docKey = "missing", profileId = null, pidCount = 0, aliases = emptyList())
            catalog.deletePid(pid(missing, seq = 0, command = "010C", name = "Engine speed"))
            throw AssertionError("a delete against a missing profile must be rejected")
        } catch (error: IllegalArgumentException) {
            assertEquals("That profile no longer exists.", error.message)
        } finally {
            catalog.close()
        }
    }

    @Test
    fun a_bundled_pid_without_a_command_can_be_renamed_but_no_command_can_be_erased() {
        val catalog = VehicleCatalog(context)
        val modelId = catalog.addModel(catalog.addBrand("Test brand"), "Test model")
        val profile = catalog.createProfile(modelId, "alias")
        catalog.savePid(pid(profile, seq = -1, command = "010C", name = "Engine speed"))
        assertRejected("A command is required.") { catalog.savePid(pid(profile, seq = 0, command = "", name = "Engine speed")) }
        assertRejected("A command is required.") { catalog.savePid(pid(profile, seq = -1, command = " ", name = "New")) }

        edit("UPDATE pids SET cmd = ''")
        catalog.savePid(pid(profile, seq = 0, command = "", name = "Renamed"))
        assertEquals("Renamed", catalog.pids(profile.shard, profile.docKey).single().name)
        catalog.close()
    }

    @Test
    fun a_shared_profile_survives_until_its_last_model_is_gone() {
        val catalog = VehicleCatalog(context)
        val brandId = catalog.addBrand("Test brand")
        val first = catalog.addModel(brandId, "First")
        val second = catalog.addModel(brandId, "Second")
        val profile = catalog.createProfile(first, "shared")
        catalog.savePid(pid(profile, seq = -1, command = "010C", name = "Engine speed"))
        edit("INSERT INTO catalog VALUES ($second, 'shared')")

        catalog.removeProfile(first, profile.shard, profile.docKey)
        assertTrue(catalog.profilesForModel(first).isEmpty())
        assertEquals(1, catalog.profilesForModel(second).single().pidCount)
        assertRejected("That profile no longer belongs to this model.") {
            catalog.removeProfile(first, profile.shard, profile.docKey)
        }

        catalog.deleteModel(second)
        assertEquals(CatalogStats(brands = 1, models = 1, profiles = 0, pids = 0, dtcCodes = 0), catalog.stats())
        assertRejected("That model no longer exists.") { catalog.deleteModel(second) }
        catalog.close()
    }

    @Test
    fun deleting_a_brand_takes_its_models_and_nothing_of_another_brand() {
        val catalog = VehicleCatalog(context)
        val doomed = catalog.addBrand("Doomed")
        val kept = catalog.addBrand("Kept")
        val doomedModel = catalog.addModel(doomed, "Doomed model")
        val keptModel = catalog.addModel(kept, "Kept model")
        catalog.createProfile(doomedModel, "own")
        val shared = catalog.createProfile(doomedModel, "shared")
        catalog.savePid(pid(shared, seq = -1, command = "010C", name = "Engine speed"))
        edit("INSERT INTO catalog VALUES ($keptModel, 'shared')")

        catalog.deleteBrand(doomed)

        assertEquals(listOf("Kept"), catalog.brands().map { it.name })
        assertEquals(CatalogStats(brands = 1, models = 1, profiles = 1, pids = 1, dtcCodes = 0), catalog.stats())
        assertEquals(listOf("shared"), catalog.profilesForModel(keptModel).single().aliases)
        assertRejected("That brand no longer exists.") { catalog.deleteBrand(doomed) }
        catalog.close()
    }

    @Test
    fun one_dtc_description_is_deleted_and_the_others_stay() {
        val catalog = VehicleCatalog(context)
        catalog.addDtc("custom", "P1234", "Wrong")
        catalog.addDtc("custom", "P1234", "Right")
        val wrong = catalog.findDtc("P1234").first { it.description == "Wrong" }
        catalog.deleteDtc(wrong.source, wrong.seq)
        assertEquals(listOf("Right"), catalog.findDtc("P1234").map { it.description })
        assertRejected("That description no longer exists.") { catalog.deleteDtc(wrong.source, wrong.seq) }
        catalog.close()
    }

    private fun edit(sql: String) {
        SQLiteDatabase.openDatabase(databaseFile.path, null, SQLiteDatabase.OPEN_READWRITE).use { it.execSQL(sql) }
    }

    private fun assertRejected(message: String, block: () -> Unit) {
        val error = runCatching(block).exceptionOrNull()
        assertEquals(message, error?.message)
    }

    private fun pid(profile: ProfileSummary, seq: Int, command: String, name: String) = PidRecord(
        shard = profile.shard,
        docKey = profile.docKey,
        seq = seq,
        command = command,
        name = name,
        shortName = "RPM",
        header = "7E0",
        details = PidDetails(),
    )

    @Test(expected = IllegalArgumentException::class)
    fun duplicate_profile_alias_is_rejected() {
        val catalog = VehicleCatalog(context)
        val brandId = catalog.addBrand("Test brand")
        val modelId = catalog.addModel(brandId, "Test model")
        catalog.createProfile(modelId, "duplicate")
        catalog.createProfile(modelId, "duplicate")
        catalog.close()
    }

    companion object {
        private const val DATABASE_NAME = "vehicle_catalog.db"
        private val SCHEMA = listOf(
            "CREATE TABLE brands (id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE)",
            "CREATE TABLE models (id INTEGER PRIMARY KEY, brand_id INTEGER NOT NULL, name TEXT NOT NULL)",
            "CREATE TABLE catalog (model_id INTEGER NOT NULL, alias TEXT NOT NULL, PRIMARY KEY (model_id, alias))",
            "CREATE TABLE profiles (shard INTEGER NOT NULL, doc_key TEXT NOT NULL, pi INTEGER, " +
                "pid_count INTEGER NOT NULL, aliases_json TEXT NOT NULL, metadata_json TEXT NOT NULL, " +
                "PRIMARY KEY (shard, doc_key))",
            "CREATE TABLE profile_aliases (alias TEXT PRIMARY KEY, shard INTEGER NOT NULL, doc_key TEXT NOT NULL, " +
                "FOREIGN KEY (shard, doc_key) REFERENCES profiles(shard, doc_key))",
            "CREATE TABLE pids (shard INTEGER NOT NULL, doc_key TEXT NOT NULL, seq INTEGER NOT NULL, " +
                "pid_id INTEGER, cmd TEXT, name TEXT, short_name TEXT, header TEXT, tp INTEGER, unit INTEGER, " +
                "max REAL, min REAL, mul REAL, div REAL, ofs REAL, raw_json TEXT NOT NULL, " +
                "PRIMARY KEY (shard, doc_key, seq), FOREIGN KEY (shard, doc_key) REFERENCES profiles(shard, doc_key))",
            "CREATE TABLE dtcs (source TEXT NOT NULL, seq INTEGER NOT NULL, type INTEGER NOT NULL, " +
                "code TEXT NOT NULL, description TEXT NOT NULL, PRIMARY KEY (source, seq))",
        )
    }
}
