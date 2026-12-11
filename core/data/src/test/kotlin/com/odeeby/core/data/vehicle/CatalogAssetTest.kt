package com.odeeby.core.data.vehicle

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The one test run that unpacks the real asset.
 *
 * Decompressing 139 MB and running `integrity_check` takes a few seconds, so it
 * happens once here and nowhere else: every other test uses
 * [CatalogTestSchema]. The counts below are the verified baseline of the
 * bundled database; a change to the asset that alters them fails this test on
 * purpose, because the counts are a promise the README makes.
 *
 * The checks share one installed copy on purpose. Splitting them into separate
 * tests would decompress the asset once per test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CatalogAssetTest {
    private lateinit var context: Context
    private lateinit var catalog: VehicleCatalog

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
    }

    @After
    fun tearDown() {
        if (::catalog.isInitialized) catalog.close()
        CatalogAssetInstaller.databaseFile(context).delete()
    }

    @Test
    fun `the bundled asset is valid and matches the verified baseline`() {
        val file = CatalogAssetInstaller.databaseFile(context)
        CatalogAssetInstaller.ensureInstalled(context, file)
        assertTrue("the asset should unpack to a non-trivial file", file.length() > 100_000_000L)
        assertEquals(emptyList<String>(), CatalogAssetInstaller.verify(file))
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { database ->
            val tables = CatalogAssetInstaller.tableNames(database)
            for (table in CatalogTables.required) {
                assertTrue("missing table $table", table in tables)
            }
            val integrity = database.rawQuery("PRAGMA integrity_check", null).use {
                it.moveToFirst()
                it.getString(0)
            }
            assertEquals("ok", integrity)
            assertEquals(12_247, CatalogSql.count(database, "vag_micro_f"))
            assertEquals(133_300, CatalogSql.count(database, "vag_micro_g"))
        }

        catalog = VehicleCatalog(context)
        val stats = catalog.stats()
        assertEquals(189, stats.brands)
        assertEquals(2_863, stats.models)
        assertEquals(6_058, stats.catalogRows)
        assertEquals(1_338, stats.profiles)
        assertEquals(1_799, stats.profileAliases)
        assertEquals(128_915, stats.pids)
        assertEquals(51_294, stats.dtcCodes)
        assertEquals(43, stats.dtcSources)
        assertEquals(22_040, stats.dtcTranslations)
        assertEquals(862, stats.vagContainers)
        assertEquals(531_345, stats.vagItems)
        assertEquals(145_245, stats.vagStrings)
        assertEquals(89, stats.vagModelCodes)
        assertEquals(54, stats.renaultEcus)
        assertEquals(131, stats.embeddedDatabases)
        assertEquals(1_733, stats.embeddedEntries)
        assertEquals(CatalogAssetInstaller.UNVERSIONED, catalog.identity().installedAssetVersion)

        val container = catalog.vag.containers(limit = 1).items.single()
        assertNotNull(catalog.vag.container(container.id))
        val items = catalog.vag.items(container.id, limit = 5)
        assertTrue(items.items.isNotEmpty())
        assertEquals("every item's code must resolve", true, items.items.all { it.code != null })
        assertTrue(catalog.dtcs.sources().isNotEmpty())
        assertTrue(catalog.dtcs.searchDescriptions(limit = 5).items.isNotEmpty())
        assertTrue(catalog.dtcs.translations(limit = 5).items.isNotEmpty())
        assertTrue(catalog.reference.renaultEcus(limit = 3).items.isNotEmpty())
        assertTrue(catalog.reference.embeddedDatabases().isNotEmpty())
        assertTrue(catalog.reference.embeddedEntries(null, limit = 3).items.isNotEmpty())
        assertTrue(catalog.vag.modelCodes(limit = 3).items.isNotEmpty())

        val page = catalog.pidPage(0, "0", limit = CatalogSql.PAGE_SIZE)
        assertTrue(page.items.size <= CatalogSql.PAGE_SIZE)
        val huge = catalog.pidPage(2, "109", limit = CatalogSql.PAGE_SIZE, afterSeq = 500)
        assertEquals(CatalogSql.PAGE_SIZE, huge.items.size)
    }
}
