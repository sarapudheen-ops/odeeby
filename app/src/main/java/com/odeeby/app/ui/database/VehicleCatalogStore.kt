package com.odeeby.app.ui.database

import com.odeeby.core.data.vehicle.Brand
import com.odeeby.core.data.vehicle.CatalogStats
import com.odeeby.core.data.vehicle.DtcRecord
import com.odeeby.core.data.vehicle.PidRecord
import com.odeeby.core.data.vehicle.ProfileSummary
import com.odeeby.core.data.vehicle.VehicleCatalog
import com.odeeby.core.data.vehicle.VehicleModel

/** The real catalog behind [CatalogStore]; every call goes straight to SQLite. */
class VehicleCatalogStore(private val catalog: VehicleCatalog) : CatalogStore {
    override fun stats(): CatalogStats = catalog.stats()

    override fun brands(filter: String): List<Brand> = catalog.brands(filter)

    override fun models(brandId: Long, filter: String): List<VehicleModel> = catalog.models(brandId, filter)

    override fun profilesForModel(modelId: Long): List<ProfileSummary> = catalog.profilesForModel(modelId)

    override fun pids(shard: Int, docKey: String, filter: String): List<PidRecord> = catalog.pids(shard, docKey, filter)

    override fun findDtc(code: String): List<DtcRecord> = catalog.findDtc(code)

    override fun addBrand(name: String): Long = catalog.addBrand(name)

    override fun renameBrand(id: Long, name: String) = catalog.renameBrand(id, name)

    override fun addModel(brandId: Long, name: String): Long = catalog.addModel(brandId, name)

    override fun renameModel(id: Long, name: String) = catalog.renameModel(id, name)

    override fun addProfile(modelId: Long, alias: String): ProfileSummary = catalog.createProfile(modelId, alias)

    override fun savePid(record: PidRecord) = catalog.savePid(record)

    override fun deletePid(record: PidRecord) = catalog.deletePid(record)

    override fun deleteBrand(id: Long) = catalog.deleteBrand(id)

    override fun deleteModel(id: Long) = catalog.deleteModel(id)

    override fun removeProfile(modelId: Long, profile: ProfileSummary) =
        catalog.removeProfile(modelId, profile.shard, profile.docKey)

    override fun deleteDtc(record: DtcRecord) = catalog.deleteDtc(record.source, record.seq)

    override fun addDtc(source: String, code: String, description: String): DtcRecord = catalog.addDtc(source, code, description)
}
