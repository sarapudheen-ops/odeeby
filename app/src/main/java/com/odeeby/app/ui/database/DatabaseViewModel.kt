package com.odeeby.app.ui.database

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.odeeby.app.OdeebyApp
import com.odeeby.core.data.vehicle.Brand
import com.odeeby.core.data.vehicle.DtcRecord
import com.odeeby.core.data.vehicle.PidRecord
import com.odeeby.core.data.vehicle.ProfileSummary
import com.odeeby.core.data.vehicle.VehicleModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow

/**
 * The database screen's Android entry point.
 *
 * The sequencing rules live in [CatalogEditing], which is a plain class so they
 * can be tested without an Application or a real database. This class only wires
 * that to the process-wide writable catalog and this ViewModel's scope, so a
 * configuration change cannot leave two sequences running against one catalog.
 */
class DatabaseViewModel(application: Application) : AndroidViewModel(application) {
    private val editing = CatalogEditing(
        catalog = VehicleCatalogStore((application as OdeebyApp).vehicleCatalog),
        scope = viewModelScope,
        worker = Dispatchers.IO,
    )

    val ui: StateFlow<DatabaseUiState> = editing.ui

    init {
        refresh()
    }

    fun refresh(): Job = editing.refresh()

    fun filterBrands(query: String): Job = editing.filterBrands(query)

    fun filterModels(query: String): Job = editing.filterModels(query)

    fun filterPids(query: String): Job = editing.filterPids(query)

    fun selectBrand(brand: Brand): Job = editing.selectBrand(brand)

    fun selectModel(model: VehicleModel): Job = editing.selectModel(model)

    fun selectProfile(profile: ProfileSummary): Job = editing.selectProfile(profile)

    fun backToBrands(): Job = editing.backToBrands()

    fun backToModels(): Job = editing.backToModels()

    fun backToProfiles(): Job = editing.backToProfiles()

    fun addBrand(name: String, onSuccess: () -> Unit = {}): Job = editing.addBrand(name, onSuccess)

    fun renameBrand(brand: Brand, name: String, onSuccess: () -> Unit = {}): Job =
        editing.renameBrand(brand, name, onSuccess)

    fun addModel(name: String, onSuccess: () -> Unit = {}): Job = editing.addModel(name, onSuccess)

    fun renameModel(model: VehicleModel, name: String, onSuccess: () -> Unit = {}): Job =
        editing.renameModel(model, name, onSuccess)

    fun addProfile(alias: String, onSuccess: () -> Unit = {}): Job = editing.addProfile(alias, onSuccess)

    fun savePid(existing: PidRecord?, form: PidForm, onSuccess: () -> Unit = {}): Job =
        editing.savePid(existing, form, onSuccess)

    fun deletePid(record: PidRecord, onSuccess: () -> Unit = {}): Job = editing.deletePid(record, onSuccess)

    fun deleteBrand(brand: Brand, onSuccess: () -> Unit = {}): Job = editing.deleteBrand(brand, onSuccess)

    fun deleteModel(model: VehicleModel, onSuccess: () -> Unit = {}): Job = editing.deleteModel(model, onSuccess)

    fun removeProfile(profile: ProfileSummary, onSuccess: () -> Unit = {}): Job = editing.removeProfile(profile, onSuccess)

    fun deleteDtc(record: DtcRecord, onSuccess: () -> Unit = {}): Job = editing.deleteDtc(record, onSuccess)

    fun addDtc(source: String, code: String, description: String, onSuccess: () -> Unit = {}): Job =
        editing.addDtc(source, code, description, onSuccess)

    fun findDtc(code: String): Job = editing.findDtc(code)

    fun clearMessage(): Job = editing.clearMessage()
}
