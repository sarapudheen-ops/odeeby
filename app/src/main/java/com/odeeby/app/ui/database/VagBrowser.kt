package com.odeeby.app.ui.database

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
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
import com.odeeby.core.data.vehicle.Page
import com.odeeby.core.data.vehicle.VagItem

private enum class VagSection { CONTAINERS, STRINGS, MODEL_CODES }
private enum class VagContainerSection { ITEMS, F_ROWS, G_ROWS }

/** VAG containers, resolved item strings, F/G rows, string table and model codes. */
@Composable
fun VagBrowser(state: DatabaseUiState, viewModel: DatabaseViewModel) {
    var section by remember { mutableStateOf(VagSection.CONTAINERS) }
    var containerSection by remember { mutableStateOf(VagContainerSection.ITEMS) }
    var expandedItem by remember { mutableStateOf<String?>(null) }
    val container = state.vagContainer
    Column {
        if (container == null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { section = VagSection.CONTAINERS }) { Text("Containers") }
                TextButton(onClick = { section = VagSection.STRINGS }) { Text("Strings") }
                TextButton(onClick = { section = VagSection.MODEL_CODES }) { Text("Model codes") }
            }
            when (section) {
                VagSection.CONTAINERS -> VagContainerList(state, viewModel, Modifier.weight(1f))
                VagSection.STRINGS -> VagStringList(state, viewModel, Modifier.weight(1f))
                VagSection.MODEL_CODES -> VagModelList(state, viewModel, Modifier.weight(1f))
            }
        } else {
            Row {
                TextButton(onClick = viewModel::clearVagContainer) { Text("Back") }
                Text(container.title, style = MaterialTheme.typography.titleMedium)
            }
            Text(
                "${container.items} items · ${container.fRows} F rows · ${container.gRows} G rows",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { containerSection = VagContainerSection.ITEMS }) { Text("Items") }
                TextButton(onClick = { containerSection = VagContainerSection.F_ROWS }) { Text("F rows") }
                TextButton(onClick = { containerSection = VagContainerSection.G_ROWS }) { Text("G rows") }
            }
            when (containerSection) {
                VagContainerSection.ITEMS -> VagItemList(
                    state = state,
                    viewModel = viewModel,
                    expandedItem = expandedItem,
                    onExpand = { expandedItem = if (expandedItem == it) null else it },
                    modifier = Modifier.weight(1f),
                )
                VagContainerSection.F_ROWS -> VagTextRows(
                    page = state.vagFRows,
                    keyOf = { "f-${it.container}-${it.seq}" },
                    textOf = { "${it.text} · offset ${it.offset}" },
                    hasMore = state.vagFRows.hasMore,
                    onMore = viewModel::nextVagFRows,
                    modifier = Modifier.weight(1f),
                )
                VagContainerSection.G_ROWS -> VagTextRows(
                    page = state.vagGRows,
                    keyOf = { "g-${it.container}-${it.seq}" },
                    textOf = { "${it.text} · offset ${it.offset}" },
                    hasMore = state.vagGRows.hasMore,
                    onMore = viewModel::nextVagGRows,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun VagContainerList(
    state: DatabaseUiState,
    viewModel: DatabaseViewModel,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        DatabaseSearchField(
            value = state.vagContainerQuery,
            label = "Container ID or English item text",
            onValueChange = viewModel::searchVagContainers,
        )
        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.vagContainers.items.isEmpty()) {
                item { EmptyDatabaseRow("No VAG containers match.") }
            }
            items(state.vagContainers.items, key = { it.id }) { container ->
                Card(
                    modifier = Modifier.fillMaxWidth().clickable { viewModel.selectVagContainer(container) },
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(container.title, style = MaterialTheme.typography.titleSmall)
                        Text(
                            "${container.items} items · ${container.fRows} F · ${container.gRows} G · flag ${container.flag}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            item { LoadMoreRow(state.vagContainers.hasMore, viewModel::nextVagContainers) }
        }
    }
}

@Composable
private fun VagStringList(
    state: DatabaseUiState,
    viewModel: DatabaseViewModel,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        DatabaseSearchField(
            value = state.vagStringQuery,
            label = "Search every VAG string",
            onValueChange = viewModel::searchVagStrings,
        )
        VagTextRows(
            page = state.vagStrings,
            keyOf = { "string-${it.offset}" },
            textOf = { "${it.text} · offset ${it.offset} · seq ${it.seq}" },
            hasMore = state.vagStrings.hasMore,
            onMore = viewModel::nextVagStrings,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun VagModelList(
    state: DatabaseUiState,
    viewModel: DatabaseViewModel,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        DatabaseSearchField(
            value = state.vagModelQuery,
            label = "Model name or code",
            onValueChange = viewModel::searchVagModels,
        )
        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.vagModelCodes.items.isEmpty()) {
                item { EmptyDatabaseRow("No model codes match.") }
            }
            items(state.vagModelCodes.items, key = { it.id }) { model ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(model.name ?: "Model ${model.id}", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "${model.startYear ?: "?"}–${model.endYear ?: "?"} · " +
                                model.modelCodes.joinToString(", "),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            model.rawJson,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
            item { LoadMoreRow(state.vagModelCodes.hasMore, viewModel::nextVagModels) }
        }
    }
}

@Composable
private fun VagItemList(
    state: DatabaseUiState,
    viewModel: DatabaseViewModel,
    expandedItem: String?,
    onExpand: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        DatabaseSearchField(
            value = state.vagItemQuery,
            label = "Search all item languages and codes",
            onValueChange = viewModel::searchVagItems,
        )
        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.vagItems.items.isEmpty()) {
                item { EmptyDatabaseRow("No VAG items match.") }
            }
            items(state.vagItems.items, key = { it.key }) { item ->
                VagItemCard(item, expandedItem == item.key) { onExpand(item.key) }
            }
            item { LoadMoreRow(state.vagItems.hasMore, viewModel::nextVagItems) }
        }
    }
}

@Composable
private fun VagItemCard(item: VagItem, expanded: Boolean, onClick: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(item.displayText, style = MaterialTheme.typography.titleSmall)
            Text(
                "${item.code ?: "No code"} · item ${item.seq}",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
            if (expanded) {
                DetailLine("Raw code reference", item.codeReferenceRaw.toString())
                DetailLine("English", item.enLong)
                DetailLine("Russian", item.ru)
                DetailLine("German", item.de)
                DetailLine("Short English", item.enShort)
                DetailLine("Code", item.code)
                DetailLine(
                    "Offsets (EN/RU/DE/short/code)",
                    "${item.enLongOffset}/${item.ruOffset}/${item.deOffset}/${item.enShortOffset}/${item.codeOffset}",
                )
            }
        }
    }
}

@Composable
private fun <T> VagTextRows(
    page: Page<T>,
    keyOf: (T) -> String,
    textOf: (T) -> String,
    hasMore: Boolean,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (page.items.isEmpty()) {
            item { EmptyDatabaseRow("No rows match.") }
        }
        items(page.items, key = keyOf) { row ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(textOf(row), modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
            }
        }
        item { LoadMoreRow(hasMore, onMore) }
    }
}
