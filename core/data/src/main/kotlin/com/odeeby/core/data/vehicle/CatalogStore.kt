package com.odeeby.core.data.vehicle

/** Blocking catalog operations. The UI runs them on a worker, never in composition. */
interface CatalogStore {
    fun stats(): CatalogStats
    fun backup(): WorkshopBackup
    fun restore(backup: WorkshopBackup)
    fun brands(filter: String = ""): List<Brand>
    fun models(brandId: Long, filter: String = ""): List<VehicleModel>
    fun profilesForModel(modelId: Long): List<ProfileSummary>
    fun pids(shard: Int, docKey: String, filter: String = ""): List<PidRecord>
    fun findDtc(code: String): List<DtcRecord>
    fun addBrand(name: String): Long
    fun renameBrand(brand: Brand, name: String)
    fun addModel(brandId: Long, name: String): Long
    fun renameModel(model: VehicleModel, name: String)
    fun createProfile(modelId: Long, requestedAlias: String): ProfileSummary
    fun copyProfile(modelId: Long, source: ProfileSummary, requestedAlias: String): ProfileSummary
    fun savePid(record: PidRecord)
    fun deletePid(record: PidRecord)
    fun addDtc(source: String, code: String, description: String): DtcRecord
}
