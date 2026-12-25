package com.odeeby.app.datapack

import android.content.Context
import android.net.Uri
import com.odeeby.app.OdeebyApp
import com.odeeby.core.obd.ImportResult
import org.junit.After
import org.junit.Assert.assertEquals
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DataPackRepositoryTest {
    private lateinit var context: Context
    private lateinit var directory: File

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        directory = File(context.filesDir, "data_packs")
        directory.deleteRecursively()
    }

    @After
    fun tearDown() {
        directory.deleteRecursively()
    }

    @Test
    fun `valid pack persists atomically and invalid pack changes nothing`() {
        val repository = DataPackRepository(context)
        val imported = repository.import(VALID)
        assertTrue(imported is ImportResult.Success)
        assertEquals("toyota-generic", repository.active.value?.id)
        assertNotNull(repository.activeJson())

        val invalid = VALID.replace("\"pid\": \"0C\"", "\"pid\": \"F190\"")
        val rejected = repository.import(invalid)
        assertTrue(rejected is ImportResult.Rejected)
        assertEquals("toyota-generic", repository.active.value?.id)
        assertTrue(repository.activeJson()!!.contains("\"pid\": \"0C\""))
    }

    @Test
    fun `active pack can be selected exported and deleted`() {
        val repository = DataPackRepository(context)
        repository.import(VALID)
        assertTrue(repository.select("toyota-generic"))
        assertEquals(1, repository.listPacks().size)
        assertTrue(repository.activeJson()!!.contains("Engine RPM"))
        assertTrue(repository.delete("toyota-generic"))
        assertNull(repository.active.value)
        assertTrue(repository.listPacks().isEmpty())
    }

    @Test
    fun `view model imports a selected JSON document`() {
        val app = RuntimeEnvironment.getApplication() as OdeebyApp
        val document = File(context.cacheDir, "selected-pack.json").apply { writeText(VALID) }
        val viewModel = DataPackViewModel(app)

        viewModel.import(Uri.fromFile(document))

        assertEquals("toyota-generic", viewModel.active.value?.id)
        assertNotNull(viewModel.exportActive())
    }

    companion object {
        private val VALID = """
            {
              "schemaVersion": "1.0",
              "id": "toyota-generic",
              "version": "1.0.0",
              "displayName": "Toyota generic",
              "brand": "Toyota",
              "provenance": {
                "source": "OBDex",
                "license": "CC0-1.0",
                "date": "2026-01-01",
                "verification": "source-documented"
              },
              "pids": [
                {
                  "id": "engine-rpm",
                  "mode": "01",
                  "pid": "0C",
                  "name": "Engine RPM",
                  "unit": "rpm",
                  "bytes": 2,
                  "formula": "((A*256)+B)/4",
                  "provenance": {
                    "source": "OBDex",
                    "license": "CC0-1.0",
                    "date": "2026-01-01",
                    "verification": "source-documented"
                  }
                }
              ],
              "dtcs": [],
              "modules": []
            }
        """.trimIndent()
    }
}
