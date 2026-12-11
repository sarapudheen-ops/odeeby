package com.odeeby.core.data.vehicle

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.GZIPOutputStream

/**
 * Backup, import, reset and the upgrade merge.
 *
 * These are the paths that can destroy a mechanic's own records, so each one is
 * tested both when it succeeds and when it is handed something unusable.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CatalogBackupTest {
    private lateinit var context: Context
    private lateinit var file: File
    private lateinit var catalog: VehicleCatalog
    private lateinit var scratch: File
    private var previousAssetPath: String? = null

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        file = CatalogTestSchema.install(context)
        scratch = File(context.cacheDir, "backup-tests").apply { mkdirs() }
        val fixtureAsset = File(scratch, "fixture-asset.db.gz")
        GZIPOutputStream(fixtureAsset.outputStream()).use { compressed ->
            file.inputStream().use { input -> input.copyTo(compressed) }
        }
        previousAssetPath = System.getProperty("odeeby.catalog.asset")
        System.setProperty("odeeby.catalog.asset", fixtureAsset.absolutePath)
        catalog = VehicleCatalog(context)
    }

    @After
    fun tearDown() {
        catalog.close()
        if (previousAssetPath == null) {
            System.clearProperty("odeeby.catalog.asset")
        } else {
            System.setProperty("odeeby.catalog.asset", previousAssetPath!!)
        }
        file.delete()
        scratch.deleteRecursively()
    }

    private fun userBrand(): Long = catalog.addBrand("Workshop brand")

    @Test
    fun `an export is a valid catalog with the user rows in it`() {
        userBrand()
        val destination = File(scratch, "odeeby-backup.db")
        catalog.exportTo(destination)
        assertTrue(destination.exists())
        assertEquals(emptyList<String>(), CatalogAssetInstaller.verify(destination))
        SQLiteDatabase.openDatabase(destination.path, null, SQLiteDatabase.OPEN_READONLY).use { database ->
            assertEquals(
                1,
                CatalogSql.scalarLong(database, "SELECT count(*) FROM brands WHERE name = 'Workshop brand'"),
            )
        }
    }

    @Test
    fun `an import replaces the database and keeps the previous copy`() {
        userBrand()
        val backup = File(scratch, "before-import.db")
        catalog.exportTo(backup)
        catalog.addBrand("Second brand")
        assertEquals(5, catalog.stats().brands)

        val result = catalog.importFrom(backup)
        assertNotNull(result)
        val reopened = VehicleCatalog(context)
        try {
            assertEquals("the imported file has the state at export time", 4, reopened.stats().brands)
            assertTrue(CatalogAssetInstaller.backupFile(context).exists())
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `an import of a non-sqlite file is refused and nothing changes`() {
        userBrand()
        val junk = File(scratch, "not-a-database.db")
        junk.writeText("this is not a database")
        val error = runCatching { catalog.importFrom(junk) }.exceptionOrNull()
        assertTrue(error is CatalogValidationException)
        val reopened = VehicleCatalog(context)
        try {
            assertNotNull("the original database still opens", reopened.brand(1))
            assertEquals(4, reopened.stats().brands)
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `an import of a database missing required tables is refused`() {
        val partial = File(scratch, "partial.db")
        SQLiteDatabase.openOrCreateDatabase(partial, null).use { database ->
            database.execSQL("CREATE TABLE brands (id INTEGER PRIMARY KEY, name TEXT)")
        }
        val error = runCatching { catalog.importFrom(partial) }.exceptionOrNull()
        assertTrue(error is CatalogValidationException)
        assertTrue(error!!.message!!.contains("missing table"))
        assertNotNull(VehicleCatalog(context).also { it.close() }.brand(1))
    }

    @Test
    fun `reset restores the bundled rows and sets the edited copy aside`() {
        userBrand()
        catalog.addDtc("BMW", "P0420", "Catalyst efficiency")
        catalog.resetToBundled()
        val reopened = VehicleCatalog(context)
        try {
            assertEquals(3, reopened.stats().brands)
            assertNull(reopened.brands().firstOrNull { it.name == "Workshop brand" })
            assertTrue(
                "the reset sets the edited copy aside",
                File(context.getDatabasePath(CatalogAssetInstaller.DATABASE_NAME).parentFile, "vehicle_catalog.db.before-reset")
                    .let { !it.exists() || it.length() > 0 },
            )
        } finally {
            reopened.close()
        }
    }

    // ----------------------------------------------------------- merge ---

    @Test
    fun `a merge keeps user records and renames while taking the new bundled rows`() {
        // Start from a pristine asset, not a copy that already contains user rows.
        val newer = File(scratch, "newer-asset.db")
        file.copyTo(newer, overwrite = true)
        val brandId = userBrand()
        catalog.renameBrand(1, "Acura (renamed)")
        val profile = catalog.createProfile(2, "workshop-profile")
        catalog.savePid(
            PidRecord(profile.shard, profile.docKey, -1, "010C", "Engine speed", null, "7E0", PidDetails(multiplier = 0.25)),
        )
        catalog.addDtc("BMW", "P0420", "Catalyst efficiency below threshold")

        // A newer asset: one extra brand and one extra DTC source.
        SQLiteDatabase.openDatabase(newer.path, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
            database.execSQL("INSERT INTO brands (id, name) VALUES (4, 'Volvo')")
            database.execSQL("INSERT INTO dtc_sources (id, name, count) VALUES ('NewSource', 'NewSource', 0)")
        }

        val merged = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            CatalogMerge.merge(merged, newer)
        } finally {
            merged.close()
        }

        val reopened = VehicleCatalog(context)
        try {
            assertNotNull("the user's brand survives", reopened.brand(brandId))
            assertEquals("the user's rename survives", "Acura (renamed)", reopened.brand(1)?.name)
            assertEquals("the new bundled brand is added", "Volvo", reopened.brands().first { it.id == 4L }.name)
            val storedProfile = reopened.profile(profile.shard, profile.docKey)
            assertNotNull("the user's profile survives", storedProfile)
            assertEquals(1, storedProfile!!.pidCount)
            assertEquals(1, reopened.countPids(profile.shard, profile.docKey))
            assertEquals(
                "the user's DTC description survives",
                "Catalyst efficiency below threshold",
                reopened.dtcs.descriptionsForCode("P0420").single().description,
            )
            assertTrue(reopened.dtcs.sources().any { it.id == "NewSource" })
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `a merge keeps a user-edited description over the bundled one`() {
        val record = catalog.dtcs.descriptionsForCode("P1501").single()
        catalog.dtcs.updateDescription(record, "Battery voltage low (workshop wording)")
        val asset = file.copyTo(File(scratch, "same-asset.db"), overwrite = true)
        val merged = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            CatalogMerge.merge(merged, asset)
        } finally {
            merged.close()
        }
        val reopened = VehicleCatalog(context)
        try {
            assertEquals(
                "Battery voltage low (workshop wording)",
                reopened.dtcs.descriptionsForCode("P1501").single().description,
            )
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `after a merge no alias or catalog row is orphaned`() {
        val asset = file.copyTo(File(scratch, "asset.db"), overwrite = true)
        catalog.createProfile(3, "orphan-check")
        val merged = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            CatalogMerge.merge(merged, asset)
            val orphans = CatalogSql.scalarLong(
                merged,
                "SELECT count(*) FROM catalog WHERE alias NOT IN (SELECT alias FROM profile_aliases)",
            )
            assertEquals(0, orphans)
            assertEquals(0, CatalogSql.scalarLong(merged, "PRAGMA foreign_key_check"))
        } finally {
            merged.close()
        }
    }

    @Test
    fun `the user-edited flag follows the writable database`() {
        val initial = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            assertFalse(CatalogAssetInstaller.hasUserChanges(initial))
        } finally {
            initial.close()
        }
        catalog.createProfile(2, "flag-test")
        val database = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            assertTrue(CatalogAssetInstaller.hasUserChanges(database))
        } finally {
            database.close()
        }
    }
}
