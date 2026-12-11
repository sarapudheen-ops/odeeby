package com.odeeby.app.ui.database

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import com.odeeby.core.data.vehicle.ReferenceRepository

/** Renault ECU list and identification details. */
@Composable
fun RenaultBrowser(state: DatabaseUiState, viewModel: DatabaseViewModel) {
    val selected = state.renaultEcu
    Column {
        if (selected == null) {
            DatabaseSearchField(
                value = state.renaultQuery,
                label = "Filename, header or supplier",
                onValueChange = viewModel::searchRenault,
            )
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.renaultEcus.items.isEmpty()) {
                    item { EmptyDatabaseRow("No Renault ECUs match.") }
                }
                items(state.renaultEcus.items, key = { it.filename }) { ecu ->
                    Card(modifier = Modifier.fillMaxWidth().clickable { viewModel.selectRenault(ecu) }) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(ecu.title, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Request ${ecu.requestHeader ?: "?"} · response ${ecu.responseHeader ?: "?"} · " +
                                    "${ecu.identCount} identifications",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
                item { LoadMoreRow(state.renaultEcus.hasMore, viewModel::nextRenault) }
            }
        } else {
            Row {
                TextButton(onClick = viewModel::clearRenault) { Text("Back") }
                Text(selected.title, style = MaterialTheme.typography.titleMedium)
            }
            Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                DetailLine("Request header", selected.requestHeader)
                DetailLine("Response header", selected.responseHeader)
                DetailLine("ATST", selected.atst)
                DetailLine("Start command", selected.startCommand)
                DetailLine("Reboot command", selected.rebootCommand)
                Text("Identifications", style = MaterialTheme.typography.titleMedium)
                if (state.renaultIdents.isEmpty()) {
                    EmptyDatabaseRow("No readable identification records.")
                }
                state.renaultIdents.forEach { ident ->
                    Card(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            DetailLine("Supplier", ident.supplier)
                            DetailLine("Diagnostic version", ident.diagVersion?.toString())
                            DetailLine("Version", ident.version)
                            DetailLine("Software", ident.software)
                            DetailLine("Request header", ident.requestHeader)
                        }
                    }
                }
                Text("Raw ECU JSON", style = MaterialTheme.typography.titleMedium)
                Text(
                    ReferenceRepository.pretty(selected.rawJson),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}

/** Embedded BSON/JSON/DTC packs and their paged entries. */
@Composable
fun EmbeddedBrowser(state: DatabaseUiState, viewModel: DatabaseViewModel) {
    var expandedEntry by remember { mutableStateOf<String?>(null) }
    val selected = state.embeddedDatabase
    Column {
        if (selected == null) {
            DatabaseSearchField(
                value = state.embeddedQuery,
                label = "Database name or kind",
                onValueChange = viewModel::searchEmbeddedDatabases,
            )
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.embeddedDatabases.isEmpty()) {
                    item { EmptyDatabaseRow("No embedded databases match.") }
                }
                items(state.embeddedDatabases, key = { it.name }) { database ->
                    Card(modifier = Modifier.fillMaxWidth().clickable { viewModel.selectEmbedded(database) }) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(database.name, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "${database.kind} · ${database.entryCount} entries · ${database.sourceSize} source bytes",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        } else {
            Row {
                TextButton(onClick = viewModel::clearEmbeddedDatabase) { Text("Back") }
                Text(selected.name, style = MaterialTheme.typography.titleMedium)
            }
            Text(
                "${selected.kind} · ${selected.entryCount} entries · ${selected.sourceSize} source bytes",
                style = MaterialTheme.typography.bodySmall,
            )
            DatabaseSearchField(
                value = state.embeddedEntryQuery,
                label = "UID, name or description",
                onValueChange = viewModel::searchEmbeddedEntries,
            )
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.embeddedEntries.items.isEmpty()) {
                    item { EmptyDatabaseRow("No entries match.") }
                }
                items(state.embeddedEntries.items, key = { it.key }) { entry ->
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable {
                            expandedEntry = if (expandedEntry == entry.key) null else entry.key
                        },
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(entry.displayName, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "UID ${entry.uid ?: "?"} · entry ${entry.seq} · address ${entry.address ?: "?"}",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                            entry.description?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            if (expandedEntry == entry.key) {
                                DetailLine("Group", entry.groupId?.toString())
                                DetailLine("Request header", entry.requestHeader)
                                DetailLine("Response header", entry.responseHeader)
                                Text(
                                    ReferenceRepository.pretty(entry.rawJson),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                    }
                }
                item { LoadMoreRow(state.embeddedEntries.hasMore, viewModel::nextEmbeddedEntries) }
            }
        }
    }
}
