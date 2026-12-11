package com.odeeby.app.ui.database

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.odeeby.app.OdeebyApp
import com.odeeby.core.data.vehicle.Brand
import com.odeeby.core.data.vehicle.PidRecord
import com.odeeby.core.data.vehicle.ProfileSummary
import com.odeeby.core.data.vehicle.VehicleCatalog
import com.odeeby.core.data.vehicle.VehicleModel
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Loads and edits the offline vehicle catalog on a worker thread. */
class DatabaseViewModel(application: Application) : AndroidViewModel(application) {
    private val catalog: VehicleCatalog = (application as OdeebyApp).vehicleCatalog
    private val _ui = MutableStateFlow(DatabaseUiState())
    val ui: StateFlow<DatabaseUiState> = _ui.asStateFlow()

    private val _backup = MutableStateFlow(BackupUiState())
    val backup: StateFlow<BackupUiState> = _backup.asStateFlow()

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

    fun backToBrands() {
        _ui.value = _ui.value.copy(selection = CatalogSelection())
    }

    fun backToModels() {
        _ui.value = _ui.value.copy(selection = _ui.value.selection.copy(model = null, profile = null))
    }

    fun backToProfiles() {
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

    fun savePid(existing: PidRecord?, form: PidForm) = edit {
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

    fun addDtc(source: String, code: String, description: String) = edit {
        catalog.addDtc(source, code, description)
        _ui.value = _ui.value.copy(
            dtcResults = catalog.findDtc(code),
            stats = catalog.stats(),
        )
    }

    fun findDtc(code: String) = load {
        _ui.value = _ui.value.copy(dtcResults = catalog.findDtc(code))
    }

    fun clearMessage() {
        _ui.value = _ui.value.copy(message = null)
    }

    // ----------------------------------------------------- identity/backup ---

    /** Reads the version and size lines shown at the top of the backup tab. */
    fun refreshIdentity() = load {
        _backup.value = _backup.value.copy(
            identity = catalog.identity(),
            installStatus = catalog.installStatus,
            problem = null,
        )
    }

    /**
     * Writes a verified snapshot to the document the user picked.
     *
     * The snapshot is built in app-private storage first (SQLite's VACUUM INTO
     * cannot write to a content URI), then copied across through the returned
     * stream. Nothing is written to the user's file until the snapshot has
     * passed its own verification.
     */
    fun exportTo(context: Context, uri: Uri) = maintenance {
        val snapshot = File(context.cacheDir, "catalog-export.db")
        try {
            catalog.exportTo(snapshot)
            context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
                snapshot.inputStream().use { it.copyTo(output) }
            } ?: error("That file could not be opened for writing.")
            "Exported ${snapshot.length()} bytes to ${displayName(context, uri)}."
        } finally {
            snapshot.delete()
        }
    }

    /**
     * Replaces the catalog with the picked file, after the catalog has verified it.
     *
     * The document is copied into app-private storage first, because the
     * catalog's import path needs a real file to validate and to move into
     * place.
     */
    fun importFrom(context: Context, uri: Uri) = maintenance {
        val staged = File(context.cacheDir, "catalog-import.db")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                staged.outputStream().use { output -> input.copyTo(output) }
            } ?: error("That file could not be opened for reading.")
            val result = catalog.importFrom(staged)
            refreshBlocking()
            result.message
        } finally {
            staged.delete()
        }
    }

    fun resetToBundled() = maintenance { catalog.resetToBundled().message }

    fun mergeBundledAsset() = maintenance { catalog.mergeBundledAsset().message }

    private fun displayName(context: Context, uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else uri.lastPathSegment
        } ?: uri.lastPathSegment ?: "the chosen file"
    }.getOrDefault("the chosen file")

    /** Runs one maintenance action and reports what it did, or why it failed. */
    private fun maintenance(block: () -> String) {
        viewModelScope.launch(Dispatchers.IO) {
            _backup.value = _backup.value.copy(busy = true, problem = null, lastResult = null)
            try {
                val message = block()
                _backup.value = _backup.value.copy(
                    busy = false,
                    lastResult = message,
                    identity = catalog.identity(),
                    installStatus = catalog.installStatus,
                )
            } catch (error: Exception) {
                _backup.value = _backup.value.copy(
                    busy = false,
                    problem = error.message ?: "The catalog operation failed.",
                )
            }
        }
    }

    private fun refreshBlocking() {
        _ui.value = _ui.value.copy(stats = catalog.stats(), brands = catalog.brands())
    }

    private fun load(block: () -> Unit) = viewModelScope.launch(Dispatchers.IO) {
        _ui.value = _ui.value.copy(loading = true)
        try {
            block()
            _ui.value = _ui.value.copy(loading = false)
        } catch (error: Exception) {
            showError(error)
        }
    }

    private fun edit(block: () -> Unit) = viewModelScope.launch(Dispatchers.IO) {
        try {
            block()
            _ui.value = _ui.value.copy(message = null)
        } catch (error: Exception) {
            showError(error)
        }
    }

    private fun showError(error: Exception) {
        _ui.value = _ui.value.copy(
            loading = false,
            message = error.message ?: "The database operation failed.",
        )
    }
}
