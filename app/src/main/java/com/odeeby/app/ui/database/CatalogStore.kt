package com.odeeby.app.ui.database

import com.odeeby.core.data.vehicle.Brand
import com.odeeby.core.data.vehicle.CatalogStats
import com.odeeby.core.data.vehicle.DtcRecord
import com.odeeby.core.data.vehicle.PidRecord
import com.odeeby.core.data.vehicle.ProfileSummary
import com.odeeby.core.data.vehicle.VehicleModel

/**
 * The catalog reads and writes the database screen performs.
 *
 * The screen sequences these operations itself, so it depends on this narrow
 * shape rather than on [com.odeeby.core.data.vehicle.VehicleCatalog] directly.
 * That keeps the ordering rules — which are the part that must never regress —
 * testable without a real SQLite file, and leaves the SQLite behaviour to the
 * catalog's own tests.
 */
interface CatalogStore {
    fun stats(): CatalogStats
    fun brands(filter: String): List<Brand>
    fun models(brandId: Long, filter: String): List<VehicleModel>
    fun profilesForModel(modelId: Long): List<ProfileSummary>
    fun pids(shard: Int, docKey: String, filter: String = ""): List<PidRecord>
    fun findDtc(code: String): List<DtcRecord>

    fun addBrand(name: String): Long
    fun renameBrand(id: Long, name: String)
    fun addModel(brandId: Long, name: String): Long
    fun renameModel(id: Long, name: String)
    fun addProfile(modelId: Long, alias: String): ProfileSummary
    fun savePid(record: PidRecord)
    fun deletePid(record: PidRecord)
    fun deleteBrand(id: Long)
    fun deleteModel(id: Long)
    fun removeProfile(modelId: Long, profile: ProfileSummary)
    fun deleteDtc(record: DtcRecord)
    fun addDtc(source: String, code: String, description: String): DtcRecord
}
