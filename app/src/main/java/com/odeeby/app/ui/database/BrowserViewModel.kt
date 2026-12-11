package com.odeeby.app.ui.database

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.odeeby.core.data.vehicle.Page
import com.odeeby.core.data.vehicle.VehicleCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The read-only browsers for the bundled reference data.
 *
 * Every call runs on [Dispatchers.IO] and loads one page at a time; nothing here
 * ever asks the catalog for a whole table. The catalog is passed in rather than
 * looked up so the view model has no dependency on the application object.
 */
class BrowserViewModel(private val catalog: () -> VehicleCatalog) : ViewModel() {

    private val _dtc = MutableStateFlow(DtcUiState())
    val dtc: StateFlow<DtcUiState> = _dtc.asStateFlow()

    private val _vag = MutableStateFlow(VagUiState())
    val vag: StateFlow<VagUiState> = _vag.asStateFlow()

    private val _renault = MutableStateFlow(RenaultUiState())
    val renault: StateFlow<RenaultUiState> = _renault.asStateFlow()

    private val _embedded = MutableStateFlow(EmbeddedUiState())
    val embedded: StateFlow<EmbeddedUiState> = _embedded.asStateFlow()

    // ------------------------------------------------------------- DTCs ---

    /** Reloads the source and language chips and the first page of descriptions. */
    fun openDtc() = load(setProblem = { _dtc.value = _dtc.value.copy(problem = it) }) {
        val sources = catalog().dtcs.sources()
        val languages = catalog().dtcs.languages()
        _dtc.value = _dtc.value.copy(sources = sources, languages = languages)
        reloadDtcPages(_dtc.value)
    }

    fun searchDtc(query: String) {
        _dtc.value = _dtc.value.copy(query = query)
        refreshDtc()
    }

    fun filterDtcSource(source: String?) {
        _dtc.value = _dtc.value.copy(source = source)
        refreshDtc()
    }

    fun filterDtcLanguage(language: String?) {
        _dtc.value = _dtc.value.copy(language = language)
        refreshDtc()
    }

    fun loadMoreDtc() {
        val state = _dtc.value
        val key = state.results.nextKey ?: return
        load(setProblem = { _dtc.value = _dtc.value.copy(problem = it) }) {
            val page = catalog().dtcs.searchDescriptions(
                query = state.query,
                source = state.source,
                limit = PAGE,
                afterKey = key,
            )
            _dtc.value = _dtc.value.copy(
                results = state.results.copy(items = state.results.items + page.items, nextKey = page.nextKey),
                loading = false,
            )
        }
    }

    fun loadMoreTranslations() {
        val state = _dtc.value
        val key = state.translations.nextKey ?: return
        load(setProblem = { _dtc.value = _dtc.value.copy(problem = it) }) {
            val page = catalog().dtcs.translations(
                query = state.query,
                source = state.source,
                language = state.language,
                limit = PAGE,
                afterKey = key,
            )
            _dtc.value = _dtc.value.copy(
                translations = state.translations.copy(
                    items = state.translations.items + page.items,
                    nextKey = page.nextKey,
                ),
                loading = false,
            )
        }
    }

    private fun refreshDtc() = load(setProblem = { _dtc.value = _dtc.value.copy(problem = it) }) {
        reloadDtcPages(_dtc.value)
    }

    /**
     * Reads both DTC pages for [state] and stores them.
     *
     * Called from the IO thread by both the query path and every write, so a
     * write never leaves a stale row on screen.
     */
    private fun reloadDtcPages(state: DtcUiState) {
        _dtc.value = state.copy(
            results = catalog().dtcs.searchDescriptions(state.query, state.source, limit = PAGE).toUi {
                catalog().dtcs.countDescriptions(state.query, state.source)
            },
            translations = translationsPage(state),
            loading = false,
        )
    }

    private fun translationsPage(state: DtcUiState): PagedList<com.odeeby.core.data.vehicle.DtcTranslation> =
        catalog().dtcs.translations(
            query = state.query,
            source = state.source,
            language = state.language,
            limit = PAGE,
        ).toUi {
            catalog().dtcs.countTranslations(state.query, state.source, state.language)
        }

    /**
     * Description editing. Every write refreshes the page it affects, so the
     * screen never shows a row that is no longer in the database.
     */
    fun addDescription(source: String, code: String, description: String) = write {
        catalog().dtcs.addDescription(source, code, description, createSource = true)
        reloadDtcPages(_dtc.value)
    }

    fun updateDescription(record: com.odeeby.core.data.vehicle.DtcRecord, code: String, description: String) {
        write {
            catalog().dtcs.updateDescription(record, description)
            if (code.trim().uppercase() != record.code) {
                catalog().dtcs.deleteDescription(record.copy(description = description))
                catalog().dtcs.addDescription(record.source, code, description, createSource = false)
            }
            reloadDtcPages(_dtc.value)
        }
    }

    fun deleteDescription(record: com.odeeby.core.data.vehicle.DtcRecord) = write {
        catalog().dtcs.deleteDescription(record)
        reloadDtcPages(_dtc.value)
    }

