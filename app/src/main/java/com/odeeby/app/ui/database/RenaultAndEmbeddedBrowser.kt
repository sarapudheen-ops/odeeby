package com.odeeby.app.ui.database

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.odeeby.core.data.vehicle.EmbeddedDatabase
import com.odeeby.core.data.vehicle.RenaultEcu

/** The Renault ECU browser: the list, and one ECU's headers and identifications. */
@Composable
fun RenaultBrowser(viewModel: BrowserViewModel) {
    val state by viewModel.renault.collectAsStateWithLifecycle()
    val ecu = state.openEcu
    if (ecu != null) {
        RenaultDetail(ecu = ecu, state = state, viewModel = viewModel)
        return
    }
    BrowserFrame(
        header = BrowserHeader(
            title = "Renault ECUs (${state.ecus.total})",
            onBack = null,
            query = state.query,
            onQueryChange = viewModel::searchRenault,
            queryLabel = "File name, header or identification text",
            loading = state.loading,
            problem = state.problem,
        ),
        page = state.ecus,
        onLoadMore = viewModel::loadMoreRenault,
        emptyText = "No ECU matches that search.",
    ) {
        items(state.ecus.items, key = { it.filename }) { item ->
            ReferenceCard(
                title = item.title,
                subtitle = "${item.identCount} identifications",
                monospace = "request ${item.requestHeader.orEmpty()} · response ${item.responseHeader.orEmpty()} " +
                    "· ATST ${item.atst.orEmpty()}",
                onClick = { viewModel.openRenaultEcu(item) },
            )
        }
    }
}

@Composable
private fun RenaultDetail(ecu: RenaultEcu, state: RenaultUiState, viewModel: BrowserViewModel) {
    BrowserFrame(
        header = BrowserHeader(
            title = ecu.title,
            onBack = viewModel::closeRenaultEcu,
            query = "",
            onQueryChange = {},
            queryLabel = "Search is on the ECU list",
            loading = state.loading,
            problem = state.problem,
        ),
        page = PagedList(items = state.idents, total = state.idents.size),
        onLoadMore = null,
        emptyText = "This ECU has no parsed identification entries.",
    ) {
        item {
            DetailLine("file", ecu.filename)
            DetailLine("request header", ecu.requestHeader)
            DetailLine("response header", ecu.responseHeader)
            DetailLine("ATST", ecu.atst)
            DetailLine("start", ecu.startCommand)
            DetailLine("reboot", ecu.rebootCommand)
        }
        items(state.idents, key = { "${it.requestHeader}/${it.version}/${it.diagVersion}" }) { ident ->
            ReferenceCard(
                title = ident.supplier ?: "Identification",
                subtitle = "version ${ident.version.orEmpty()} · software ${ident.software.orEmpty()}" +
                    " · diag ${ident.diagVersion ?: "?"}" + if (ident.isEmpty) " · empty" else "",
                monospace = ident.requestHeader,
            )
        }
        item { PrettyJson(ecu.rawJson) }
    }
}

/** The embedded BSON/JSON packs: the list, the paginated entries, and one entry. */
@Composable
fun EmbeddedBrowser(viewModel: BrowserViewModel) {
    val state by viewModel.embedded.collectAsStateWithLifecycle()
    val database = state.openDatabase
    if (database != null) {
        EmbeddedEntries(database = database, state = state, viewModel = viewModel)
        return
    }
    BrowserFrame(
        header = BrowserHeader(
            title = "Embedded databases (${state.databases.size})",
            onBack = null,
            query = state.query,
            onQueryChange = viewModel::searchEmbedded,
            queryLabel = "Database name or kind",
            loading = state.loading,
            problem = state.problem,
        ),
        page = PagedList(items = state.databases, total = state.databases.size),
        onLoadMore = null,
        emptyText = "No embedded database matches that search.",
    ) {
        items(state.databases, key = { it.key }) { item ->
            ReferenceCard(
                title = item.name,
                subtitle = "${item.kind} · ${item.entryCount} entries",
                monospace = "source ${item.sourceSize} bytes",
                onClick = { viewModel.openEmbeddedDatabase(item) },
            )
        }
    }
}

@Composable
private fun EmbeddedEntries(database: EmbeddedDatabase, state: EmbeddedUiState, viewModel: BrowserViewModel) {
    val entry = state.openEntry
    if (entry != null) {
        BrowserFrame(
            header = BrowserHeader(
                title = entry.displayName,
                onBack = viewModel::closeEmbeddedEntry,
                query = "",
                onQueryChange = {},
                queryLabel = "Search is on the entry list",
                loading = state.loading,
                problem = state.problem,
            ),
            page = PagedList(items = listOf(entry), total = 1),
            onLoadMore = null,
            emptyText = "",
        ) {
            item {
                DetailLine("uid", entry.uid?.toString())
                DetailLine("name", entry.name)
                DetailLine("description", entry.description)
                DetailLine("group", entry.groupId?.toString())
                DetailLine("address", entry.address)
                DetailLine("request header", entry.requestHeader)
                DetailLine("response header", entry.responseHeader)
                PrettyJson(state.formattedJson)
            }
        }
        return
    }
    BrowserFrame(
        header = BrowserHeader(
            title = "${database.name} · ${state.entries.total} entries",
            onBack = viewModel::closeEmbeddedDatabase,
            query = state.entryQuery,
            onQueryChange = { viewModel.searchEntries(it, state.uid) },
            queryLabel = "Name, description or UID",
            loading = state.loading,
            problem = state.problem,
        ),
        page = state.entries,
        onLoadMore = viewModel::loadMoreEntries,
        emptyText = "This database has no entry with that text.",
    ) {
        items(state.entries.items, key = { it.key }) { item ->
            ReferenceCard(
                title = item.displayName,
                subtitle = item.description ?: "uid ${item.uid ?: "?"}",
                monospace = "address ${item.address.orEmpty()} · group ${item.groupId ?: "?"}",
                onClick = { viewModel.openEmbeddedEntry(item) },
            )
        }
    }
}

/** A long stored JSON blob, horizontally scrollable so nothing is reflowed away. */
@Composable
private fun PrettyJson(json: String) {
    Text(
        text = json,
        fontFamily = FontFamily.Monospace,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
    )
}
