package com.odeeby.app.ui.database

import com.odeeby.core.data.vehicle.Brand
import com.odeeby.core.data.vehicle.DtcRecord
import com.odeeby.core.data.vehicle.PidRecord
import com.odeeby.core.data.vehicle.ProfileSummary
import com.odeeby.core.data.vehicle.VehicleModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The database screen's model: catalog reads and writes, strictly sequenced.
 *
 * Two rules together make it impossible for a result or an edit to land under
 * the wrong profile:
 *
 *  1. **Navigation is applied in call order, on the caller's (main) thread.**
 *     Choosing a profile writes the new selection and clears the old rows in one
 *     atomic state update, so the screen never shows profile A's PIDs under
 *     profile B. Each navigation step also takes a ticket.
 *
 *  2. **Every catalog operation runs under one mutex, off the main thread.**
 *     A query commits its rows only if its ticket is still current, so a slow
 *     read for A that finishes after B was chosen is discarded instead of
 *     painted onto B. A save captures the selected profile at the moment the
 *     user submits, so it cannot read a stale selection and write A's values
 *     into B's shard/doc key.
 *
 * All database work happens on [worker]; only finished state and [onSuccess]
 * callbacks are observed on the main thread, and [onSuccess] runs only after the
 * write returned normally — that is, after SQLite committed it.
 */
