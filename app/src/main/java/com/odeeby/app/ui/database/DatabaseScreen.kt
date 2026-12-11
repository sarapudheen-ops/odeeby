package com.odeeby.app.ui.database

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.odeeby.app.OdeebyApp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory

/**
 * The offline vehicle database: the user's own catalog, the bundled reference
 * sets, and the backup/reset controls.
 *
 * One screen, six tabs. Each tab loads its first page when it is opened and
 * pages through the rest on demand; nothing here reads a whole table.
 */
@Composable
fun DatabaseScreen(
    viewModel: DatabaseViewModel = viewModel(),
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Built here so the factory can read the application context from composition.
    val browserViewModel: BrowserViewModel = viewModel(factory = browserFactory())
    val state by viewModel.ui.collectAsStateWithLifecycle()
    var tab by remember { mutableStateOf(DatabaseTab.CATALOG) }

    // Load a tab's first page the first time it is shown, and again whenever the
    // user comes back to it, so a write in another tab is reflected here.
    LaunchedEffect(tab) {
        when (tab) {
            DatabaseTab.CATALOG -> viewModel.refresh()
            DatabaseTab.DTC -> browserViewModel.openDtc()
            DatabaseTab.VAG -> browserViewModel.openVag()
            DatabaseTab.RENAULT -> browserViewModel.openRenault()
            DatabaseTab.EMBEDDED -> browserViewModel.openEmbedded()
            DatabaseTab.BACKUP -> viewModel.refreshIdentity()
        }
    }

    Column(modifier = modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("Back") }
            Text("Vehicle database", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            if (state.loading) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        }
        state.stats?.let {
            Text(
                "${it.brands} brands · ${it.models} models · ${it.profiles} profiles · ${it.pids} PIDs · " +
                    "${it.dtcCodes} DTCs · ${it.dtcTranslations} translations · ${it.vagContainers} containers · " +
                    "${it.vagItems} VAG items · ${it.renaultEcus} Renault ECUs · ${it.embeddedDatabases} packs",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
            DatabaseTab.entries.forEach { entry ->
                TextButton(onClick = { tab = entry }) { Text(tabLabel(entry)) }
            }
        }
        state.message?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        Box(modifier = Modifier.weight(1f)) {
            when (tab) {
                DatabaseTab.CATALOG -> CatalogBrowser(state = state, viewModel = viewModel)
                DatabaseTab.DTC -> DtcBrowser(viewModel = browserViewModel)
                DatabaseTab.VAG -> VagBrowser(viewModel = browserViewModel)
                DatabaseTab.RENAULT -> RenaultBrowser(viewModel = browserViewModel)
                DatabaseTab.EMBEDDED -> EmbeddedBrowser(viewModel = browserViewModel)
                DatabaseTab.BACKUP -> BackupPanel(viewModel = viewModel)
            }
        }
    }
}

/**
 * Builds the read-only browser view model against the process-wide catalog.
 *
 * The catalog owns the single writable database handle, so the browsers must
 * share it rather than open their own connection.
 */
@Composable
private fun browserFactory(): ViewModelProvider.Factory {
    val application = LocalContext.current.applicationContext as OdeebyApp
    return viewModelFactory {
        initializer { BrowserViewModel { application.vehicleCatalog } }
    }
}

private fun tabLabel(tab: DatabaseTab): String = when (tab) {
    DatabaseTab.CATALOG -> "Catalog"
    DatabaseTab.DTC -> "DTCs"
    DatabaseTab.VAG -> "VAG"
    DatabaseTab.RENAULT -> "Renault"
    DatabaseTab.EMBEDDED -> "Embedded"
    DatabaseTab.BACKUP -> "Backup"
}
