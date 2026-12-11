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
            TextButton(onClick = { addingDescription = true }) { Text("Add description") }
        }
        BrowserFrame(
            title = "Descriptions (${state.results.total})",
            onBack = null,
            query = state.query,
            onQueryChange = viewModel::searchDtc,
            queryLabel = "Code or wording",
            loading = state.loading,
            problem = state.problem,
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
                    TextButton(onClick = { editing = record }) { Text("Edit") }
                    TextButton(onClick = { addingTranslation = record }) { Text("Translate") }
                    TextButton(onClick = { deleting = record }) { Text("Delete") }
                }
            }
            item { Text("Translations (${state.translations.total})", style = MaterialTheme.typography.titleSmall) }
            items(state.translations.items, key = { it.key }) { translation ->
                ReferenceCard(
                    title = "${translation.code} · ${translation.lang} · ${translation.source}",
                    subtitle = translation.description,
                    monospace = translation.key,
                ) {
                    TextButton(onClick = { editingTranslation = translation }) { Text("Edit") }
                    TextButton(onClick = { deletingTranslation = translation }) { Text("Delete") }
                }
            }
        }
    }

    addingDescription?.takeIf { it }?.let {
        DtcEditorDialog(
            title = "Add a description",
            source = state.source ?: state.sources.firstOrNull()?.id.orEmpty(),
            code = state.query.trim(),
            description = "",
            onDismiss = { addingDescription = false },
            onSave = { source, code, description ->
                viewModel.addDescription(source, code, description)
                addingDescription = false
            },
        )
    }
    editing?.let { record ->
        DtcEditorDialog(
            title = "Edit ${record.code}",
            source = record.source,
            code = record.code,
            description = record.description,
            onDismiss = { editing = null },
            onSave = { _, code, description ->
                viewModel.updateDescription(record, code, description)
                editing = null
            },
        )
    }
    addingTranslation?.let { record ->
        TranslationEditorDialog(
            title = "Translate ${record.code}",
            source = record.source,
            code = record.code,
            language = state.language ?: "ru",
            description = "",
            onDismiss = { addingTranslation = null },
            onSave = { source, language, code, description ->
                viewModel.addTranslation(source, language, code, description)
                addingTranslation = null
            },
        )
    }
    editingTranslation?.let { translation ->
        TranslationEditorDialog(
            title = "Edit ${translation.code} (${translation.lang})",
            source = translation.source,
            code = translation.code,
            language = translation.lang,
            description = translation.description,
            onDismiss = { editingTranslation = null },
            onSave = { _, language, code, description ->
                viewModel.updateTranslation(translation, language, code, description)
                editingTranslation = null
            },
        )
    }
    // A delete always goes through one confirmation, whichever row asked for it.
    ConfirmDelete(
        target = deleting?.let { "description ${it.code} from ${it.source}" },
        detail = deleting?.description.orEmpty(),
        onDismiss = { deleting = null },
        onConfirm = {
            val record = deleting
            if (record != null) viewModel.deleteDescription(record)
            deleting = null
        },
    )
    ConfirmDelete(
        target = deletingTranslation?.let { "translation ${it.code} (${it.lang}) from ${it.source}" },
        detail = deletingTranslation?.description.orEmpty(),
        onDismiss = { deletingTranslation = null },
        onConfirm = {
            val record = deletingTranslation
            if (record != null) viewModel.deleteTranslation(record)
            deletingTranslation = null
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
