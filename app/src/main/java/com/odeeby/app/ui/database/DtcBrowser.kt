package com.odeeby.app.ui.database

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.odeeby.core.data.vehicle.DtcRecord
import com.odeeby.core.data.vehicle.DtcTranslation

/**
 * The DTC browser: search by code or wording, filter by source and language,
 * and edit the descriptions the app ships with.
 *
 * Editing is always explicit. A delete asks for confirmation first, and the
 * dialog names the row it is about to remove.
 */
@Composable
fun DtcBrowser(viewModel: BrowserViewModel) {
    val state by viewModel.dtc.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<DtcRecord?>(null) }
    var deleting by remember { mutableStateOf<DtcRecord?>(null) }
    var addingDescription by remember { mutableStateOf(false) }
    var addingTranslation by remember { mutableStateOf<DtcRecord?>(null) }
    var editingTranslation by remember { mutableStateOf<DtcTranslation?>(null) }
    var deletingTranslation by remember { mutableStateOf<DtcTranslation?>(null) }

    DtcFilters(state = state, viewModel = viewModel, onAdd = { addingDescription = true })
    DtcList(
        state = state,
        viewModel = viewModel,
        actions = DtcRowActions(
            onEdit = { editing = it },
            onTranslate = { addingTranslation = it },
            onDelete = { deleting = it },
            onEditTranslation = { editingTranslation = it },
            onDeleteTranslation = { deletingTranslation = it },
        ),
    )
    DtcDialogs(
        state = state,
        viewModel = viewModel,
        targets = DtcDialogTargets(
            editing = editing,
            deleting = deleting,
            addingDescription = addingDescription,
            addingTranslation = addingTranslation,
            editingTranslation = editingTranslation,
            deletingTranslation = deletingTranslation,
        ),
        close = DtcClosers(
            onCloseEdit = { editing = null },
            onCloseDelete = { deleting = null },
            onCloseAdd = { addingDescription = false },
            onCloseTranslate = { addingTranslation = null },
            onCloseEditTranslation = { editingTranslation = null },
            onCloseDeleteTranslation = { deletingTranslation = null },
        ),
    )
}

/** What a row in the description or translation list can ask for. */
private data class DtcRowActions(
    val onEdit: (DtcRecord) -> Unit,
    val onTranslate: (DtcRecord) -> Unit,
    val onDelete: (DtcRecord) -> Unit,
    val onEditTranslation: (DtcTranslation) -> Unit,
    val onDeleteTranslation: (DtcTranslation) -> Unit,
)

/** Which row, if any, each dialog is currently opened on. */
private data class DtcDialogTargets(
    val editing: DtcRecord?,
    val deleting: DtcRecord?,
    val addingDescription: Boolean,
    val addingTranslation: DtcRecord?,
    val editingTranslation: DtcTranslation?,
    val deletingTranslation: DtcTranslation?,
)

/** Closes whichever dialog is open. */
private data class DtcClosers(
    val onCloseEdit: () -> Unit,
    val onCloseDelete: () -> Unit,
    val onCloseAdd: () -> Unit,
    val onCloseTranslate: () -> Unit,
    val onCloseEditTranslation: () -> Unit,
    val onCloseDeleteTranslation: () -> Unit,
)

/** The source and language filters plus the "add" action. */
@Composable
private fun DtcFilters(state: DtcUiState, viewModel: BrowserViewModel, onAdd: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        FilterChipRow(
            label = "Source",
            options = state.sources.map { it.id },
            selected = state.source,
            text = { id -> state.sources.firstOrNull { it.id == id }?.let { "${it.id} (${it.count})" } ?: id },
            onSelect = viewModel::filterDtcSource,
        )
        FilterChipRow(
            label = "Description language",
            options = state.languages.map { it.lang },
            selected = state.language,
            text = { lang -> state.languages.firstOrNull { it.lang == lang }?.let { "$lang (${it.count})" } ?: lang },
            onSelect = viewModel::filterDtcLanguage,
        )
        Row {
            TextButton(onClick = onAdd) { Text("Add description") }
        }
    }
}

/** The description and translation rows, each with its own actions. */
@Composable
private fun DtcList(state: DtcUiState, viewModel: BrowserViewModel, actions: DtcRowActions) {
    BrowserFrame(
        header = BrowserHeader(
            title = "Descriptions (${state.results.total})",
            onBack = null,
            query = state.query,
            onQueryChange = viewModel::searchDtc,
            queryLabel = "Code or wording",
            loading = state.loading,
            problem = state.problem,
        ),
        page = state.results,
        onLoadMore = viewModel::loadMoreDtc,
        emptyText = "No description matches. Type a code to narrow the list, or add one.",
    ) {
        items(state.results.items, key = { it.key }) { record ->
            ReferenceCard(
                title = "${record.code} · ${record.source}",
                subtitle = record.description,
                monospace = record.key,
            ) {
                TextButton(onClick = { actions.onEdit(record) }) { Text("Edit") }
                TextButton(onClick = { actions.onTranslate(record) }) { Text("Translate") }
                TextButton(onClick = { actions.onDelete(record) }) { Text("Delete") }
            }
        }
        item { Text("Translations (${state.translations.total})", style = MaterialTheme.typography.titleSmall) }
        items(state.translations.items, key = { it.key }) { translation ->
            ReferenceCard(
                title = "${translation.code} · ${translation.lang} · ${translation.source}",
                subtitle = translation.description,
                monospace = translation.key,
            ) {
                TextButton(onClick = { actions.onEditTranslation(translation) }) { Text("Edit") }
                TextButton(onClick = { actions.onDeleteTranslation(translation) }) { Text("Delete") }
            }
        }
        if (state.translations.hasMore) {
            item {
                TextButton(onClick = viewModel::loadMoreTranslations) {
                    Text("Load more translations (${state.translations.items.size} of " +
                        "${state.translations.total})")
                }
            }
        }
    }
}

