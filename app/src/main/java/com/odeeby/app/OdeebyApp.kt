package com.odeeby.app

import android.app.Application
import com.odeeby.app.adapter.AdapterConnectionManager
import com.odeeby.app.diagnostics.DiagnosticsRepository
import com.odeeby.core.data.vehicle.CatalogDashboardStore
import com.odeeby.core.data.vehicle.VehicleCatalog
import com.odeeby.core.obd.ObdService

/**
 * Odeeby application.
 *
 * Private garage tool: no analytics, no cloud, no Play Store. The app is
 * offline-first; the only optional network call is VIN decoding through
 * NHTSA vPIC, added in M4.
 *
 * There is exactly one adapter connection for the whole process, owned here.
 * The screens and the foreground service share it, so a rotation or a screen
 * change can never open a second Bluetooth link.
 */
class OdeebyApp : Application() {

    val connections: AdapterConnectionManager by lazy { AdapterConnectionManager(this) }

    /** Shared writable catalog; the first open unpacks the bundled database. */
    val vehicleCatalog: VehicleCatalog by lazy { VehicleCatalog(this) }

    /** Persisted active profile and the small custom live-PID selection. */
    val dashboardStore: CatalogDashboardStore by lazy { CatalogDashboardStore(this) }

    /**
     * The last read of the car. It outlives a screen rotation so the values a
     * mechanic just read do not vanish, and it can only ever use the read-only
     * [ObdService].
     */
    val diagnostics: DiagnosticsRepository by lazy {
        DiagnosticsRepository(
            serviceProvider = { connections.adapter.currentSession?.let { ObdService(it) } },
            dtcLookup = vehicleCatalog::findDtc,
            catalogPlan = { dashboardStore.readPlan(vehicleCatalog) },
        )
    }
}
