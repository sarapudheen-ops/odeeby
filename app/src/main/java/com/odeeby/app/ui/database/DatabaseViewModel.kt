package com.odeeby.app.ui.database

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.odeeby.app.OdeebyApp
import com.odeeby.core.data.vehicle.Brand
import com.odeeby.core.data.vehicle.PidRecord
import com.odeeby.core.data.vehicle.ProfileSummary
import com.odeeby.core.data.vehicle.VehicleCatalog
import com.odeeby.core.data.vehicle.VehicleModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Loads and edits the offline vehicle catalog on a worker thread. */
class DatabaseViewModel(application: Application) : AndroidViewModel(application) {
    private val catalog: VehicleCatalog = (application as OdeebyApp).vehicleCatalog
    private val operationMutex = Mutex()
    private val _ui = MutableStateFlow(DatabaseUiState())
    val ui: StateFlow<DatabaseUiState> = _ui.asStateFlow()

    init {
        refresh()
    }

    fun refresh() = load {
        _ui.value = _ui.value.copy(
            stats = catalog.stats(),
            brands = catalog.brands(),
        )
    }

    fun filterBrands(query: String) = load {
        _ui.value = _ui.value.copy(brands = catalog.brands(query))
    }

    fun filterModels(query: String) = load {
        val brand = _ui.value.selection.brand ?: return@load
        _ui.value = _ui.value.copy(models = catalog.models(brand.id, query))
    }

    fun filterPids(query: String) = load {
        val profile = _ui.value.selection.profile ?: return@load
        _ui.value = _ui.value.copy(pids = catalog.pids(profile.shard, profile.docKey, query))
    }

    fun selectBrand(brand: Brand) = load {
        _ui.value = _ui.value.copy(
            selection = CatalogSelection(brand = brand),
            models = catalog.models(brand.id),
        )
    }

    fun selectModel(model: VehicleModel) = load {
        val brand = _ui.value.selection.brand
        _ui.value = _ui.value.copy(
            selection = CatalogSelection(brand = brand, model = model),
            profiles = catalog.profilesForModel(model.id),
        )
    }

    fun selectProfile(profile: ProfileSummary) = load {
        val selection = _ui.value.selection
        _ui.value = _ui.value.copy(
            selection = selection.copy(profile = profile),
            pids = catalog.pids(profile.shard, profile.docKey),
        )
    }

    fun backToBrands() = immediate {
        _ui.value = _ui.value.copy(selection = CatalogSelection())
    }

    fun backToModels() = immediate {
        _ui.value = _ui.value.copy(selection = _ui.value.selection.copy(model = null, profile = null))
    }

    fun backToProfiles() = immediate {
        _ui.value = _ui.value.copy(selection = _ui.value.selection.copy(profile = null))
    }

    fun addBrand(name: String) = edit {
        catalog.addBrand(name)
        refreshBlocking()
    }

    fun renameBrand(brand: Brand, name: String) = edit {
        catalog.renameBrand(brand.id, name)
        refreshBlocking()
    }

    fun addModel(name: String) = edit {
        val brand = _ui.value.selection.brand ?: return@edit
        catalog.addModel(brand.id, name)
        _ui.value = _ui.value.copy(models = catalog.models(brand.id), stats = catalog.stats())
    }

    fun renameModel(model: VehicleModel, name: String) = edit {
        catalog.renameModel(model.id, name)
        val brand = _ui.value.selection.brand ?: return@edit
        _ui.value = _ui.value.copy(models = catalog.models(brand.id))
    }

    fun addProfile(alias: String) = edit {
        val model = _ui.value.selection.model ?: return@edit
        catalog.createProfile(model.id, alias)
        _ui.value = _ui.value.copy(profiles = catalog.profilesForModel(model.id), stats = catalog.stats())
    }

    fun savePid(existing: PidRecord?, form: PidForm, onSuccess: () -> Unit = {}) = edit(onSuccess) {
        val profile = _ui.value.selection.profile ?: return@edit
        val record = form.toRecord(profile, existing?.seq ?: -1)
        catalog.savePid(record)
        _ui.value = _ui.value.copy(
            pids = catalog.pids(profile.shard, profile.docKey),
            stats = catalog.stats(),
        )
    }

    fun deletePid(record: PidRecord) = edit {
        val profile = _ui.value.selection.profile ?: return@edit
        catalog.deletePid(record)
        _ui.value = _ui.value.copy(
            pids = catalog.pids(profile.shard, profile.docKey),
            stats = catalog.stats(),
        )
    }

    fun addDtc(source: String, code: String, description: String, onSuccess: () -> Unit = {}) = edit(onSuccess) {
        catalog.addDtc(source, code, description)
        _ui.value = _ui.value.copy(
            dtcResults = catalog.findDtc(code),
            stats = catalog.stats(),
        )
    }

    fun findDtc(code: String) = load {
        _ui.value = _ui.value.copy(dtcResults = catalog.findDtc(code))
    }

    fun clearMessage() = immediate {
        _ui.value = _ui.value.copy(message = null)
    }

    private fun refreshBlocking() {
        _ui.value = _ui.value.copy(stats = catalog.stats(), brands = catalog.brands())
    }

    private fun immediate(block: () -> Unit) = viewModelScope.launch(Dispatchers.IO) {
        operationMutex.withLock { block() }
    }

    private fun load(block: () -> Unit) = viewModelScope.launch(Dispatchers.IO) {
        operationMutex.withLock {
            _ui.value = _ui.value.copy(loading = true)
            try {
                block()
                _ui.value = _ui.value.copy(loading = false)
            } catch (error: Exception) {
                showError(error)
            }
        }
    }

    private fun edit(onSuccess: () -> Unit = {}, block: () -> Unit) = viewModelScope.launch(Dispatchers.IO) {
        operationMutex.withLock {
            try {
                block()
                _ui.value = _ui.value.copy(message = null)
                viewModelScope.launch(Dispatchers.Main) { onSuccess() }
            } catch (error: Exception) {
                showError(error)
            }
        }
    }

    private fun showError(error: Exception) {
        _ui.value = _ui.value.copy(
            loading = false,
            message = error.message ?: "The database operation failed.",
        )
    }
}
