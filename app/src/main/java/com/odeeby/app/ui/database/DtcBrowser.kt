package com.odeeby.app.ui.database

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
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
import com.odeeby.core.data.vehicle.DtcRecord
import com.odeeby.core.data.vehicle.DtcTranslation

private sealed interface DtcDialog {
    data object AddDescription : DtcDialog
    data class EditDescription(val record: DtcRecord) : DtcDialog
    data class DeleteDescription(val record: DtcRecord) : DtcDialog
    data object AddTranslation : DtcDialog
    data class EditTranslation(val record: DtcTranslation) : DtcDialog
    data class DeleteTranslation(val record: DtcTranslation) : DtcDialog
}

/** Paged DTC descriptions and translations with source/language filters and editing. */
@Composable
fun DtcBrowser(state: DatabaseUiState, viewModel: DatabaseViewModel) {
    var translations by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<DtcDialog?>(null) }
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { translations = false }) { Text("Descriptions") }
            TextButton(onClick = { translations = true }) { Text("Translations") }
            TextButton(onClick = {
                dialog = if (translations) DtcDialog.AddTranslation else DtcDialog.AddDescription
            }) { Text("Add") }
        }
        DatabaseSearchField(
            value = state.dtcQuery,
            label = "Code or description",
            onValueChange = viewModel::searchDtc,
        )
        SourceFilters(state, viewModel)
        if (translations) LanguageFilters(state, viewModel)
        if (translations) {
            TranslationList(state, viewModel, Modifier.weight(1f)) { dialog = it }
        } else {
            DescriptionList(state, viewModel, Modifier.weight(1f)) { dialog = it }
        }
    }
    DtcEditorDialogs(dialog, viewModel) { dialog = null }
}

@Composable
private fun SourceFilters(state: DatabaseUiState, viewModel: DatabaseViewModel) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        item {
            FilterChip(
                selected = state.dtcSource == null,
                onClick = { viewModel.filterDtcSource(null) },
                label = { Text("All sources") },
            )
        }
        items(state.dtcSources, key = { it.id }) { source ->
            FilterChip(
                selected = state.dtcSource == source.id,
                onClick = { viewModel.filterDtcSource(if (state.dtcSource == source.id) null else source.id) },
                label = { Text("${source.id} (${source.count})") },
            )
        }
    }
}

@Composable
private fun LanguageFilters(state: DatabaseUiState, viewModel: DatabaseViewModel) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        item {
            FilterChip(
                selected = state.dtcLanguage == null,
                onClick = { viewModel.filterDtcLanguage(null) },
                label = { Text("All languages") },
            )
        }
        items(state.dtcLanguages, key = { it.lang }) { language ->
            FilterChip(
                selected = state.dtcLanguage == language.lang,
                onClick = {
                    viewModel.filterDtcLanguage(if (state.dtcLanguage == language.lang) null else language.lang)
                },
                label = { Text("${language.lang} (${language.count})") },
            )
        }
    }
}

@Composable
private fun DescriptionList(
    state: DatabaseUiState,
    viewModel: DatabaseViewModel,
    modifier: Modifier = Modifier,
    onDialog: (DtcDialog) -> Unit,
) {
    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (state.dtcDescriptions.items.isEmpty()) {
            item { EmptyDatabaseRow("No descriptions match this filter.") }
        }
        items(state.dtcDescriptions.items, key = { it.key }) { record ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        "${record.source} · ${record.code}",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(record.description)
                    Row {
                        TextButton(onClick = { onDialog(DtcDialog.EditDescription(record)) }) { Text("Edit") }
                        TextButton(onClick = { onDialog(DtcDialog.DeleteDescription(record)) }) { Text("Delete") }
                    }
                }
            }
        }
        item { LoadMoreRow(state.dtcDescriptions.hasMore, viewModel::nextDtcDescriptions) }
    }
}

@Composable
private fun TranslationList(
    state: DatabaseUiState,
    viewModel: DatabaseViewModel,
    modifier: Modifier = Modifier,
    onDialog: (DtcDialog) -> Unit,
) {
    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (state.dtcTranslations.items.isEmpty()) {
            item { EmptyDatabaseRow("No translations match this filter.") }
        }
        items(state.dtcTranslations.items, key = { it.key }) { record ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        "${record.source} · ${record.lang} · ${record.code}",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(record.description)
                    Row {
                        TextButton(onClick = { onDialog(DtcDialog.EditTranslation(record)) }) { Text("Edit") }
                        TextButton(onClick = { onDialog(DtcDialog.DeleteTranslation(record)) }) { Text("Delete") }
                    }
                }
            }
        }
        item { LoadMoreRow(state.dtcTranslations.hasMore, viewModel::nextDtcTranslations) }
    }
}

@Composable
private fun DtcEditorDialogs(
    dialog: DtcDialog?,
    viewModel: DatabaseViewModel,
    dismiss: () -> Unit,
) {
    when (dialog) {
        null -> Unit
        DtcDialog.AddDescription -> CatalogFormDialog(
            "Add DTC description",
            listOf(FormField("Source", "CUSTOM"), FormField("Code"), FormField("Description")),
            dismiss,
        ) {
            viewModel.addDescription(it[0], it[1], it[2])
            dismiss()
        }
        is DtcDialog.EditDescription -> CatalogFormDialog(
            "Edit ${dialog.record.code}",
            listOf(FormField("Description", dialog.record.description)),
            dismiss,
        ) {
            viewModel.updateDescription(dialog.record, it[0])
            dismiss()
        }
        is DtcDialog.DeleteDescription -> DeleteDtcDialog(dismiss) {
            viewModel.deleteDescription(dialog.record)
            dismiss()
        }
        DtcDialog.AddTranslation -> CatalogFormDialog(
            "Add DTC translation",
            listOf(
                FormField("Source", "CUSTOM"),
                FormField("Language (two letters)"),
                FormField("Code"),
                FormField("Description"),
            ),
            dismiss,
        ) {
            viewModel.addTranslation(it[0], it[1], it[2], it[3])
            dismiss()
        }
        is DtcDialog.EditTranslation -> CatalogFormDialog(
            "Edit translation",
            listOf(FormField("Code", dialog.record.code), FormField("Description", dialog.record.description)),
            dismiss,
        ) {
            viewModel.updateTranslation(dialog.record, it[0], it[1])
            dismiss()
        }
        is DtcDialog.DeleteTranslation -> DeleteDtcDialog(dismiss) {
            viewModel.deleteTranslation(dialog.record)
            dismiss()
        }
    }
}

@Composable
private fun DeleteDtcDialog(dismiss: () -> Unit, confirm: () -> Unit) {
    CatalogFormDialog("Type DELETE to remove this record", listOf(FormField("Confirmation")), dismiss) {
        if (it[0] == "DELETE") confirm() else dismiss()
    }
}