/**
 * Every dialog the DTC browser can open.
 *
 * Kept in one composable so the screen itself stays a short declaration of what
 * it shows; a delete always goes through [ConfirmDelete], which names the row.
 */
@Composable
private fun DtcDialogs(
    state: DtcUiState,
    viewModel: BrowserViewModel,
    targets: DtcDialogTargets,
    close: DtcClosers,
) {
    if (targets.addingDescription) {
        DtcEditorDialog(
            title = "Add a description",
            source = state.source ?: state.sources.firstOrNull()?.id.orEmpty(),
            code = state.query.trim(),
            description = "",
            onDismiss = close.onCloseAdd,
            onSave = { source, code, description ->
                viewModel.addDescription(source, code, description)
                close.onCloseAdd()
            },
        )
    }
    targets.editing?.let { record ->
        DtcEditorDialog(
            title = "Edit ${record.code}",
            source = record.source,
            code = record.code,
            description = record.description,
            onDismiss = close.onCloseEdit,
            onSave = { _, code, description ->
                viewModel.updateDescription(record, code, description)
                close.onCloseEdit()
            },
        )
    }
    targets.addingTranslation?.let { record ->
        TranslationEditorDialog(
            title = "Translate ${record.code}",
            source = record.source,
            code = record.code,
            language = state.language ?: "ru",
            description = "",
            onDismiss = close.onCloseTranslate,
            onSave = { source, language, code, description ->
                viewModel.addTranslation(source, language, code, description)
                close.onCloseTranslate()
            },
        )
    }
    targets.editingTranslation?.let { translation ->
        TranslationEditorDialog(
            title = "Edit ${translation.code} (${translation.lang})",
            source = translation.source,
            code = translation.code,
            language = translation.lang,
            description = translation.description,
            onDismiss = close.onCloseEditTranslation,
            onSave = { _, language, code, description ->
                viewModel.updateTranslation(translation, language, code, description)
                close.onCloseEditTranslation()
            },
        )
    }
    ConfirmDelete(
        target = targets.deleting?.let { "description ${it.code} from ${it.source}" },
        detail = targets.deleting?.description.orEmpty(),
        onDismiss = close.onCloseDelete,
        onConfirm = {
            targets.deleting?.let(viewModel::deleteDescription)
            close.onCloseDelete()
        },
    )
    ConfirmDelete(
        target = targets.deletingTranslation?.let { "translation ${it.code} (${it.lang}) from ${it.source}" },
        detail = targets.deletingTranslation?.description.orEmpty(),
        onDismiss = close.onCloseDeleteTranslation,
        onConfirm = {
            targets.deletingTranslation?.let(viewModel::deleteTranslation)
            close.onCloseDeleteTranslation()
        },
    )
}

@Composable
private fun DtcEditorDialog(
    title: String,
    source: String,
    code: String,
    description: String,
    onDismiss: () -> Unit,
    onSave: (String, String, String) -> Unit,
) {
    val fields = remember(source, code, description) {
        listOf(FormField("Source", source), FormField("Code", code), FormField("Description", description))
    }
    CatalogFormDialog(title, fields, onDismiss) { values -> onSave(values[0], values[1], values[2]) }
}

@Composable
private fun TranslationEditorDialog(
    title: String,
    source: String,
    code: String,
    language: String,
    description: String,
    onDismiss: () -> Unit,
    onSave: (String, String, String, String) -> Unit,
) {
    val fields = remember(source, code, language, description) {
        listOf(
            FormField("Source", source),
            FormField("Code", code),
            FormField("Language (two letters)", language),
            FormField("Translation", description),
        )
    }
    CatalogFormDialog(title, fields, onDismiss) { values -> onSave(values[0], values[1], values[2], values[3]) }
}

/** A typed confirmation that names what is about to be deleted. */
@Composable
fun ConfirmDelete(
    target: String?,
    detail: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    if (target == null) return
    CatalogFormDialog("Delete $target", listOf(FormField("Type DELETE", detail)), onDismiss) { values ->
        if (values[0].trim().equals("DELETE", ignoreCase = true)) onConfirm()
    }
}

/** A labelled key/value line, used by the detail panes. */
@Composable
fun DetailLine(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Text("$label: ", style = MaterialTheme.typography.labelSmall)
        Text(value, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
    }
}