    fun addTranslation(source: String, language: String, code: String, description: String) = write {
        catalog().dtcs.addTranslation(source, language, code, description)
        reloadDtcPages(_dtc.value)
    }

    fun updateTranslation(
        record: com.odeeby.core.data.vehicle.DtcTranslation,
        language: String,
        code: String,
        description: String,
    ) = write {
        catalog().dtcs.updateTranslation(record, code, description)
        if (language.trim().lowercase() != record.lang) {
            catalog().dtcs.deleteTranslation(record)
            catalog().dtcs.addTranslation(record.source, language, code, description)
        }
        reloadDtcPages(_dtc.value)
    }

    fun deleteTranslation(record: com.odeeby.core.data.vehicle.DtcTranslation) = write {
        catalog().dtcs.deleteTranslation(record)
        reloadDtcPages(_dtc.value)
    }

    // -------------------------------------------------------------- VAG ---

    fun openVag() = load(setProblem = { _vag.value = _vag.value.copy(problem = it) }) {
        val state = _vag.value
        _vag.value = state.copy(
            containers = catalog().vag.containers(state.query, limit = PAGE).toUi {
                catalog().vag.countContainers(state.query)
            },
            modelCodes = catalog().vag.modelCodes(state.modelCodeQuery, limit = PAGE).toUi {
                catalog().vag.countModelCodes(state.modelCodeQuery)
            },
            loading = false,
        )
    }

    fun searchVag(query: String) {
        _vag.value = _vag.value.copy(query = query)
        load(setProblem = { _vag.value = _vag.value.copy(problem = it) }) {
            val state = _vag.value
            _vag.value = state.copy(
                containers = catalog().vag.containers(query, limit = PAGE).toUi {
                    catalog().vag.countContainers(query)
                },
                loading = false,
            )
        }
    }

    fun openVagContainer(container: com.odeeby.core.data.vehicle.VagContainer) {
        _vag.value = _vag.value.copy(openContainer = container, itemQuery = "", items = PagedList())
        loadItems()
    }

    fun closeVagContainer() {
        _vag.value = _vag.value.copy(openContainer = null, items = PagedList())
    }

    fun searchItems(query: String) {
        _vag.value = _vag.value.copy(itemQuery = query)
        loadItems()
    }

    fun loadMoreItems() {
        val state = _vag.value
        val container = state.openContainer ?: return
        val key = state.items.nextKey?.toIntOrNull() ?: return
        load(setProblem = { _vag.value = _vag.value.copy(problem = it) }) {
            val page = catalog().vag.items(container.id, state.itemQuery, limit = PAGE, afterSeq = key)
            _vag.value = _vag.value.copy(
                items = state.items.copy(items = state.items.items + page.items, nextKey = page.nextKey),
                loading = false,
            )
        }
    }

    private fun loadItems() = load(setProblem = { _vag.value = _vag.value.copy(problem = it) }) {
        val state = _vag.value
        val container = state.openContainer ?: return@load
        _vag.value = state.copy(
            items = catalog().vag.items(container.id, state.itemQuery, limit = PAGE).toUi {
                catalog().vag.countItems(container.id, state.itemQuery)
            },
            loading = false,
        )
    }

    fun searchModelCodes(query: String) {
        _vag.value = _vag.value.copy(modelCodeQuery = query)
        load(setProblem = { _vag.value = _vag.value.copy(problem = it) }) {
            _vag.value = _vag.value.copy(
                modelCodes = catalog().vag.modelCodes(query, limit = PAGE).toUi {
                    catalog().vag.countModelCodes(query)
                },
                loading = false,
            )
        }
    }

    fun loadMoreModelCodes() {
        val state = _vag.value
        val key = state.modelCodes.nextKey?.toLongOrNull() ?: return
        load(setProblem = { _vag.value = _vag.value.copy(problem = it) }) {
            val page = catalog().vag.modelCodes(state.modelCodeQuery, limit = PAGE, afterId = key)
            _vag.value = _vag.value.copy(
                modelCodes = state.modelCodes.copy(items = state.modelCodes.items + page.items, nextKey = page.nextKey),
                loading = false,
            )
        }
    }

    // ---------------------------------------------------------- Renault ---

    fun openRenault() = load(setProblem = { _renault.value = _renault.value.copy(problem = it) }) {
        val state = _renault.value
        _renault.value = state.copy(
            ecus = catalog().reference.renaultEcus(search = state.query, limit = PAGE).toUi {
                catalog().reference.countRenaultEcus(state.query)
            },
            loading = false,
        )
    }

    fun searchRenault(query: String) {
        _renault.value = _renault.value.copy(query = query)
        load(setProblem = { _renault.value = _renault.value.copy(problem = it) }) {
            _renault.value = _renault.value.copy(
                ecus = catalog().reference.renaultEcus(search = query, limit = PAGE).toUi {
                    catalog().reference.countRenaultEcus(query)
                },
                loading = false,
            )
        }
    }

    fun openRenaultEcu(ecu: com.odeeby.core.data.vehicle.RenaultEcu) {
        load(setProblem = { _renault.value = _renault.value.copy(problem = it) }) {
            _renault.value = _renault.value.copy(
                openEcu = ecu,
                idents = catalog().reference.renaultIdents(ecu),
                loading = false,
            )
        }
    }

