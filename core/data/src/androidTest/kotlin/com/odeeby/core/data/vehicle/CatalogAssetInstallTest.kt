package com.odeeby.core.data.vehicle

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Proves the catalog bundled in the APK can actually be installed on a device.
 *
 * Packaging renames the repository's gzipped asset, so this test is the guard
 * against the installer and the APK drifting apart again.
 */
@RunWith(AndroidJUnit4::class)
class CatalogAssetInstallTest {
    @Test
    fun bundled_catalog_installs_and_reads_brands() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.deleteDatabase("vehicle_catalog.db")
        context.getDatabasePath("vehicle_catalog.base.gz").delete()
        val catalog = VehicleCatalog(context)
        try {
            assertTrue("bundled catalog must install with brands", catalog.brands().isNotEmpty())
        } finally {
            catalog.close()
        }
    }
}
