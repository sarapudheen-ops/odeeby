package com.odeeby.app

import android.app.Application
import com.odeeby.app.adapter.AdapterConnectionManager
import com.odeeby.app.datapack.DataPackRepository
import com.odeeby.app.diagnostics.DiagnosticsRepository
import com.odeeby.core.data.vehicle.VehicleCatalog
import com.odeeby.core.obd.ObdService

/**
 * Odeeby application.
 *
 * Private garage tool: no analytics, no cloud, no Play Store. The app is
 * offline-first; VIN and manufacturer data-pack decoding happen on-device.
 *
 * There is exactly one adapter connection for the whole process, owned here.
 * The screens and the foreground service share it, so a rotation or a screen
 * change can never open a second Bluetooth link.
 */
class OdeebyApp : Application() {

    val connections: AdapterConnectionManager by lazy { AdapterConnectionManager(this) }

    /** Shared writable catalog; the first open unpacks the bundled database. */
    val vehicleCatalog: VehicleCatalog by lazy { VehicleCatalog(this) }

    /** Validated manufacturer packs, stored only on this device. */
    val dataPacks: DataPackRepository by lazy { DataPackRepository(this) }

    /**
     * The last read of the car. It outlives a screen rotation so the values a
     * mechanic just read do not vanish, and it can only ever use the read-only
     * [ObdService].
     */
    val diagnostics: DiagnosticsRepository by lazy {
        DiagnosticsRepository {
            connections.adapter.currentSession?.let { ObdService(it) }
        }
    }
}
