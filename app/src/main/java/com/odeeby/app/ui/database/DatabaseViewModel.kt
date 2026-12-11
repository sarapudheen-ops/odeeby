package com.odeeby.app.ui.database

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.odeeby.app.OdeebyApp
import com.odeeby.core.data.vehicle.Brand
import com.odeeby.core.data.vehicle.DtcRecord
import com.odeeby.core.data.vehicle.DtcTranslation
import com.odeeby.core.data.vehicle.EmbeddedDatabase
import com.odeeby.core.data.vehicle.Page
import com.odeeby.core.data.vehicle.PidRecord
import com.odeeby.core.data.vehicle.ProfileSummary
import com.odeeby.core.data.vehicle.RenaultEcu
import com.odeeby.core.data.vehicle.VagContainer
import com.odeeby.core.data.vehicle.VehicleCatalog
import com.odeeby.core.data.vehicle.VehicleModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/** Loads and edits the offline vehicle catalog on a worker thread. */
class DatabaseViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as OdeebyApp
    private val catalog: VehicleCatalog = app.vehicleCatalog
    private val _ui = MutableStateFlow(DatabaseUiState())
    val ui: StateFlow<DatabaseUiState> = _ui.asStateFlow()

    init {
        refresh()
    }

    fun refresh() = load {
        _ui.value = _ui.value.copy(
            stats = catalog.stats(),
            identity = catalog.identity(),
            brands = catalog.brands(),
            dashboardProfileKey = app.dashboardStore.activeProfileKey(),
            dashboardPidSequences = app.dashboardStore.selectedSequences(),
        )
    }

    fun openTab(tab: DatabaseTab) {
        _ui.value = _ui.value.copy(tab = tab)
        when (tab) {
            DatabaseTab.CATALOG -> refresh()
            DatabaseTab.DTC -> refreshDtc()
            DatabaseTab.VAG -> refreshVag()
            DatabaseTab.RENAULT -> searchRenault("")
            DatabaseTab.EMBEDDED -> refreshEmbedded()
            DatabaseTab.BACKUP -> refreshIdentity()
        }
    }

    private fun refreshIdentity() = load {
        _ui.value = _ui.value.copy(identity = catalog.identity())
    }

    // ------------------------------------------------------------- catalog ---

    fun filterBrands(query: String) = load {
        _ui.value = _ui.value.copy(brands = catalog.brands(query))
    }

    fun filterModels(query: String) = load {
        val brand = _ui.value.selection.brand ?: return@load
        _ui.value = _ui.value.copy(models = catalog.models(brand.id, query))
    }

    fun filterPids(query: String) = load {
        val profile = _ui.value.selection.profile ?: return@load
        val page = catalog.pidPage(profile.shard, profile.docKey, query)
        _ui.value = _ui.value.copy(pids = page.items, pidsNextKey = page.nextKey, pidQuery = query)
    }

    fun nextPids() = load {
        val profile = _ui.value.selection.profile ?: return@load
        val after = _ui.value.pidsNextKey?.toIntOrNull() ?: return@load
        val page = catalog.pidPage(profile.shard, profile.docKey, _ui.value.pidQuery, afterSeq = after)
        _ui.value = _ui.value.copy(pids = _ui.value.pids + page.items, pidsNextKey = page.nextKey)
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
        val page = catalog.pidPage(profile.shard, profile.docKey)
        _ui.value = _ui.value.copy(
            selection = selection.copy(profile = profile),
            pids = page.items,
            pidsNextKey = page.nextKey,
            pidQuery = "",
            dashboardPidSequences = if (app.dashboardStore.activeProfileKey() == profile.key) {
                app.dashboardStore.selectedSequences()
            } else {
                emptySet()
            },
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

    fun deleteBrand(brand: Brand) = edit {
        catalog.deleteBrand(brand.id)
        _ui.value = _ui.value.copy(selection = CatalogSelection())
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

    fun deleteModel(model: VehicleModel) = edit {
        catalog.deleteModel(model.id)
        val brand = _ui.value.selection.brand
        _ui.value = _ui.value.copy(
            selection = CatalogSelection(brand = brand),
            models = brand?.let { catalog.models(it.id) }.orEmpty(),
            stats = catalog.stats(),
        )
    }

    fun addProfile(alias: String) = edit {
        val model = _ui.value.selection.model ?: return@edit
        catalog.createProfile(model.id, alias)
        _ui.value = _ui.value.copy(profiles = catalog.profilesForModel(model.id), stats = catalog.stats())
    }

    fun deleteProfile(profile: ProfileSummary) = edit {
        catalog.deleteProfile(profile.shard, profile.docKey)
        val model = _ui.value.selection.model
        _ui.value = _ui.value.copy(
            selection = _ui.value.selection.copy(profile = null),
            profiles = model?.let { catalog.profilesForModel(it.id) }.orEmpty(),
            stats = catalog.stats(),
        )
    }

    /** Makes this the diagnostic profile without selecting any live PIDs yet. */
    fun activateProfile(profile: ProfileSummary) = edit {
        app.dashboardStore.activate(profile)
        _ui.value = _ui.value.copy(
            dashboardProfileKey = profile.key,
            dashboardPidSequences = emptySet(),
            maintenanceMessage = "${profile.title} is active for diagnostics. Choose PIDs to watch.",
        )
    }

    /** Adds or removes one PID from the bounded custom live dashboard. */
    fun toggleDashboardPid(record: PidRecord) = edit {
        val profile = _ui.value.selection.profile ?: return@edit
        val selected = app.dashboardStore.toggle(profile, record.seq)
        _ui.value = _ui.value.copy(
            dashboardProfileKey = profile.key,
            dashboardPidSequences = selected,
            maintenanceMessage = "${selected.size} live PIDs selected for ${profile.title}.",
        )
    }

    fun linkProfile(profile: ProfileSummary, targetModel: String, alias: String) = edit {
        val modelId = requireNotNull(targetModel.trim().toLongOrNull()) { "Enter a numeric target model ID." }
        catalog.linkProfileToModel(modelId, profile.shard, profile.docKey, alias)
        refreshSelectedProfile(profile.shard, profile.docKey)
        _ui.value = _ui.value.copy(maintenanceMessage = "Linked ${profile.title} to model $modelId.")
    }

    fun unlinkProfile(profile: ProfileSummary) = edit {
        val model = _ui.value.selection.model ?: return@edit
        catalog.unlinkProfileFromModel(model.id, profile.shard, profile.docKey)
        val surviving = catalog.profile(profile.shard, profile.docKey)
        val page = surviving?.let { catalog.pidPage(it.shard, it.docKey, _ui.value.pidQuery) }
        _ui.value = _ui.value.copy(
            selection = _ui.value.selection.copy(profile = surviving),
            profiles = catalog.profilesForModel(model.id),
            pids = page?.items.orEmpty(),
            pidsNextKey = page?.nextKey,
            stats = catalog.stats(),
            maintenanceMessage = if (surviving == null) "The unlinked profile had no other model and was removed." else "Model unlinked.",
        )
    }

    fun addProfileAlias(alias: String) = edit {
        val profile = _ui.value.selection.profile ?: return@edit
        catalog.addAlias(profile.shard, profile.docKey, alias)
        refreshSelectedProfile(profile.shard, profile.docKey)
    }

    fun removeProfileAlias(alias: String) = edit {
        val profile = _ui.value.selection.profile ?: return@edit
        catalog.removeAlias(profile.shard, profile.docKey, alias)
        refreshSelectedProfile(profile.shard, profile.docKey)
    }

    private fun refreshSelectedProfile(shard: Int, docKey: String) {
        val profile = catalog.profile(shard, docKey) ?: return
        val model = _ui.value.selection.model
        _ui.value = _ui.value.copy(
            selection = _ui.value.selection.copy(profile = profile),
            profiles = model?.let { catalog.profilesForModel(it.id) }.orEmpty(),
        )
    }

    fun savePid(existing: PidRecord?, form: PidForm) = edit {
        val profile = _ui.value.selection.profile ?: return@edit
        val record = form.toRecord(profile, existing?.seq ?: -1)
        catalog.savePid(record)
        reloadPids(profile)
        _ui.value = _ui.value.copy(stats = catalog.stats())
    }

    fun deletePid(record: PidRecord) = edit {
        val profile = _ui.value.selection.profile ?: return@edit
        catalog.deletePid(record)
        reloadPids(profile)
        _ui.value = _ui.value.copy(stats = catalog.stats())
    }

    /** Refreshes the PID page in place, keeping an active search applied. */
    private fun reloadPids(profile: ProfileSummary) {
        val page = catalog.pidPage(profile.shard, profile.docKey, _ui.value.pidQuery)
        _ui.value = _ui.value.copy(pids = page.items, pidsNextKey = page.nextKey)
    }

    // ----------------------------------------------------------------- DTC ---

    private fun refreshDtc() = load {
        _ui.value = _ui.value.copy(
            dtcSources = catalog.dtcs.sources(),
            dtcLanguages = catalog.dtcs.languages(),
            dtcDescriptions = currentDescriptionPage(),
            dtcTranslations = currentTranslationPage(),
        )
    }

    fun searchDtc(query: String) = load {
        _ui.value = _ui.value.copy(
            dtcQuery = query,
            dtcDescriptions = currentDescriptionPage(query = query),
            dtcTranslations = currentTranslationPage(query = query),
        )
    }

    fun filterDtcSource(source: String?) = load {
        _ui.value = _ui.value.copy(
            dtcSource = source,
            dtcDescriptions = currentDescriptionPage(source = source),
            dtcTranslations = currentTranslationPage(source = source),
        )
    }

    fun filterDtcLanguage(language: String?) = load {
        _ui.value = _ui.value.copy(
            dtcLanguage = language,
            dtcTranslations = currentTranslationPage(language = language),
        )
    }

    fun nextDtcDescriptions() = load {
        val current = _ui.value.dtcDescriptions
        val after = current.nextKey ?: return@load
        val next = currentDescriptionPage(afterKey = after)
        _ui.value = _ui.value.copy(dtcDescriptions = current.append(next))
    }

    fun nextDtcTranslations() = load {
        val current = _ui.value.dtcTranslations
        val after = current.nextKey ?: return@load
        val next = currentTranslationPage(afterKey = after)
        _ui.value = _ui.value.copy(dtcTranslations = current.append(next))
    }

    private fun currentDescriptionPage(
        query: String = _ui.value.dtcQuery,
        source: String? = _ui.value.dtcSource,
        afterKey: String? = null,
    ) = catalog.dtcs.searchDescriptions(query, source, afterKey = afterKey)

    private fun currentTranslationPage(
        query: String = _ui.value.dtcQuery,
        source: String? = _ui.value.dtcSource,
        language: String? = _ui.value.dtcLanguage,
        afterKey: String? = null,
    ) = catalog.dtcs.translations(query, source, language, afterKey = afterKey)

    fun addDescription(source: String, code: String, description: String) = edit {
        catalog.dtcs.addDescription(source, code, description, createSource = true)
        reloadDtcData()
    }

    fun updateDescription(record: DtcRecord, description: String) = edit {
        catalog.dtcs.updateDescription(record, description)
        reloadDtcData()
    }

    fun deleteDescription(record: DtcRecord) = edit {
        catalog.dtcs.deleteDescription(record)
        reloadDtcData()
    }

    fun addTranslation(source: String, language: String, code: String, description: String) = edit {
        catalog.dtcs.addTranslation(source, language, code, description)
        reloadDtcData()
    }

    fun updateTranslation(record: DtcTranslation, code: String, description: String) = edit {
        catalog.dtcs.updateTranslation(record, code, description)
        reloadDtcData()
    }

    fun deleteTranslation(record: DtcTranslation) = edit {
        catalog.dtcs.deleteTranslation(record)
        reloadDtcData()
    }

    private fun reloadDtcData() {
        _ui.value = _ui.value.copy(
            stats = catalog.stats(),
            dtcSources = catalog.dtcs.sources(),
            dtcLanguages = catalog.dtcs.languages(),
            dtcDescriptions = currentDescriptionPage(),
            dtcTranslations = currentTranslationPage(),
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

    // ----------------------------------------------------------------- VAG ---

    private fun refreshVag() = load {
        _ui.value = _ui.value.copy(
            vagContainers = catalog.vag.containers(_ui.value.vagContainerQuery),
            vagStrings = catalog.vag.strings(_ui.value.vagStringQuery),
            vagModelCodes = catalog.vag.modelCodes(_ui.value.vagModelQuery),
        )
    }

    fun searchVagContainers(query: String) = load {
        _ui.value = _ui.value.copy(
            vagContainerQuery = query,
            vagContainers = catalog.vag.containers(query),
        )
    }

    fun nextVagContainers() = load {
        val current = _ui.value.vagContainers
        val after = current.nextKey ?: return@load
        val next = catalog.vag.containers(_ui.value.vagContainerQuery, afterKey = after)
        _ui.value = _ui.value.copy(vagContainers = current.append(next))
    }

    fun selectVagContainer(container: VagContainer) = load {
        _ui.value = _ui.value.copy(
            vagContainer = container,
            vagItemQuery = "",
            vagItems = catalog.vag.items(container.id),
            vagFRows = catalog.vag.fRows(container.id),
            vagGRows = catalog.vag.gRows(container.id),
        )
    }

    fun clearVagContainer() {
        _ui.value = _ui.value.copy(vagContainer = null)
    }

    fun searchVagItems(query: String) = load {
        val container = _ui.value.vagContainer ?: return@load
        _ui.value = _ui.value.copy(
            vagItemQuery = query,
            vagItems = catalog.vag.items(container.id, query),
        )
    }

    fun nextVagItems() = load {
        val container = _ui.value.vagContainer ?: return@load
        val current = _ui.value.vagItems
        val after = current.nextKey?.toIntOrNull() ?: return@load
        val next = catalog.vag.items(container.id, _ui.value.vagItemQuery, afterSeq = after)
        _ui.value = _ui.value.copy(vagItems = current.append(next))
    }

    fun nextVagFRows() = load {
        val container = _ui.value.vagContainer ?: return@load
        val current = _ui.value.vagFRows
        val after = current.nextKey?.toIntOrNull() ?: return@load
        val next = catalog.vag.fRows(container.id, afterSeq = after)
        _ui.value = _ui.value.copy(vagFRows = current.append(next))
    }

    fun nextVagGRows() = load {
        val container = _ui.value.vagContainer ?: return@load
        val current = _ui.value.vagGRows
        val after = current.nextKey?.toIntOrNull() ?: return@load
        val next = catalog.vag.gRows(container.id, afterSeq = after)
        _ui.value = _ui.value.copy(vagGRows = current.append(next))
    }

    fun searchVagStrings(query: String) = load {
        _ui.value = _ui.value.copy(
            vagStringQuery = query,
            vagStrings = catalog.vag.strings(query),
        )
    }

    fun nextVagStrings() = load {
        val current = _ui.value.vagStrings
        val after = current.nextKey ?: return@load
        val next = catalog.vag.strings(_ui.value.vagStringQuery, afterKey = after)
        _ui.value = _ui.value.copy(vagStrings = current.append(next))
    }

    fun searchVagModels(query: String) = load {
        _ui.value = _ui.value.copy(
            vagModelQuery = query,
            vagModelCodes = catalog.vag.modelCodes(query),
        )
    }

    fun nextVagModels() = load {
        val current = _ui.value.vagModelCodes
        val after = current.nextKey?.toLongOrNull() ?: return@load
        val next = catalog.vag.modelCodes(_ui.value.vagModelQuery, afterId = after)
        _ui.value = _ui.value.copy(vagModelCodes = current.append(next))
    }

    // -------------------------------------------------------------- Renault ---

    fun searchRenault(query: String) = load {
        _ui.value = _ui.value.copy(
            renaultQuery = query,
            renaultEcus = catalog.reference.renaultEcus(query),
        )
    }

    fun nextRenault() = load {
        val current = _ui.value.renaultEcus
        val after = current.nextKey ?: return@load
        val next = catalog.reference.renaultEcus(_ui.value.renaultQuery, afterKey = after)
        _ui.value = _ui.value.copy(renaultEcus = current.append(next))
    }

    fun selectRenault(ecu: RenaultEcu) = load {
        _ui.value = _ui.value.copy(
            renaultEcu = ecu,
            renaultIdents = catalog.reference.renaultIdents(ecu),
        )
    }

    fun clearRenault() {
        _ui.value = _ui.value.copy(renaultEcu = null, renaultIdents = emptyList())
    }

    // ------------------------------------------------------------- embedded ---

    private fun refreshEmbedded() = load {
        _ui.value = _ui.value.copy(
            embeddedDatabases = catalog.reference.embeddedDatabases(_ui.value.embeddedQuery),
            embeddedEntries = currentEmbeddedPage(),
        )
    }

    fun searchEmbeddedDatabases(query: String) = load {
        _ui.value = _ui.value.copy(
            embeddedQuery = query,
            embeddedDatabases = catalog.reference.embeddedDatabases(query),
        )
    }

    fun selectEmbedded(database: EmbeddedDatabase) = load {
        _ui.value = _ui.value.copy(
            embeddedDatabase = database,
            embeddedEntryQuery = "",
            embeddedEntries = catalog.reference.embeddedEntries(database.name),
        )
    }

    fun clearEmbeddedDatabase() {
        _ui.value = _ui.value.copy(embeddedDatabase = null)
    }

    fun searchEmbeddedEntries(query: String) = load {
        _ui.value = _ui.value.copy(
            embeddedEntryQuery = query,
            embeddedEntries = currentEmbeddedPage(query = query),
        )
    }

    fun nextEmbeddedEntries() = load {
        val current = _ui.value.embeddedEntries
        val after = current.nextKey ?: return@load
        val next = currentEmbeddedPage(afterKey = after)
        _ui.value = _ui.value.copy(embeddedEntries = current.append(next))
    }

    private fun currentEmbeddedPage(
        query: String = _ui.value.embeddedEntryQuery,
        afterKey: String? = null,
    ) = catalog.reference.embeddedEntries(_ui.value.embeddedDatabase?.name, query, afterKey = afterKey)

    // ----------------------------------------------------------- maintenance ---

    fun exportDatabase(destination: Uri) = edit {
        val snapshot = File(app.cacheDir, "vehicle-catalog-export.db")
        try {
            catalog.exportTo(snapshot)
            val output = checkNotNull(app.contentResolver.openOutputStream(destination, "wt")) {
                "The destination could not be opened."
            }
            output.use { stream -> snapshot.inputStream().use { input -> input.copyTo(stream) } }
            _ui.value = _ui.value.copy(maintenanceMessage = "Exported a verified catalog backup.")
        } finally {
            snapshot.delete()
        }
    }

    fun importDatabase(source: Uri) = edit {
        val imported = File(app.cacheDir, "vehicle-catalog-import.db")
        try {
            val input = checkNotNull(app.contentResolver.openInputStream(source)) {
                "The backup could not be opened."
            }
            input.use { stream -> imported.outputStream().use { output -> stream.copyTo(output) } }
            val result = catalog.importFrom(imported)
            _ui.value = _ui.value.copy(
                stats = catalog.stats(),
                identity = catalog.identity(),
                brands = catalog.brands(),
                maintenanceMessage = result.message,
            )
        } finally {
            imported.delete()
        }
    }

    fun resetDatabase() = edit {
        val result = catalog.resetToBundled()
        _ui.value = _ui.value.copy(
            stats = catalog.stats(),
            identity = catalog.identity(),
            brands = catalog.brands(),
            selection = CatalogSelection(),
            maintenanceMessage = result.message,
        )
    }

    fun mergeDatabase() = edit {
        val result = catalog.mergeBundledAsset()
        _ui.value = _ui.value.copy(
            stats = catalog.stats(),
            identity = catalog.identity(),
            brands = catalog.brands(),
            maintenanceMessage = result.message,
        )
    }

    // -------------------------------------------------------------- helpers ---

    fun clearMessage() {
        _ui.value = _ui.value.copy(message = null, maintenanceMessage = null)
    }

    private fun refreshBlocking() {
        _ui.value = _ui.value.copy(
            stats = catalog.stats(),
            identity = catalog.identity(),
            brands = catalog.brands(),
            dashboardProfileKey = app.dashboardStore.activeProfileKey(),
            dashboardPidSequences = app.dashboardStore.selectedSequences(),
        )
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
        _ui.value = _ui.value.copy(loading = true)
        try {
            block()
            _ui.value = _ui.value.copy(loading = false, message = null)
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

private fun <T> Page<T>.append(next: Page<T>): Page<T> = Page(
    items = items + next.items,
    nextKey = next.nextKey,
)