class CatalogEditing(
    private val catalog: CatalogStore,
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher,
) {
    private val operationMutex = Mutex()
    private val _ui = MutableStateFlow(DatabaseUiState())
    val ui: StateFlow<DatabaseUiState> = _ui.asStateFlow()

    /**
     * Incremented by every navigation step. Only touched on the main thread, so
     * no lock is needed: the user's taps are already ordered by the thread that
     * delivers them.
     */
    private var navigation = 0L

    fun refresh(): Job {
        val ticket = applyTickets()
        return query(ticket) {
            _ui.update { it.copy(stats = catalog.stats(), brands = catalog.brands("")) }
        }
    }

    fun filterBrands(query: String): Job {
        val ticket = applyTickets { it.copy(brandQuery = query) }
        return query(ticket) {
            val brands = catalog.brands(query)
            commitIfCurrent(ticket) { it.copy(brands = brands) }
        }
    }

    fun filterModels(query: String): Job {
        val ticket = applyTickets { it.copy(modelQuery = query) }
        return query(ticket) {
            val brand = _ui.value.selection.brand ?: return@query
            val models = catalog.models(brand.id, query)
            commitIfCurrent(ticket) { it.copy(models = models) }
        }
    }

    fun filterPids(query: String): Job {
        val ticket = applyTickets { it.copy(pidQuery = query) }
        return query(ticket) {
            val profile = _ui.value.selection.profile ?: return@query
            val pids = catalog.pids(profile.shard, profile.docKey, query)
            commitIfCurrent(ticket) { it.copy(pids = pids) }
        }
    }

    fun selectBrand(brand: Brand): Job {
        val ticket = applyTickets {
            it.copy(
                selection = CatalogSelection(brand = brand),
                modelQuery = "",
                pidQuery = "",
                models = emptyList(),
                profiles = emptyList(),
                pids = emptyList(),
            )
        }
        return query(ticket) {
            val models = catalog.models(brand.id, "")
            commitIfCurrent(ticket) { it.copy(models = models) }
        }
    }

    fun selectModel(model: VehicleModel): Job {
        val brand = _ui.value.selection.brand
        val ticket = applyTickets {
            it.copy(
                selection = CatalogSelection(brand = brand, model = model),
                pidQuery = "",
                profiles = emptyList(),
                pids = emptyList(),
            )
        }
        return query(ticket) {
            val profiles = catalog.profilesForModel(model.id)
            commitIfCurrent(ticket) { it.copy(profiles = profiles) }
        }
    }

    fun selectProfile(profile: ProfileSummary): Job {
        // The selection and the cleared rows land together: there is no frame
        // in which A's PIDs are shown under B's heading.
        val ticket = applyTickets { it.copy(selection = it.selection.copy(profile = profile), pids = emptyList()) }
        return query(ticket) {
            val pids = catalog.pids(profile.shard, profile.docKey)
            commitIfCurrent(ticket) { it.copy(pids = pids) }
        }
    }

    fun backToBrands(): Job {
        val ticket = applyTickets {
            it.copy(selection = CatalogSelection(), models = emptyList(), profiles = emptyList(), pids = emptyList())
        }
        // Navigation only: nothing to fetch. Still a query, so the back step is
        // ordered against any read or write that is already running.
        return query(ticket) { }
    }

    fun backToModels(): Job {
        val ticket = applyTickets {
            it.copy(
                selection = it.selection.copy(model = null, profile = null),
                profiles = emptyList(),
                pids = emptyList(),
            )
        }
        // Navigation only: nothing to fetch. Still a query, so the back step is
        // ordered against any read or write that is already running.
        return query(ticket) { }
    }

    fun backToProfiles(): Job {
        val ticket = applyTickets { it.copy(selection = it.selection.copy(profile = null), pids = emptyList()) }
        // Navigation only: nothing to fetch. Still a query, so the back step is
        // ordered against any read or write that is already running.
        return query(ticket) { }
    }

    fun addBrand(name: String, onSuccess: () -> Unit = {}): Job = edit(onSuccess) {
        catalog.addBrand(name)
        _ui.update { it.copy(stats = catalog.stats(), brands = catalog.brands(it.brandQuery)) }
    }

    fun renameBrand(brand: Brand, name: String, onSuccess: () -> Unit = {}): Job = edit(onSuccess) {
        catalog.renameBrand(brand.id, name)
        _ui.update { it.copy(stats = catalog.stats(), brands = catalog.brands(it.brandQuery)) }
    }

    fun addModel(name: String, onSuccess: () -> Unit = {}): Job {
        val brand = _ui.value.selection.brand
        return edit(onSuccess) {
            requireNotNull(brand) { "Choose a brand first." }
            catalog.addModel(brand.id, name)
            _ui.update { it.copy(models = catalog.models(brand.id, it.modelQuery), stats = catalog.stats()) }
        }
    }

    fun renameModel(model: VehicleModel, name: String, onSuccess: () -> Unit = {}): Job = edit(onSuccess) {
        catalog.renameModel(model.id, name)
        _ui.update { state ->
            val brand = state.selection.brand
            if (brand == null) state else state.copy(models = catalog.models(brand.id, state.modelQuery))
        }
    }

    fun addProfile(alias: String, onSuccess: () -> Unit = {}): Job {
        val model = _ui.value.selection.model
        return edit(onSuccess) {
            requireNotNull(model) { "Choose a model first." }
            catalog.addProfile(model.id, alias)
            _ui.update { it.copy(profiles = catalog.profilesForModel(model.id), stats = catalog.stats()) }
        }
    }

    /**
     * Saves the PID form under the profile selected when the user submitted it.
     *
     * The profile is captured synchronously at call time, so a navigation that
     * happens while the save is queued cannot redirect the write into another
     * profile's shard/doc key. Blank numeric boxes keep the record's stored
     * values; text that will not parse is rejected here, before SQLite sees it,
     * so the dialog can stay open with what the user typed.
     */
    fun savePid(existing: PidRecord?, form: PidForm, onSuccess: () -> Unit = {}): Job {
        val profile = _ui.value.selection.profile
        val ticket = navigation
        return edit(onSuccess) {
            requireNotNull(profile) { "Choose a profile first." }
            val record = form.toRecord(profile, existing?.seq ?: -1, existing?.details)
            catalog.savePid(record)
            val pids = catalog.pids(profile.shard, profile.docKey, _ui.value.pidQuery)
            _ui.update { it.copy(stats = catalog.stats()) }
            commitIfCurrent(ticket) { it.copy(pids = pids) }
        }
    }

    fun deletePid(record: PidRecord, onSuccess: () -> Unit = {}): Job {
        val profile = _ui.value.selection.profile
        val ticket = navigation
        return edit(onSuccess) {
            requireNotNull(profile) { "Choose a profile first." }
            catalog.deletePid(record)
            val pids = catalog.pids(profile.shard, profile.docKey, _ui.value.pidQuery)
            _ui.update { it.copy(stats = catalog.stats()) }
            commitIfCurrent(ticket) { it.copy(pids = pids) }
        }
    }

    fun deleteBrand(brand: Brand, onSuccess: () -> Unit = {}): Job = edit(onSuccess) {
        catalog.deleteBrand(brand.id)
        val brands = catalog.brands(_ui.value.brandQuery)
        val stats = catalog.stats()
        _ui.update { it.copy(brands = brands, stats = stats) }
    }

    fun deleteModel(model: VehicleModel, onSuccess: () -> Unit = {}): Job {
        val ticket = navigation
        return edit(onSuccess) {
            catalog.deleteModel(model.id)
            val models = catalog.models(model.brandId, _ui.value.modelQuery)
            val stats = catalog.stats()
            _ui.update { it.copy(stats = stats) }
            commitIfCurrent(ticket) { it.copy(models = models) }
        }
    }

    /** Takes [profile] off the selected model; other models that use it keep it. */
    fun removeProfile(profile: ProfileSummary, onSuccess: () -> Unit = {}): Job {
        val model = _ui.value.selection.model
        val ticket = navigation
        return edit(onSuccess) {
            requireNotNull(model) { "Choose a model first." }
            catalog.removeProfile(model.id, profile)
            val profiles = catalog.profilesForModel(model.id)
            val stats = catalog.stats()
            _ui.update { it.copy(stats = stats) }
            commitIfCurrent(ticket) { it.copy(profiles = profiles) }
        }
    }

    fun deleteDtc(record: DtcRecord, onSuccess: () -> Unit = {}): Job {
        val ticket = navigation
        return edit(onSuccess) {
            catalog.deleteDtc(record)
            val results = catalog.findDtc(record.code)
            val stats = catalog.stats()
            _ui.update { it.copy(stats = stats) }
            commitIfCurrent(ticket) { it.copy(dtcResults = results) }
        }
    }

    fun addDtc(source: String, code: String, description: String, onSuccess: () -> Unit = {}): Job = edit(onSuccess) {
        catalog.addDtc(source, code, description)
        val results = catalog.findDtc(code)
        _ui.update { it.copy(dtcResults = results, dtcQuery = code.trim().uppercase(), stats = catalog.stats()) }
    }

    fun findDtc(code: String): Job {
        val ticket = applyTickets { it.copy(dtcQuery = code.trim().uppercase(), dtcResults = emptyList()) }
        return query(ticket) {
            val results = catalog.findDtc(code)
            commitIfCurrent(ticket) { it.copy(dtcResults = results) }
        }
    }

    fun clearMessage(): Job = scope.launch {
        operationMutex.withLock { _ui.update { it.copy(message = null) } }
    }

    /** Applies a navigation step now and returns its ticket. Main thread only. */
    private fun applyTickets(transform: (DatabaseUiState) -> DatabaseUiState = { it }): Long {
        navigation += 1
        _ui.update(transform)
        return navigation
    }

    /** Commits [transform] only if no later navigation step has happened since [ticket]. */
    private fun commitIfCurrent(ticket: Long, transform: (DatabaseUiState) -> DatabaseUiState) {
        if (ticket == navigation) _ui.update(transform)
    }

    /** A read: fenced by the mutex, flagged as loading, off the main thread. */
    private fun query(ticket: Long, block: () -> Unit): Job = scope.launch {
        operationMutex.withLock {
            _ui.update { it.copy(loading = true) }
            withContext(worker) {
                try {
                    block()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    showError(error)
                }
            }
            if (ticket == navigation) _ui.update { it.copy(loading = false) }
        }
    }

    /**
     * A write: one critical section, off the main thread, and success reported
     * only after the block returned normally.
     *
     * The success callback is launched from inside the lock, so it cannot
     * overtake a later edit that would make the report untrue. On failure the
     * error is published and the callback is not called — the dialog keeps its
     * values and stays open.
     */
    private fun edit(onSuccess: () -> Unit, block: () -> Unit): Job = scope.launch {
        operationMutex.withLock {
            _ui.update { it.copy(saving = true) }
            val succeeded = try {
                withContext(worker) {
                    try {
                        block()
                        _ui.update { it.copy(message = null) }
                        true
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        showError(error)
                        false
                    }
                }
            } finally {
                _ui.update { it.copy(saving = false) }
            }
            if (succeeded) scope.launch { onSuccess() }
        }
    }

    private fun showError(error: Exception) {
        _ui.update {
            it.copy(loading = false, message = error.message ?: "The database operation failed.")
        }
    }
}
