package com.odeeby.core.data.vehicle

import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** The persisted profile and the bounded live-PID selection used by diagnostics. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CatalogDashboardStoreTest {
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
    fun `a watched selection survives a new store and resolves the catalog rows`() {
        val profile = checkNotNull(catalog.profile(0, "0"))
        val store = CatalogDashboardStore(context)
        store.activate(profile)
        assertEquals(emptySet<Int>(), store.selectedSequences())
        store.toggle(profile, 0)
        store.toggle(profile, 1)

        val reopened = CatalogDashboardStore(context)
        assertEquals(setOf(0, 1), reopened.selectedSequences())
        val plan = checkNotNull(reopened.readPlan(catalog))
        assertEquals(profile.title, plan.profileTitle)
        assertEquals(listOf(0, 1), plan.records.map { it.seq })
        assertEquals(listOf("220105", "220156"), plan.records.map { it.command })
    }

    @Test
    fun `the dashboard accepts at most twelve PIDs and keeps the old selection`() {
        val profile = checkNotNull(catalog.profile(0, "0"))
        val store = CatalogDashboardStore(context)
        store.activate(profile)
        repeat(CatalogDashboardStore.MAX_DASHBOARD_PIDS) { store.toggle(profile, it) }
        assertEquals(CatalogDashboardStore.MAX_DASHBOARD_PIDS, store.selectedSequences().size)

        try {
            store.toggle(profile, CatalogDashboardStore.MAX_DASHBOARD_PIDS)
            fail("a thirteenth PID must be refused")
        } catch (expected: IllegalArgumentException) {
            assertEquals(CatalogDashboardStore.MAX_DASHBOARD_PIDS, store.selectedSequences().size)
        }
    }

    @Test
    fun `switching profiles clears the old selection but activating the same one keeps it`() {
        val first = checkNotNull(catalog.profile(0, "0"))
        val second = checkNotNull(catalog.profile(0, "1"))
        val store = CatalogDashboardStore(context)
        store.activate(first)
        store.toggle(first, 0)
        store.toggle(first, 1)

        store.activate(first)
        assertEquals(setOf(0, 1), store.selectedSequences())

        store.activate(second)
        assertEquals(emptySet<Int>(), store.selectedSequences())
        assertEquals(second.key, store.activeProfileKey())
        val plan = checkNotNull(store.readPlan(catalog))
        assertEquals(emptyList<Int>(), plan.records.map { it.seq })
    }

    @Test
    fun `an unknown persisted profile resolves to no plan`() {
        val store = CatalogDashboardStore(context)
        assertNull(store.activeProfileKey())
        assertNull(store.readPlan(catalog))
    }
}
