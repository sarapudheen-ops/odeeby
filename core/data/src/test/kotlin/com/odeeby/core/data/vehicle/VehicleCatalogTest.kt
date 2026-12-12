package com.odeeby.core.data.vehicle

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream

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
        resetSchema()
    }

    private fun resetSchema() {
        context.deleteDatabase(DATABASE_NAME)
        SQLiteDatabase.openOrCreateDatabase(databaseFile, null).use { database ->
            SCHEMA.forEach(database::execSQL)
        }
    }

    @After
    fun tearDown() {
        databaseFile.delete()
    }

    @Test
    fun first_install_also_works_with_the_packaged_library_asset() {
        context.deleteDatabase(DATABASE_NAME)
        VehicleCatalog(context).use { catalog ->
            assertEquals(CatalogStats(189, 2863, 1338, 128915, 51294, trackedEdits = 0), catalog.stats())
            assertEquals(179, catalog.pids(1, "51").size)
        }
    }

    @Test
    fun first_install_refuses_low_space_before_opening_the_asset() {
        context.deleteDatabase(DATABASE_NAME)
        val partial = File(databaseFile.parentFile, "$DATABASE_NAME.installing")
        partial.writeText("interrupted")
        assertThrows(IllegalStateException::class.java) {
            CatalogAssetInstaller.install(databaseFile, space = { 0L }) { throw AssertionError("opened the asset") }
        }
        assertFalse(databaseFile.exists())
        assertFalse(partial.exists())
    }

    @Test
    fun corrupt_or_incomplete_extraction_never_installs_a_partial_database() {
        context.deleteDatabase(DATABASE_NAME)
        val partial = File(databaseFile.parentFile, "$DATABASE_NAME.installing")
        val bytes = ByteArrayOutputStream()
        GZIPOutputStream(bytes).use { it.write(ByteArray(8192)) }
        val short = bytes.toByteArray()
        assertThrows(IOException::class.java) {
            CatalogAssetInstaller.install(databaseFile, space = { Long.MAX_VALUE }) { short.copyOf(short.size - 4).inputStream() }
        }
        assertFalse(databaseFile.exists())
        assertFalse(partial.exists())
        for (incomplete in listOf(short, ByteArray(8192))) {
            assertThrows(IllegalStateException::class.java) {
                CatalogAssetInstaller.install(databaseFile, space = { Long.MAX_VALUE }) { incomplete.inputStream() }
            }
        }
        assertFalse(databaseFile.exists())
        assertFalse(partial.exists())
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
        val loaded = catalog.pids(profile.shard, profile.docKey).single()
        catalog.savePid(loaded.copy(details = PidDetails(multiplier = 2.0)))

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

    private fun VehicleCatalog.profile(): ProfileSummary {
        val brand = addBrand("Workshop")
        return createProfile(addModel(brand, "Test car"), "workshop")
    }

    private fun ProfileSummary.pid() = PidRecord(
        shard,
        docKey,
        -1,
        "010C",
        "RPM",
        "short",
        "7E0",
        PidDetails(unit = 15, multiplier = 0.25),
    )

    private fun sql(block: (SQLiteDatabase) -> Unit) {
        SQLiteDatabase.openDatabase(databaseFile.path, null, SQLiteDatabase.OPEN_READWRITE).use(block)
    }

    @Test
    fun duplicate_profile_alias_is_rejected() {
        VehicleCatalog(context).use { catalog ->
            catalog.profile()
            val model = catalog.models(catalog.brands().single().id).single()
            assertThrows(IllegalArgumentException::class.java) { catalog.createProfile(model.id, "workshop") }
            assertEquals(1, catalog.stats().profiles)
        }
    }

    @Test
    fun cleared_fields_leave_neither_sql_values_nor_stale_json_keys() {
        VehicleCatalog(context).use { catalog ->
            val profile = catalog.profile()
            catalog.savePid(profile.pid())
            val row = catalog.pids(profile.shard, profile.docKey).single()
            catalog.savePid(row.copy(header = " ", shortName = "", details = PidDetails()))
            sql { db ->
                db.rawQuery("SELECT header, short_name, unit, mul, raw_json FROM pids", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    for (i in 0..3) assertTrue(cursor.isNull(i))
                    val json = JSONObject(cursor.getString(4))
                    for (key in listOf("HDR", "SNM", "UN", "MUL")) assertFalse(json.has(key))
                    assertEquals("RPM", json.getString("NM"))
                }
            }
        }
    }

    @Test
    fun stale_updates_and_deletes_cannot_change_another_revision_or_reused_sequence() {
        VehicleCatalog(context).use { catalog ->
            val profile = catalog.profile()
            catalog.savePid(profile.pid())
            val original = catalog.pids(profile.shard, profile.docKey).single()
            assertNotNull(original.revision)
            catalog.savePid(original.copy(name = "Replacement"))
            assertThrows(IllegalStateException::class.java) { catalog.savePid(original) }
            assertThrows(IllegalStateException::class.java) { catalog.deletePid(original) }
            val replacement = catalog.pids(profile.shard, profile.docKey).single()
            assertEquals("Replacement", replacement.name)
            catalog.deletePid(replacement)
            assertThrows(IllegalStateException::class.java) { catalog.deletePid(replacement) }
            catalog.savePid(profile.pid())
            assertThrows(IllegalStateException::class.java) { catalog.deletePid(replacement) }
            assertEquals(1, catalog.stats().pids)
        }
    }

    @Test
    fun a_failed_count_update_rolls_back_both_insert_and_delete_even_after_reopening() {
        VehicleCatalog(context).use { catalog ->
            val profile = catalog.profile()
            catalog.savePid(profile.pid())
            val original = catalog.pids(profile.shard, profile.docKey).single()
            sql { db ->
                db.execSQL(
                    "CREATE TRIGGER fail_count BEFORE UPDATE OF pid_count ON profiles " +
                        "BEGIN SELECT RAISE(ABORT, 'count update refused'); END",
                )
            }
            assertThrows(RuntimeException::class.java) { catalog.savePid(profile.pid().copy(name = "New")) }
            assertThrows(RuntimeException::class.java) { catalog.deletePid(original) }
        }
        VehicleCatalog(context).use { catalog ->
            val model = catalog.models(catalog.brands().single().id).single()
            val profile = catalog.profilesForModel(model.id).single()
            assertEquals(1, profile.pidCount)
            assertEquals("RPM", catalog.pids(profile.shard, profile.docKey).single().name)
        }
    }

    @Test
    fun concurrent_inserts_allocate_inside_the_transaction_and_filters_are_literal() {
        VehicleCatalog(context).use { catalog ->
            val profile = catalog.profile()
            val pool = Executors.newFixedThreadPool(3)
            try {
                val requests = (0..9).map { i ->
                    pool.submit { catalog.savePid(profile.pid().copy(name = if (i == 3) "Load_%" else "Value $i")) }
                }
                for (request in requests) request.get(10, TimeUnit.SECONDS)
            } finally {
                pool.shutdownNow()
            }
            assertEquals((0..9).toList(), catalog.pids(profile.shard, profile.docKey).map { it.seq })
            assertEquals("Load_%", catalog.pids(profile.shard, profile.docKey, "_%").single().name)
            val model = catalog.models(catalog.brands().single().id).single()
            assertEquals(10, catalog.profilesForModel(model.id).single().pidCount)
        }
    }

    @Test
    fun invalid_numeric_ranges_headers_and_commands_do_not_mutate_the_database() {
        VehicleCatalog(context).use { catalog ->
            val candidate = catalog.profile().pid()
            val invalid = listOf(
                candidate.copy(details = PidDetails(multiplier = Double.NaN)),
                candidate.copy(details = PidDetails(divisor = 0.0)),
                candidate.copy(details = PidDetails(minimum = 3.0, maximum = 2.0)),
                candidate.copy(header = "invalid"),
                candidate.copy(command = "010"),
            )
            for (row in invalid) assertThrows(IllegalArgumentException::class.java) { catalog.savePid(row) }
            assertEquals(0, catalog.stats().pids)
        }
    }

    @Test
    fun source_spelling_and_counts_survive_migration_and_new_descriptions() {
        sql { db ->
            db.execSQL("INSERT INTO dtcs VALUES ('AlfaRomeo', 0, 2, 'p0301', 'Existing')")
        }
        VehicleCatalog(context).use { catalog ->
            assertEquals("Existing", catalog.findDtc("P0301").single().description)
            val second = catalog.addDtc("alfaromeo", "P0301", "Second")
            assertEquals("AlfaRomeo", second.source)
            assertEquals(2, catalog.findDtc("p0301").size)
            assertThrows(IllegalArgumentException::class.java) { catalog.addDtc("AlfaRomeo", "P0301", "Second") }
            assertThrows(IllegalArgumentException::class.java) { catalog.addDtc("AlfaRomeo", "not a code", "Typo") }
        }
        sql { db ->
            assertEquals(2, db.version)
            db.rawQuery("SELECT id, count FROM dtc_sources", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("AlfaRomeo", cursor.getString(0))
                assertEquals(2, cursor.getInt(1))
                assertFalse(cursor.moveToNext())
            }
        }
    }

    @Test
    fun failed_metadata_update_does_not_leave_a_partial_dtc_or_an_empty_source() {
        VehicleCatalog(context).use { catalog ->
            assertEquals(0, catalog.stats().dtcCodes)
            sql { db ->
                db.execSQL(
                    "CREATE TRIGGER fail_source BEFORE UPDATE OF count ON dtc_sources " +
                        "BEGIN SELECT RAISE(ABORT, 'source refused'); END",
                )
            }
            assertThrows(RuntimeException::class.java) { catalog.addDtc("Custom", "P1234", "Test") }
            assertTrue(catalog.findDtc("P1234").isEmpty())
        }
        sql { db ->
            db.rawQuery("SELECT id FROM dtc_sources", null).use { assertFalse(it.moveToFirst()) }
        }
    }

    @Test
    fun failed_version_zero_migration_keeps_the_original_data_schema_and_version() {
        sql { db ->
            db.execSQL("INSERT INTO brands VALUES (11, 'Workshop')")
            db.execSQL("INSERT INTO dtc_sources VALUES ('Source', 'Source', 0)")
            db.execSQL(
                "CREATE TRIGGER fail_v1 BEFORE UPDATE OF count ON dtc_sources " +
                    "BEGIN SELECT RAISE(ABORT, 'test failed migration'); END",
            )
        }
        VehicleCatalog(context).use { catalog ->
            assertThrows(RuntimeException::class.java) { catalog.stats() }
        }
        sql { db ->
            assertEquals(0, db.version)
            db.rawQuery("SELECT * FROM pids LIMIT 0", null).use { assertEquals(-1, it.getColumnIndex("edit_token")) }
            db.execSQL("DROP TRIGGER fail_v1")
        }
        VehicleCatalog(context).use { catalog -> assertEquals("Workshop", catalog.brands().single().name) }
    }

    @Test
    fun old_catalogs_retain_their_edits_without_claiming_a_complete_backup() {
        sql { db -> db.execSQL("INSERT INTO brands VALUES (11, 'Original workshop')") }
        assertUntracked()
        // Reproduce a v1 installation that had a known asset but no journal.
        sql { db ->
            db.execSQL("DROP TABLE odeeby_edits")
            db.execSQL("DELETE FROM odeeby_metadata WHERE key = 'journal_base'")
            db.execSQL("UPDATE odeeby_metadata SET value = ?", arrayOf(CatalogAssetInstaller.UNPACKED_SHA256))
            db.version = 1
        }
        assertUntracked()
    }

    private fun assertUntracked() {
        val incoming = WorkshopBackup.fromJournal(listOf(WorkshopEdit.BrandName(12L, null, "Other").encode()))
        VehicleCatalog(context).use { catalog ->
            assertNull(catalog.stats().trackedEdits)
            assertThrows(IllegalStateException::class.java) { catalog.backup() }
            assertThrows(IllegalStateException::class.java) { catalog.restore(incoming) }
            assertEquals(listOf(Brand(11, "Original workshop")), catalog.brands())
        }
        sql { assertEquals(2, it.version) }
    }

    @Test
    fun failed_v1_migration_keeps_existing_rows_and_schema_and_does_not_commit_the_journal() {
        sql { db ->
            db.execSQL("INSERT INTO brands VALUES (11, 'My shop')")
            db.execSQL("CREATE TABLE odeeby_metadata (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            db.execSQL("CREATE TRIGGER fail_v2 BEFORE INSERT ON odeeby_metadata BEGIN SELECT RAISE(ABORT, 'refused'); END")
            db.version = 1
        }
        VehicleCatalog(context).use { catalog -> assertThrows(RuntimeException::class.java) { catalog.stats() } }
        sql { db ->
            assertEquals(1, db.version)
            db.rawQuery("SELECT name FROM sqlite_master WHERE name = 'odeeby_edits'", null).use { assertFalse(it.moveToFirst()) }
            db.execSQL("DROP TRIGGER fail_v2")
        }
        VehicleCatalog(context).use { catalog -> assertEquals("My shop", catalog.brands().single().name) }
    }

    /** Mark only this known-empty synthetic schema as the baseline for small, isolated replay tests. */
    private fun freshCatalog(): VehicleCatalog {
        VehicleCatalog(context).use { assertNull(it.stats().trackedEdits) }
        sql { db -> db.execSQL("UPDATE odeeby_metadata SET value = ?", arrayOf(CatalogAssetInstaller.UNPACKED_SHA256)) }
        return VehicleCatalog(context)
    }

    @Test
    fun every_edit_and_its_journal_entry_commit_or_roll_back_together() {
        freshCatalog().use { catalog ->
            val id = catalog.addBrand("Saved")
            sql { db ->
                db.execSQL("CREATE TRIGGER fail_record BEFORE INSERT ON odeeby_edits BEGIN SELECT RAISE(ABORT, 'refused'); END")
            }
            assertThrows(RuntimeException::class.java) { catalog.renameBrand(Brand(id, "Saved"), "Lost") }
            assertThrows(RuntimeException::class.java) { catalog.addDtc("Workshop", "P1234", "Lost") }
            assertEquals("Saved", catalog.brands().single().name)
            assertTrue(catalog.findDtc("P1234").isEmpty())
            assertEquals(1, catalog.backup().editCount)
        }
    }

    @Test
    fun invalid_late_edits_or_noncanonical_results_roll_back_the_entire_restore() {
        freshCatalog().use { catalog ->
            val add = WorkshopEdit.BrandName(1, null, "Workshop")
            for (bad in listOf(
                WorkshopEdit.ModelName(1, 999, null, "Orphan"),
                WorkshopEdit.ModelName(1, 1, null, " Space "),
                WorkshopEdit.Save(ProfileSummary(1, "51", null, 1, emptyList()).pid()),
                WorkshopEdit.Description("Shop", "broken", "Rejected"),
            )) {
                val backup = WorkshopBackup.fromJournal(listOf(add.encode(), bad.encode()))
                assertThrows(RuntimeException::class.java) { catalog.restore(backup) }
                assertEquals(CatalogStats(0, 0, 0, 0, 0, trackedEdits = 0), catalog.stats())
            }
        }
    }

    @Test
    fun restore_preserves_edit_order_and_generates_new_local_revision_tokens() {
        val backup: WorkshopBackup
        val original: PidRecord
        freshCatalog().use { catalog ->
            val profile = catalog.profile()
            catalog.renameBrand(catalog.brands().single(), "New name")
            catalog.renameModel(catalog.models(1).single(), "Roadster")
            catalog.savePid(profile.pid())
            catalog.savePid(catalog.pids(90, "0").single().copy(name = "Speed"))
            catalog.addDtc("Custom", "p1234", "Check wiring")
            original = catalog.pids(90, "0").single()
            backup = catalog.backup()
            assertEquals(8, backup.editCount)
            assertThrows(IllegalStateException::class.java) { catalog.restore(backup) }
        }
        resetSchema()
        freshCatalog().use { it.restore(backup) }
        VehicleCatalog(context).use { catalog ->
            assertEquals("New name", catalog.brands().single().name)
            assertEquals("Roadster", catalog.models(1).single().name)
            assertEquals("Check wiring", catalog.findDtc("P1234").single().description)
            val restored = catalog.pids(90, "0").single()
            assertEquals(original.copy(revision = null), restored.copy(revision = null))
            assertNotEquals(original.revision, restored.revision)
            assertThrows(IllegalStateException::class.java) { catalog.deletePid(original) }
            assertTrue(backup.sameContents(catalog.backup()))
            assertThrows(IllegalStateException::class.java) { catalog.restore(backup) }
        }
    }

    @Test
    fun a_newer_file_is_not_downgraded_or_replaced() {
        sql { db ->
            db.execSQL("INSERT INTO brands VALUES (11, 'Workshop')")
            db.version = 42
        }
        VehicleCatalog(context).use { catalog ->
            assertThrows(IllegalStateException::class.java) { catalog.stats() }
        }
        sql { db ->
            assertEquals(42, db.version)
            db.rawQuery("SELECT name FROM brands", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Workshop", cursor.getString(0))
            }
        }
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
            "CREATE TABLE profile_aliases (alias TEXT PRIMARY KEY, shard INTEGER NOT NULL, doc_key TEXT NOT NULL)",
            "CREATE TABLE pids (shard INTEGER NOT NULL, doc_key TEXT NOT NULL, seq INTEGER NOT NULL, " +
                "pid_id INTEGER, cmd TEXT, name TEXT, short_name TEXT, header TEXT, tp INTEGER, unit INTEGER, " +
                "max REAL, min REAL, mul REAL, div REAL, ofs REAL, raw_json TEXT NOT NULL, " +
                "PRIMARY KEY (shard, doc_key, seq))",
            "CREATE TABLE dtc_sources (id TEXT PRIMARY KEY, name TEXT NOT NULL, count INTEGER NOT NULL)",
            "CREATE TABLE dtcs (source TEXT NOT NULL, seq INTEGER NOT NULL, type INTEGER NOT NULL, " +
                "code TEXT NOT NULL, description TEXT NOT NULL, PRIMARY KEY (source, seq))",
        )
    }
}
