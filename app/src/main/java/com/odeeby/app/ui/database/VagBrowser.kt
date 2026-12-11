package com.odeeby.app.ui.database

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.odeeby.core.data.vehicle.VagItem
import com.odeeby.core.data.vehicle.VagModelCode
import org.json.JSONObject

/**
 * The VAG fault-catalogue browser: containers, the items inside one, the F and
 * G rows beside them, and the model-code table.
 *
 * Every string comes from `vag_strings` through the item's stored offsets; the
 * encoded reference is shown next to the resolved text rather than instead of
 * it, so a mechanic can tell which part of a row is data and which is looked up.
 */
@Composable
fun VagBrowser(viewModel: BrowserViewModel) {
    val state by viewModel.vag.collectAsStateWithLifecycle()
    val container = state.openContainer
    if (container != null) {
        VagContainerDetail(state = state, viewModel = viewModel)
        return
    }
    Column {
        BrowserFrame(
            header = BrowserHeader(
                title = "Micro containers (${state.containers.total})",
                onBack = null,
                query = state.query,
                onQueryChange = viewModel::searchVag,
                queryLabel = "Container id or English text",
                loading = state.loading,
                problem = state.problem,
            ),
            page = state.containers,
            onLoadMore = viewModel::openVag,
            emptyText = "No container matches that search.",
        ) {
            items(state.containers.items, key = { it.id }) { item ->
                ReferenceCard(
                    title = item.title,
                    subtitle = "${item.items} items · ${item.fRows} F rows · ${item.gRows} G rows",
                    monospace = "flag ${item.flag}",
                    onClick = { viewModel.openVagContainer(item) },
                )
            }
            item { Text("Model codes (${state.modelCodes.total})", style = MaterialTheme.typography.titleSmall) }
            items(state.modelCodes.items, key = { it.id }) { code ->
                ModelCodeCard(code)
            }
        }
    }
}

@Composable
private fun ModelCodeCard(code: VagModelCode) {
    ReferenceCard(
        title = code.name ?: "Model code ${code.id}",
        subtitle = "${code.startYear ?: "?"}..${code.endYear?.takeIf { it != 9999 } ?: "now"} · " +
            code.modelCodes.joinToString(", "),
        monospace = runCatching { JSONObject(code.rawJson).toString() }.getOrDefault(code.rawJson),
    )
}

/** One container's items, with the per-item string resolution spelled out. */
@Composable
private fun VagContainerDetail(state: VagUiState, viewModel: BrowserViewModel) {
    val container = state.openContainer ?: return
    BrowserFrame(
        header = BrowserHeader(
            title = "${container.title} · ${state.items.total} items",
            onBack = viewModel::closeVagContainer,
            query = state.itemQuery,
            onQueryChange = viewModel::searchItems,
            queryLabel = "English, Russian, German, short text or code",
            loading = state.loading,
            problem = state.problem,
        ),
        page = state.items,
        onLoadMore = viewModel::loadMoreItems,
        emptyText = "This container has no items with that text.",
    ) {
        items(state.items.items, key = { it.key }) { ItemCard(it) }
    }
}

@Composable
private fun ItemCard(item: VagItem) {
    Column(modifier = Modifier) {
        ReferenceCard(
            title = item.displayText,
            subtitle = item.code?.let { "code $it" } ?: "no code",
            monospace = "raw ${item.codeReferenceRaw} · offsets " +
                "${item.enLongOffset}/${item.ruOffset}/${item.deOffset}/${item.enShortOffset}/${item.codeOffset}",
        ) {
            DetailLine("en", item.enLong)
            DetailLine("ru", item.ru)
            DetailLine("de", item.de)
            DetailLine("short", item.enShort)
        }
    }
}
