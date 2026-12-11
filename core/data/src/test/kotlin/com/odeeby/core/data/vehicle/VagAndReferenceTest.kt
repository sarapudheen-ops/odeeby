package com.odeeby.core.data.vehicle

import android.content.Context
import org.json.JSONObject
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

/** VAG containers, offset resolution, F/G rows, model codes and the read-only reference sets. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VagAndReferenceTest {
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

    // -------------------------------------------------------------- VAG ---

    @Test
    fun `containers page by id and report their row counts`() {
        val page = catalog.vag.containers(limit = 1)
        assertEquals(listOf(0), page.items.map { it.id })
        assertEquals(2, catalog.vag.countContainers())
        assertEquals(listOf(1), catalog.vag.containers(limit = 1, afterKey = page.nextKey).items.map { it.id })
        val container = catalog.vag.container(0)
        assertEquals(2, container?.fRows)
        assertEquals(2, container?.gRows)
        assertEquals(3, container?.items)
    }

    @Test
    fun `item strings are resolved from the string table and raw codes are kept`() {
        val item = catalog.vag.item(0, 0)
        assertNotNull(item)
        assertEquals("EGR vacuum regulator, short circuit to ground", item?.enLong)
        assertEquals("Клапан рециркуляции ОГ", item?.ru)
        assertEquals("Ventil für Abgasrückführung", item?.de)
        assertEquals("EGR vacuum regulator", item?.enShort)
        assertEquals("P140100", item?.code)
        assertEquals("the encoded reference is preserved", 2620, item?.codeReferenceRaw)
        assertEquals(100, item?.enLongOffset)
    }

    @Test
    fun `items page by sequence and filter across every language`() {
        val first = catalog.vag.items(0, limit = 2)
        assertEquals(listOf(0, 1), first.items.map { it.seq })
        assertEquals(listOf(2), catalog.vag.items(0, limit = 2, afterSeq = first.nextKey?.toInt()).items.map { it.seq })
        assertEquals(2, catalog.vag.items(0, search = "torque").items.size)
        assertEquals(
            "the count and the page are computed from the same predicate",
            2,
            catalog.vag.countItems(0, search = "torque"),
        )
        assertEquals(
            "searching by a code finds the one row that uses it",
            1,
            catalog.vag.items(0, search = "P133600").items.size,
        )
        assertEquals(2, catalog.vag.items(0, search = "P14").items.size)
        // Every item in container 0 points at the same Russian string.
        assertEquals(3, catalog.vag.items(0, search = "Клапан").items.size)
        assertEquals(0, catalog.vag.items(0, search = "nothing-matches").items.size)
    }

    @Test
    fun `F and G rows belong to one container and page separately`() {
        assertEquals(listOf("AU21X", "AU27X"), catalog.vag.fRows(0).items.map { it.text })
        assertEquals(listOf("AU35X"), catalog.vag.fRows(1).items.map { it.text })
        assertEquals(listOf("BV_EnginContrModul1UDS"), catalog.vag.gRows(0, limit = 1).items.map { it.text })
        assertTrue(catalog.vag.gRows(1).items.isEmpty())
        assertEquals(listOf("EV_ECM00BTD03004L907445A"), catalog.vag.gRows(0, limit = 1, afterSeq = 0).items.map { it.text })
    }

    @Test
    fun `the string table pages by offset and can be searched`() {
        val page = catalog.vag.strings(limit = 3)
        assertEquals(3, page.items.size)
        // The three P-codes are rows 0, 8 and 16; only rows 0 and 8 contain "P14".
        assertEquals(2, catalog.vag.strings(search = "P14").items.size)
        assertEquals(2, catalog.vag.countStrings(search = "P14"))
        assertEquals(1, catalog.vag.countStrings(search = "Abgasrückführung"))
        assertEquals("P140100", catalog.vag.textAt(0))
        assertEquals("Ventil für Abgasrückführung", catalog.vag.textAt(300))
        assertNull(catalog.vag.textAt(12345))
    }

    @Test
    fun `model codes carry their decoded list and raw json`() {
        val codes = catalog.vag.modelCodes()
        assertEquals(listOf("AU21X", "AU27X"), codes.items.map { it.name })
        val first = codes.items.first()
        assertEquals(listOf("8X", "8U"), first.modelCodes)
        assertEquals(2011, first.startYear)
        assertEquals("AU21X", JSONObject(first.rawJson).getString("Name"))
        assertEquals(1, catalog.vag.modelCodes(search = "GB").items.size)
        assertEquals(first, catalog.vag.modelCode(1))
    }

    // ------------------------------------------------------- reference ---

    @Test
    fun `Renault ECUs list, search and parse their identifications`() {
        val page = catalog.reference.renaultEcus()
        assertEquals(1, page.items.size)
        val ecu = page.items.single()
        assertEquals("740", ecu.requestHeader)
        assertEquals("760", ecu.responseHeader)
        assertEquals(2, ecu.identCount)
        val idents = catalog.reference.renaultIdents(ecu)
        assertEquals(listOf("BOSCH", "303337"), idents.map { it.supplier })
        assertEquals(4, idents.first().diagVersion)
        assertEquals("81298", idents.first().software)
        assertEquals(1, catalog.reference.countRenaultEcus("BOSCH"))
        assertEquals(0, catalog.reference.countRenaultEcus("no-such-ecu"))
    }

    @Test
    fun `embedded databases list their kind size and entry count`() {
        val databases = catalog.reference.embeddedDatabases()
        assertEquals(listOf("Renault.ABSESC_X_ALL_1003.db", "mqbadaptations.db"), databases.map { it.name })
        assertEquals("bson", databases.first().kind)
        assertEquals(8725L, databases.first().sourceSize)
        assertEquals(2, databases.first().entryCount)
    }

    @Test
    fun `embedded entries filter by database, uid, name and description`() {
        val renault = catalog.reference.embeddedEntries("Renault.ABSESC_X_ALL_1003.db")
        assertEquals(2, renault.items.size)
        assertEquals(10000L, renault.items.first().uid)
        assertEquals("224BF0", renault.items.first().address)
        assertEquals(1, catalog.reference.countEmbeddedEntries("mqbadaptations.db"))
        assertEquals(1, catalog.reference.embeddedEntries(null, query = "10002").items.size)
        assertEquals(2, catalog.reference.embeddedEntries(null, query = "Only for ABS").items.size)
        assertEquals(1, catalog.reference.embeddedEntries(null, query = "Start/Stop").items.size)
        assertEquals(3, catalog.reference.countEmbeddedEntries())
    }

    @Test
    fun `an entry keeps its raw json verbatim and formats it for display`() {
        val entry = catalog.reference.embeddedEntry("mqbadaptations.db", 0)
        assertNotNull(entry)
        assertTrue(entry!!.rawJson.contains("\"UID\":500"))
        val pretty = ReferenceRepository.pretty(entry.rawJson)
        assertTrue(pretty.contains("\n"))
        assertEquals("not json", ReferenceRepository.pretty("not json"))
    }
}
