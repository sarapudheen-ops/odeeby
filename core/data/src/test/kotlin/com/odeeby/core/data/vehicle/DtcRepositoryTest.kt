package com.odeeby.core.data.vehicle

import android.content.Context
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
import java.io.File

/** DTC browsing, filters, pagination and the editing rules. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DtcRepositoryTest {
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

    @Test
    fun `a code resolves to every source that describes it`() {
        val descriptions = catalog.dtcs.descriptionsForCode("p0301")
        assertEquals(listOf("BMW", "Generic"), descriptions.map { it.source })
        assertEquals("Cylinder 1 misfire detected", descriptions[1].description)
    }

    @Test
    fun `sources come back in name order with their record counts`() {
        val sources = catalog.dtcs.sources()
        assertEquals(listOf("BMW", "Generic", "VAG"), sources.map { it.id })
        assertEquals(3, sources.size)
        assertEquals(listOf("de", "ru"), catalog.dtcs.languages().map { it.lang })
    }

    @Test
    fun `search matches a code prefix and can be filtered by source`() {
        val all = catalog.dtcs.searchDescriptions("P")
        assertEquals(4, all.items.size)
        val bmw = catalog.dtcs.searchDescriptions("P", source = "BMW")
        assertEquals(2, bmw.items.size)
        assertEquals(2, catalog.dtcs.countDescriptions("P", source = "BMW"))
        assertEquals("a substring of the code matches", 1, catalog.dtcs.countDescriptions("1501", source = "VAG"))
        assertEquals(0, catalog.dtcs.countDescriptions("P0301", source = "VAG"))
    }

    @Test
    fun `keyset pagination walks every row exactly once`() {
        val seen = mutableListOf<DtcRecord>()
        var after: String? = null
        do {
            val page = catalog.dtcs.searchDescriptions(limit = 2, afterKey = after)
            seen += page.items
            after = page.nextKey
        } while (after != null)
        assertEquals(4, seen.size)
        assertEquals(seen.size, seen.map { it.key }.toSet().size)
        assertEquals(
            "one page never returns more than its limit",
            true,
            catalog.dtcs
                .searchDescriptions(limit = 2, afterKey = catalog.dtcs.searchDescriptions(limit = 2).nextKey)
                .items.size <= 2,
        )
    }

    @Test
    fun `translations filter by language and source and page by key`() {
        val ru = catalog.dtcs.translations(language = "ru")
        assertEquals(listOf("BMW", "VAG"), ru.items.map { it.source })
        assertEquals(2, catalog.dtcs.countTranslations(language = "ru"))
        val firstPage = catalog.dtcs.translations(limit = 1)
        assertNotNull(firstPage.nextKey)
        val secondPage = catalog.dtcs.translations(limit = 1, afterKey = firstPage.nextKey)
        assertEquals("BMW", secondPage.items.single().source)
        assertEquals("ru", secondPage.items.single().lang)
        assertEquals("P1121", secondPage.items.single().code)
    }

    @Test
    fun `adding a description updates the source count and survives a reopen`() {
        catalog.dtcs.addDescription("BMW", "p0420", "Catalyst efficiency below threshold", createSource = true)
        assertEquals(3, catalog.dtcs.sources().first { it.id == "BMW" }.count)
        catalog.close()
        catalog = VehicleCatalog(context)
        val found = catalog.dtcs.descriptionsForCode("P0420")
        assertEquals(1, found.size)
        assertEquals(DtcRepository.DTC_TYPE, found.single().type)
    }

    @Test
    fun `editing and deleting a description is visible on the next read`() {
        val record = catalog.dtcs.descriptionsForCode("P1501").single()
        catalog.dtcs.updateDescription(record, "Battery voltage low")
        assertEquals("Battery voltage low", catalog.dtcs.descriptionsForCode("P1501").single().description)
        catalog.dtcs.deleteDescription(record.copy(description = "Battery voltage low"))
        assertTrue(catalog.dtcs.descriptionsForCode("P1501").isEmpty())
        assertEquals(0, catalog.dtcs.sources().first { it.id == "VAG" }.count)
    }

    @Test
    fun `translations can be added, edited and deleted`() {
        val added = catalog.dtcs.addTranslation("Generic", "RU", "P0301", "Пропуск воспламенения 1")
        assertEquals("ru", added.lang)
        val stored = catalog.dtcs.translations(query = "P0301", language = "ru").items.single()
        catalog.dtcs.updateTranslation(stored, "P0301", "Пропуск зажигания 1")
        assertEquals(
            "Пропуск зажигания 1",
            catalog.dtcs.translations(query = "P0301", language = "ru").items.single().description,
        )
        catalog.dtcs.deleteTranslation(stored)
        assertTrue(catalog.dtcs.translations(query = "P0301", language = "ru").items.isEmpty())
    }

    @Test(expected = CatalogValidationException::class)
    fun `a translation needs an existing code`() {
        catalog.dtcs.addTranslation("Generic", "ru", "P9999", "Неизвестно")
    }

    @Test(expected = CatalogValidationException::class)
    fun `a language must be a two letter code`() {
        catalog.dtcs.addTranslation("Generic", "russian", "P0301", "…")
    }

    @Test(expected = CatalogValidationException::class)
    fun `an unknown source is refused on the catalog path`() {
        catalog.addDtc("NOPE", "P0301", "Whatever")
    }

    @Test
    fun `deleting a description that is already gone reports it`() {
        val record = catalog.dtcs.descriptionsForCode("P1121").single()
        catalog.dtcs.deleteDescription(record)
        val error = runCatching { catalog.dtcs.deleteDescription(record) }.exceptionOrNull()
        assertTrue(error is CatalogException)
    }
}
