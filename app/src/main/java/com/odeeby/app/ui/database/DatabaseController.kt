package com.odeeby.app.ui.database

import com.odeeby.core.data.vehicle.Brand
import com.odeeby.core.data.vehicle.CatalogStore
import com.odeeby.core.data.vehicle.ProfileSummary
import com.odeeby.core.data.vehicle.VehicleModel
import com.odeeby.core.data.vehicle.WorkshopBackup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream

/**
 * UI state and generations live on the UI thread. Only the store calls run
 * on IO. Blocking SQLite calls may outlive cancellation, so every result is
 * checked against the request that initiated it before publishing.
 */
class DatabaseController(
    private val store: CatalogStore,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val current = MutableStateFlow(DatabaseUiState())
    val ui = current.asStateFlow()
    private val page get() = current.value.page
    private var browsing: Job? = null
    private var finding: Job? = null
    private var pageRevision = 0L
    private var lookupRevision = 0L

    init {
        refresh()
    }

    fun refresh() = browse(page.selection, page.filters, refreshStats = true)

    fun filterBrands(query: String) = browse(page.selection, page.filters.copy(brands = query))
    fun filterModels(query: String) = browse(page.selection, page.filters.copy(models = query))
    fun filterPids(query: String) = browse(page.selection, page.filters.copy(pids = query))

    fun selectBrand(brand: Brand) {
        if (brand in page.brands) browse(CatalogSelection(brand), page.filters.copy(models = "", pids = ""))
    }

    fun selectModel(model: VehicleModel) {
        if (model in page.models) browse(page.selection.copy(model = model, profile = null), page.filters.copy(pids = ""))
    }

    fun selectProfile(profile: ProfileSummary) {
        if (profile in page.profiles) browse(page.selection.copy(profile = profile), page.filters.copy(pids = ""))
    }

    fun backToBrands() = browse(CatalogSelection(), page.filters)
    fun backToModels() = browse(page.selection.copy(model = null, profile = null), page.filters)
    fun backToProfiles() = browse(page.selection.copy(profile = null), page.filters)

    private fun browse(selection: CatalogSelection, filters: CatalogFilters, refreshStats: Boolean = false) {
        if (current.value.saving) return
        val request = ++pageRevision
        browsing?.cancel()
        val target = CatalogPage(selection, filters)
        val previousStats = current.value.stats
        current.value = current.value.copy(page = target.copy(loading = true), message = null)
        browsing = scope.launch {
            try {
                val (stats, loaded) = withContext(io) {
                    val stats = if (refreshStats || previousStats == null) store.stats() else previousStats
                    stats to loadPage(target)
                }
                if (request == pageRevision) current.value = current.value.copy(page = loaded, stats = stats)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                if (request == pageRevision) current.value = current.value.copy(page = target, message = failure(e))
            }
        }
    }

    private fun loadPage(target: CatalogPage): CatalogPage {
        val (brand, model, profile) = target.selection
        val filters = target.filters
        if (brand == null) return target.copy(brands = store.brands(filters.brands))
        if (model == null) return target.copy(models = store.models(brand.id, filters.models))
        val summaries = store.profilesForModel(model.id)
        if (profile == null) return target.copy(profiles = summaries)
        val latest = summaries.singleOrNull { it.shard == profile.shard && it.docKey == profile.docKey }
        checkNotNull(latest) { "Profile no longer available for this model." }
        return target.copy(
            selection = target.selection.copy(profile = latest),
            profiles = summaries,
            pids = store.pids(latest.shard, latest.docKey, filters.pids),
        )
    }

    fun draft(text: String) {
        current.value = current.value.copy(lookup = current.value.lookup.copy(draft = text.uppercase()))
    }

    fun findDtc(code: String) {
        val request = ++lookupRevision
        finding?.cancel()
        val submitted = code.trim().uppercase()
        val lookup = DtcLookup(draft = submitted, submitted = submitted.ifEmpty { null }, loading = submitted.isNotEmpty())
        current.value = current.value.copy(lookup = lookup)
        if (submitted.isEmpty()) return
        finding = scope.launch {
            try {
                val results = withContext(io) { store.findDtc(submitted) }
                if (request == lookupRevision) {
                    current.value = current.value.copy(lookup = current.value.lookup.copy(results = results, loading = false))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                if (request == lookupRevision) {
                    current.value = current.value.copy(lookup = current.value.lookup.copy(problem = failure(e), loading = false))
                }
            }
        }
    }

    fun open(editor: CatalogEditor) {
        val state = current.value
        if (state.editor != null || state.backup.busy || state.backup.pending != null) return
        current.value = if (editor.matches(page)) {
            current.value.copy(editor = editor, formValues = editor.fields.map { it.initial }, formError = null)
        } else {
            current.value.copy(message = STALE_TARGET)
        }
    }

    fun change(index: Int, text: String) {
        if (current.value.saving || index !in current.value.formValues.indices) return
        val values = current.value.formValues.toMutableList()
        values[index] = text
        current.value = current.value.copy(formValues = values, formError = null)
    }

    fun dismiss() {
        if (!current.value.saving) current.value = current.value.copy(editor = null, formValues = emptyList(), formError = null)
    }

    fun save(editor: CatalogEditor) {
        if (current.value.saving || current.value.editor !== editor) return
        if (!editor.matches(page)) {
            current.value = current.value.copy(formError = STALE_TARGET)
            return
        }
        // Set synchronously: no second tap, dismissal or navigation can start
        // another mutation before this one commits or rolls back.
        val values = current.value.formValues
        current.value = current.value.copy(saving = true, formError = null)
        scope.launch {
            val saved = try {
                withContext(io) { editor.save(store, values) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                current.value = current.value.copy(saving = false, formError = failure(e))
                return@launch
            }
            // A subsequent display refresh is a separate operation. Never
            // present a committed mutation as a failed save that should retry.
            current.value = current.value.copy(
                saving = false,
                editor = null,
                formValues = emptyList(),
                formError = null,
                stats = null,
                backup = BackupState(),
            )
            val profile = saved.profile
            if (profile == null) {
                refresh()
            } else {
                browse(page.selection.copy(profile = profile), page.filters.copy(pids = ""), refreshStats = true)
            }
            saved.code?.let(::findDtc)
        }
    }

    fun exportBackup(create: () -> OutputStream, readBack: () -> InputStream) {
        if ((current.value.stats?.trackedEdits ?: 0) <= 0) return
        transfer("Could not save and verify this file. Keep your previous backup and try a new local file.") {
            val backup = store.backup()
            create().use(backup::writeTo)
            readBack().use(backup::verify)
            BackupState(notice = "Backup saved and verified. Keep the file private.")
        }
    }

    fun reviewBackup(read: () -> InputStream) {
        if (current.value.stats?.trackedEdits != 0L) return
        transfer("Could not read a complete backup for this catalog. No edits were applied.") {
            BackupState(pending = read().use { WorkshopBackup.readFrom(it) })
        }
    }

    fun dismissBackup() {
        if (!current.value.backup.busy) current.value = current.value.copy(backup = BackupState())
    }

    fun pickerUnavailable() {
        if (current.value.backup.busy || current.value.backup.pending != null) return
        current.value = current.value.copy(backup = BackupState(problem = "No local document picker is available."))
    }

    fun restoreBackup(reviewed: WorkshopBackup) {
        if (current.value.backup.pending !== reviewed) return
        transfer("Restore failed. Check the file, local edits and available space. No backup edits were applied.", restoring = true) {
            store.restore(reviewed)
            BackupState(notice = "Workshop edits restored. Review the catalog and DTC lookup.")
        }
    }

    private fun transfer(problem: String, restoring: Boolean = false, operation: () -> BackupState) {
        val state = current.value
        if (state.editor != null || state.backup.busy) return
        if (!restoring && state.backup.pending != null) return
        current.value = state.copy(backup = BackupState(busy = true))
        scope.launch {
            val result = try {
                withContext(io) { operation() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // File providers and imported content are untrusted: do not display their messages.
                current.value = current.value.copy(backup = BackupState(problem = problem))
                return@launch
            }
            current.value = current.value.copy(backup = result)
            if (restoring) {
                // Both selections and descriptions can now point at obsolete records.
                finding?.cancel()
                lookupRevision++
                current.value = current.value.copy(lookup = DtcLookup(), stats = null)
                browse(CatalogSelection(), CatalogFilters(), refreshStats = true)
            }
        }
    }

    private fun failure(error: Exception): String = error.message ?: "The database operation failed."

    private companion object {
        const val STALE_TARGET = "The selection changed. Reopen the record before saving."
    }
}