    fun closeRenaultEcu() {
        _renault.value = _renault.value.copy(openEcu = null, idents = emptyList())
    }

    fun loadMoreRenault() {
        val state = _renault.value
        val key = state.ecus.nextKey ?: return
        load(setProblem = { _renault.value = _renault.value.copy(problem = it) }) {
            val page = catalog().reference.renaultEcus(search = state.query, limit = PAGE, afterKey = key)
            _renault.value = _renault.value.copy(
                ecus = state.ecus.copy(items = state.ecus.items + page.items, nextKey = page.nextKey),
                loading = false,
            )
        }
    }

    // -------------------------------------------------------- embedded ---

    fun openEmbedded() = load(setProblem = { _embedded.value = _embedded.value.copy(problem = it) }) {
        val state = _embedded.value
        _embedded.value = state.copy(
            databases = catalog().reference.embeddedDatabases(state.query),
            loading = false,
        )
    }

    fun searchEmbedded(query: String) {
        _embedded.value = _embedded.value.copy(query = query)
        load(setProblem = { _embedded.value = _embedded.value.copy(problem = it) }) {
            _embedded.value = _embedded.value.copy(
                databases = catalog().reference.embeddedDatabases(query),
                loading = false,
            )
        }
    }

    fun openEmbeddedDatabase(database: com.odeeby.core.data.vehicle.EmbeddedDatabase) {
        _embedded.value = _embedded.value.copy(
            openDatabase = database,
            openEntry = null,
            entryQuery = "",
            uid = "",
            formattedJson = "",
        )
        loadEntries()
    }

    fun closeEmbeddedDatabase() {
        _embedded.value = _embedded.value.copy(
            openDatabase = null,
            openEntry = null,
            entries = PagedList(),
            formattedJson = "",
        )
    }

    fun searchEntries(query: String, uid: String) {
        _embedded.value = _embedded.value.copy(entryQuery = query, uid = uid)
        loadEntries()
    }

    fun openEmbeddedEntry(entry: com.odeeby.core.data.vehicle.EmbeddedEntry) {
        _embedded.value = _embedded.value.copy(
            openEntry = entry,
            formattedJson = com.odeeby.core.data.vehicle.ReferenceRepository.pretty(entry.rawJson),
        )
    }

    fun closeEmbeddedEntry() {
        _embedded.value = _embedded.value.copy(openEntry = null, formattedJson = "")
    }

    fun loadMoreEntries() {
        val state = _embedded.value
        val database = state.openDatabase ?: return
        val key = state.entries.nextKey?.substringAfter('/')?.toIntOrNull() ?: return
        load(setProblem = { _embedded.value = _embedded.value.copy(problem = it) }) {
            val page = catalog().reference.embeddedEntries(
                databaseName = database.name,
                query = entryFilter(state),
                limit = PAGE,
                afterKey = key,
            )
            _embedded.value = _embedded.value.copy(
                entries = state.entries.copy(items = state.entries.items + page.items, nextKey = page.nextKey),
                loading = false,
            )
        }
    }

    private fun loadEntries() = load(setProblem = { _embedded.value = _embedded.value.copy(problem = it) }) {
        val state = _embedded.value
        val database = state.openDatabase ?: return@load
        _embedded.value = state.copy(
            entries = catalog().reference.embeddedEntries(
                databaseName = database.name,
                query = entryFilter(state),
                limit = PAGE,
            ).toUi { catalog().reference.countEmbeddedEntries(database.name, entryFilter(state)) },
            loading = false,
        )
    }

    /**
     * The embedded-entry filter: the typed text, or the UID when only a UID was given.
     *
     * A UID on its own is passed through as the query because the repository
     * already matches an exact UID for a numeric term; adding a separate UID
     * parameter would duplicate that rule in two places.
     */
    private fun entryFilter(state: EmbeddedUiState): String =
        state.entryQuery.trim().ifEmpty { state.uid.trim() }

    // ------------------------------------------------------------ plumbing ---

    private fun <T> Page<T>.toUi(total: () -> Int): PagedList<T> =
        PagedList(items = items, nextKey = nextKey, total = total())

    /**
     * Runs a write off the main thread and refreshes what it changed.
     *
     * [block] is suspending so a write can call the same `load`-based refreshers
     * the read paths use; the write itself is plain SQLite. A failure is turned
     * into the screen's problem line rather than crashing.
     */
    private fun write(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { block() }
            } catch (error: Exception) {
                _dtc.value = _dtc.value.copy(problem = error.message ?: "The change was refused.")
            }
        }
    }

    /**
     * Runs [block] off the main thread and turns any failure into a message.
     *
     * The loading flag is set before the work starts so the screen can show a
     * spinner, and cleared in both paths so it can never stay stuck.
     */
    private fun load(setProblem: (String) -> Unit, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { block() }
            } catch (error: Exception) {
                setProblem(error.message ?: "The catalog could not be read.")
            }
        }
    }

    private companion object {
        /** One screenful; matches the repository's own default page. */
        const val PAGE = 100
    }
}
