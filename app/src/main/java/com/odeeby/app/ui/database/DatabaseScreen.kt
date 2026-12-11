package com.odeeby.app.ui.database

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

/** Complete offline vehicle catalog, reference databases, editing and maintenance. */
@Composable
fun DatabaseScreen(
    viewModel: DatabaseViewModel = viewModel(),
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    Column(modifier = modifier.fillMaxSize().padding(16.dp)) {
        DatabaseHeader(state = state, onBack = onBack, onOpenTab = viewModel::openTab)
        Box(modifier = Modifier.weight(1f)) {
            when (state.tab) {
                DatabaseTab.CATALOG -> CatalogBrowser(state = state, viewModel = viewModel)
                DatabaseTab.DTC -> DtcBrowser(state = state, viewModel = viewModel)
                DatabaseTab.VAG -> VagBrowser(state = state, viewModel = viewModel)
                DatabaseTab.RENAULT -> RenaultBrowser(state = state, viewModel = viewModel)
                DatabaseTab.EMBEDDED -> EmbeddedBrowser(state = state, viewModel = viewModel)
                DatabaseTab.BACKUP -> BackupPanel(state = state, viewModel = viewModel)
            }
        }
    }
}

/** The screen chrome: title, coverage summary, tab strip and status messages. */
@Composable
internal fun DatabaseHeader(
    state: DatabaseUiState,
    onBack: () -> Unit,
    onOpenTab: (DatabaseTab) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onBack) { Text("Back") }
        Text("Vehicle database", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        if (state.loading) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
    }
    state.stats?.let {
        Text(
            "${it.brands} brands · ${it.models} models · ${it.profiles} profiles · ${it.pids} PIDs",
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            "${it.dtcCodes} DTCs · ${it.dtcTranslations} translations · ${it.vagItems} VAG items",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        DatabaseTab.entries.forEach { tab ->
            TextButton(onClick = { onOpenTab(tab) }) {
                Text(if (state.tab == tab) "• ${tab.label()} •" else tab.label())
            }
        }
    }
    state.message?.let {
        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
    state.maintenanceMessage?.let {
        Text(it, style = MaterialTheme.typography.bodySmall)
    }
}

private fun DatabaseTab.label(): String = when (this) {
    DatabaseTab.CATALOG -> "Catalog"
    DatabaseTab.DTC -> "DTC"
    DatabaseTab.VAG -> "VAG"
    DatabaseTab.RENAULT -> "Renault"
    DatabaseTab.EMBEDDED -> "Embedded"
    DatabaseTab.BACKUP -> "Backup"
}
