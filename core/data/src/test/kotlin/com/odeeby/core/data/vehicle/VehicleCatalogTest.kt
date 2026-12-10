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
 * End-to-end round trips through the facade, against a small real SQLite database.
 *
 * The finer rules of each repository live in their own tests; this class keeps the
 * "write it, close it, reopen it, read it back" promise in one place, and it is the
 * test that pins the Robolectric SDK. The SDK is pinned because the build stages
 * exactly one android-all jar (see `robolectricSdkJars` in the module build file)
 * instead of downloading one at test time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VehicleCatalogTest {
    private lateinit var context: Context
    private lateinit var file: File

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        file = CatalogTestSchema.install(context)
    }

    @After
    fun tearDown() {
        file.delete()
    }

    @Test
    fun `custom records are saved and can be read again`() {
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
        catalog.addDtc("Generic", "p1234", "Test trouble code")
        catalog.close()

        val reopened = VehicleCatalog(context)
        assertEquals("Test brand", reopened.brands().first { it.id == brandId }.name)
        assertEquals(1, reopened.models(brandId).size)
        val profiles = reopened.profilesForModel(modelId)
        assertEquals(1, profiles.size)
        assertEquals(1, profiles.single().pidCount)
        val pids = reopened.pidPage(profile.shard, profile.docKey).items
        assertEquals("010C", pids.single().command)
        assertEquals(0.25, pids.single().details.multiplier!!, 0.0001)
        assertEquals("Test trouble code", reopened.findDtc("P1234").single().description)
        assertEquals(1, reopened.countPids(profile.shard, profile.docKey))
        assertEquals(VehicleCatalog.CUSTOM_SHARD, profile.shard)
        reopened.close()
    }

    @Test
    fun `editing a pid preserves its original metadata`() {
        val catalog = VehicleCatalog(context)
        val brandId = catalog.addBrand("Test brand")
        val modelId = catalog.addModel(brandId, "Test model")
        val profile = catalog.createProfile(modelId, "test-alias")
        val original = PidRecord(
            shard = profile.shard,
            docKey = profile.docKey,
            seq = -1,
            command = "010C",
            name = "Engine speed",
            shortName = "RPM",
            header = "7E0",
            details = PidDetails(pidId = 77, type = 3, multiplier = 1.0),
        )
        catalog.savePid(original)
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("UPDATE pids SET raw_json = '{\"CMD\":\"010C\",\"CUSTOM\":\"keep\"}'")
        }
        catalog.savePid(original.copy(seq = 0, details = PidDetails(multiplier = 2.0)))

        val edited = catalog.pid(profile.shard, profile.docKey, 0)
        assertEquals(77L, edited?.details?.pidId)
        assertEquals(3, edited?.details?.type)
        assertEquals(2.0, edited?.details?.multiplier!!, 0.0001)
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use {
            val json = it.rawQuery("SELECT raw_json FROM pids", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getString(0)
            }
            assertTrue(json.contains("CUSTOM"))
            assertTrue(json.contains("keep"))
        }
        catalog.close()
    }

    @Test
    fun `a new brand, model and profile all show up in the statistics`() {
        val catalog = VehicleCatalog(context)
        val before = catalog.stats()
        val brandId = catalog.addBrand("Second brand")
        val modelId = catalog.addModel(brandId, "Second model")
        catalog.createProfile(modelId, "second-alias")
        val after = catalog.stats()
        assertEquals(before.brands + 1, after.brands)
        assertEquals(before.models + 1, after.models)
        assertEquals(before.profiles + 1, after.profiles)
        assertEquals("Second brand", catalog.brand(brandId)?.name)
        assertEquals("Second model", catalog.model(modelId)?.name)
        catalog.close()
    }

    @Test
    fun `duplicate profile alias is rejected`() {
        val catalog = VehicleCatalog(context)
        val brandId = catalog.addBrand("Test brand")
        val modelId = catalog.addModel(brandId, "Test model")
        catalog.createProfile(modelId, "duplicate")
        val error = runCatching { catalog.createProfile(modelId, "duplicate") }.exceptionOrNull()
        assertTrue("expected a rejection, got $error", error is IllegalArgumentException)
        assertEquals(1, catalog.profilesForModel(modelId).size)
        catalog.close()
    }
}
