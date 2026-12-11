package com.odeeby.core.data.vehicle

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * The records the app owns: brands, models, profiles, aliases and PIDs.
 *
 * Every test ends by reading through a fresh [VehicleCatalog] on the same file,
 * so "saved" means "still there after a reopen", not "in memory".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CatalogEditingTest {
    private lateinit var context: Context
    private lateinit var file: File
    private lateinit var catalog: VehicleCatalog

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        file = CatalogTestSchema.install(context)
        catalog = VehicleCatalog(context)
    }

    @After
    fun tearDown() {
        catalog.close()
        file.delete()
    }

    /** Runs [block] and asserts it failed with [T], returning the error. */
    private inline fun <reified T : Throwable> assertFailsWith(block: () -> Unit): T {
        val error = runCatching(block).exceptionOrNull()
        assertTrue("expected ${T::class.simpleName}, got $error", error is T)
        return error as T
    }

    private fun reopen(): VehicleCatalog {
        catalog.close()
        catalog = VehicleCatalog(context)
        return catalog
    }

    private fun customProfile(modelId: Long = 2): ProfileSummary = catalog.createProfile(modelId, "custom-$modelId-alias")

    // ---------------------------------------------------------- brands ---

    @Test
    fun `a new brand is refused when the name is already taken`() {
        assertEquals(3, catalog.brands().size)
        assertFailsWith<IllegalArgumentException> { catalog.addBrand("audi") }
        assertEquals(3, catalog.brands().size)
    }

    @Test
    fun `renaming a brand rejects a duplicate name and keeps the old one`() {
        val a4 = catalog.brands().first { it.name == "Audi" }
        assertFailsWith<IllegalArgumentException> { catalog.renameBrand(a4.id, "BMW") }
        assertEquals("Audi", catalog.brand(a4.id)?.name)
        catalog.renameBrand(a4.id, "Audi AG")
        assertEquals("Audi AG", reopen().brand(a4.id)?.name)
    }

    @Test
    fun `deleting a brand removes its models, links and any profile only it used`() {
        val audi = catalog.brands().first { it.name == "Audi" }
        val dependencies = catalog.brandDependencies(audi.id)
        assertEquals(2, dependencies.models)
        assertEquals(1, dependencies.profiles)

        catalog.deleteBrand(audi.id)
        val reopened = reopen()
        assertNull(reopened.brand(audi.id))
        assertTrue(reopened.models(audi.id).isEmpty())
        assertNull(reopened.profile(0, "1"))
        assertTrue(reopened.profileAliases(0, "1").isEmpty())
        assertEquals("the other brand's profile is untouched", 1, reopened.profile(2, "8")?.pidCount)
        assertEquals("only the Audi profile was removed", 2, reopened.stats().profiles)
        assertEquals("the Acura and BMW catalog links survive", 2, reopened.stats().catalogRows)
    }

    @Test
    fun `deleting a brand keeps a profile another model still links`() {
        val shared = catalog.createProfile(2, "shared-alias")
        catalog.linkProfileToModel(4, shared.shard, shared.docKey, "shared-bmw")
        val audi = catalog.brands().first { it.name == "Audi" }
        catalog.deleteBrand(audi.id)
        val reopened = reopen()
        assertEquals("the BMW profile and the shared profile both remain", 2, reopened.profilesForModel(4).size)
        assertTrue(reopened.profile(shared.shard, shared.docKey) != null)
        assertEquals(0, reopened.pidPage(shared.shard, shared.docKey).items.size)
    }

    // ---------------------------------------------------------- models ---

    @Test
    fun `a model needs its brand and a unique name within it`() {
        assertFailsWith<CatalogValidationException> { catalog.addModel(999, "Ghost") }
        assertFailsWith<IllegalArgumentException> { catalog.addModel(2, "A4") }
        val id = catalog.addModel(2, "Q5")
        assertEquals("Q5", reopen().model(id)?.name)
    }

    @Test
    fun `deleting a model leaves no catalog alias or pid orphan`() {
        val a4 = catalog.models(2).first { it.name == "A4" }
        catalog.deleteModel(a4.id)
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { database ->
            assertEquals(
                0,
                CatalogSql.scalarLong(database, "SELECT count(*) FROM catalog WHERE model_id = ?", arrayOf(a4.id.toString())),
            )
            assertEquals(
                0,
                CatalogSql.scalarLong(
                    database,
                    "SELECT count(*) FROM catalog WHERE alias NOT IN (SELECT alias FROM profile_aliases)",
                ),
            )
        }
        val reopened = reopen()
        // alias-c still links this profile to the A6, so the profile and both
        // of its aliases remain valid; only the deleted model's link is gone.
        assertTrue(reopened.profile(0, "1") != null)
        assertEquals(1, reopened.profilesForModel(3).count { it.shard == 0 && it.docKey == "1" })
    }

    // -------------------------------------------------------- profiles ---

    @Test
    fun `a custom profile lives in shard 90 and keeps its alias`() {
        val profile = customProfile()
        assertEquals(VehicleCatalog.CUSTOM_SHARD, profile.shard)
        val reopened = reopen()
        val stored = reopened.profile(profile.shard, profile.docKey)
        assertEquals(listOf("custom-2-alias"), stored?.aliases)
        assertEquals(1, reopened.profilesForModel(2).count { it.shard == VehicleCatalog.CUSTOM_SHARD })
        assertEquals(
            "the bundled profile is untouched",
            true,
            reopened.profilesForModel(2).any { it.shard == 0 && it.docKey == "1" },
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a duplicate profile alias is refused`() {
        customProfile()
        catalog.createProfile(3, "custom-2-alias")
    }

    @Test
    fun `aliases can be added and removed but never all of them`() {
        val profile = customProfile()
        catalog.addAlias(profile.shard, profile.docKey, "second-alias")
        assertEquals(listOf("custom-2-alias", "second-alias"), reopen().profile(profile.shard, profile.docKey)?.aliases)
        catalog.removeAlias(profile.shard, profile.docKey, "second-alias")
        assertEquals(listOf("custom-2-alias"), catalog.profile(profile.shard, profile.docKey)?.aliases)
        assertFailsWith<CatalogValidationException> {
            catalog.removeAlias(profile.shard, profile.docKey, "custom-2-alias")
        }
    }

    @Test
    fun `a profile can be linked to a second model and unlinked again`() {
        val profile = customProfile()
        catalog.linkProfileToModel(4, profile.shard, profile.docKey, "model-four-alias")
        assertTrue(catalog.profilesForModel(4).any { it.shard == profile.shard && it.docKey == profile.docKey })
        catalog.unlinkProfileFromModel(4, profile.shard, profile.docKey)
        val reopened = reopen()
        assertTrue(reopened.profilesForModel(4).none { it.shard == profile.shard && it.docKey == profile.docKey })
        assertTrue("the profile survives while its first model still links it", reopened.profile(profile.shard, profile.docKey) != null)
    }

    @Test
    fun `unlinking the last model removes the profile and its pids`() {
        val profile = customProfile()
        catalog.savePid(pid(profile, command = "010C", name = "RPM"))
        catalog.unlinkProfileFromModel(2, profile.shard, profile.docKey)
        val reopened = reopen()
        assertNull(reopened.profile(profile.shard, profile.docKey))
        assertEquals(0, reopened.countPids(profile.shard, profile.docKey))
    }

    @Test
    fun `deleting a profile removes its pids, aliases and links`() {
        val profile = customProfile()
        catalog.savePid(pid(profile, command = "010C", name = "RPM"))
        catalog.deleteProfile(profile.shard, profile.docKey)
        val reopened = reopen()
        assertNull(reopened.profile(profile.shard, profile.docKey))
        assertEquals(0, reopened.countPids(profile.shard, profile.docKey))
        assertEquals(0, reopened.profileAliases(profile.shard, profile.docKey).size)
        assertEquals(1, reopened.profilesForModel(2).size)
    }

    // ------------------------------------------------------------ PIDs ---

    private fun pid(profile: ProfileSummary, command: String, name: String): PidRecord = PidRecord(
        shard = profile.shard,
        docKey = profile.docKey,
        seq = -1,
        command = command,
        name = name,
        shortName = null,
        header = "7E0",
        details = PidDetails(unit = 6, multiplier = 0.25, dataLength = 2),
    )

    @Test
    fun `bundled profiles and their PIDs are read-only`() {
        val bundled = checkNotNull(catalog.profile(0, "0"))
        val pid = checkNotNull(catalog.pid(0, "0", 0))
        assertFailsWith<IllegalArgumentException> { catalog.savePid(pid.copy(name = "Edited")) }
        assertFailsWith<IllegalArgumentException> { catalog.deletePid(pid) }
        assertFailsWith<IllegalArgumentException> { catalog.addAlias(0, "0", "extra-alias") }
        assertFailsWith<IllegalArgumentException> { catalog.removeAlias(0, "0", "alias-a") }
        assertFailsWith<IllegalArgumentException> { catalog.linkProfileToModel(1, 0, "0", "another-alias") }
        assertFailsWith<IllegalArgumentException> { catalog.unlinkProfileFromModel(1, 0, "0") }
        assertFailsWith<IllegalArgumentException> { catalog.deleteProfile(0, "0") }

        assertEquals(bundled, catalog.profile(0, "0"))
        assertEquals("the bundled row was not changed", "220105", catalog.pid(0, "0", 0)?.command)
    }

    @Test
    fun `a pid is inserted, updated and deleted with the count kept in step`() {
        val profile = customProfile()
        catalog.savePid(pid(profile, "010c", "Engine speed"))
        var pids = reopen().pidPage(profile.shard, profile.docKey).items
        assertEquals(1, pids.size)
        assertEquals("the command is stored in upper case", "010C", pids.single().command)
        assertEquals(1, catalog.profile(profile.shard, profile.docKey)?.pidCount)

        catalog.savePid(pids.single().copy(name = "RPM", details = pids.single().details.copy(multiplier = 1.0)))
        pids = reopen().pidPage(profile.shard, profile.docKey).items
        assertEquals("RPM", pids.single().name)
        assertEquals(1.0, pids.single().details.multiplier!!, 0.0001)

        catalog.deletePid(pids.single())
        assertEquals(0, reopen().profile(profile.shard, profile.docKey)?.pidCount)
    }

    @Test
    fun `an invalid command or a missing name is refused before it is stored`() {
        val profile = customProfile()
        assertFailsWith<CatalogValidationException> { catalog.savePid(pid(profile, "ZZZ", "Bad")) }
        assertFailsWith<CatalogValidationException> { catalog.savePid(pid(profile, "010C", " ")) }
        assertEquals(0, catalog.countPids(profile.shard, profile.docKey))
    }

    @Test
    fun `editing advanced fields keeps every unknown raw json key`() {
        val profile = customProfile()
        catalog.savePid(pid(profile, "220105", "Oil level"))
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
            database.execSQL("UPDATE pids SET raw_json = '{\"CMD\":\"220105\",\"~\":\"3A\",\"VENDORX\":{\"a\":1}}'")
        }
        val stored = catalog.pidPage(profile.shard, profile.docKey).items.single()
        catalog.savePid(
            stored.copy(
                details = stored.details.copy(
                    bits = 3,
                    bitIndex = 5,
                    function = "A*0.25",
                    round = 2,
                    signed = true,
                    responseBytes = true,
                    abrpRole = 4,
                    textValues = "0=off",
                    skipCycles = 2,
                    beforeCommand = "ATFCSH7E0",
                    afterCommand = "ATAR",
                ),
            ),
        )
        val raw = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { database ->
            CatalogSql.first(
                database,
                "SELECT raw_json FROM pids WHERE shard = ? AND doc_key = ?",
                arrayOf(profile.shard.toString(), profile.docKey),
            ) { it.getString(0) }
        }
        val json = JSONObject(raw!!)
        assertEquals("3A", json.getString("~"))
        assertEquals(1, json.getJSONObject("VENDORX").getInt("a"))
        assertEquals(3, json.getInt("BIT"))
        assertEquals(5, json.getInt("SBI"))
        assertEquals("A*0.25", json.getString("FR"))
        val reread = reopen().pidPage(profile.shard, profile.docKey).items.single()
        assertEquals(3, reread.details.bits)
        assertEquals(true, reread.details.signed)
        assertEquals("ATFCSH7E0", reread.details.beforeCommand)
        assertEquals(2, reread.details.skipCycles)
    }

    @Test
    fun `pid paging reads every row once and honours the filter`() {
        val profile = customProfile()
        repeat(5) { index -> catalog.savePid(pid(profile, "01%02X".format(index), "Value $index")) }
        val seen = mutableListOf<Int>()
        var after: Int? = null
        do {
            val page = catalog.pidPage(profile.shard, profile.docKey, limit = 2, afterSeq = after)
            seen += page.items.map { it.seq }
            after = page.nextKey?.toInt()
        } while (after != null)
        assertEquals(listOf(0, 1, 2, 3, 4), seen)
        assertEquals(1, catalog.pidPage(profile.shard, profile.docKey, filter = "Value 3").items.size)
        assertEquals(1, catalog.countPids(profile.shard, profile.docKey, filter = "Value 3"))
    }

    @Test
    fun `a pid change against a deleted profile is reported, not ignored`() {
        val profile = customProfile()
        val record = pid(profile, "010C", "RPM")
        catalog.deleteProfile(profile.shard, profile.docKey)
        assertFailsWith<CatalogException> { catalog.savePid(record) }
        assertFalse(file.length() == 0L)
    }

    @Test
    fun `the stats reflect the table contents`() {
        val stats = catalog.stats()
        assertEquals(3, stats.brands)
        assertEquals(4, stats.models)
        assertEquals(3, stats.profiles)
        assertEquals(4, stats.pids)
        assertEquals(4, stats.dtcCodes)
        assertEquals(2, stats.vagContainers)
        assertEquals(4, stats.vagItems)
        assertEquals(1, stats.renaultEcus)
        assertEquals(3, stats.embeddedEntries)
    }
}
