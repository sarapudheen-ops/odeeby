package com.odeeby.app.ui.database

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Backup, import, reset and bundled-asset upgrade actions. */
@Composable
fun BackupPanel(state: DatabaseUiState, viewModel: DatabaseViewModel) {
    var confirmReset by remember { mutableStateOf(false) }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri -> uri?.let(viewModel::exportDatabase) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::importDatabase)
    }
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Text("Catalog storage", style = MaterialTheme.typography.titleMedium)
        state.identity?.let { identity ->
            DetailLine("Writable database size", "${identity.fileSizeBytes / (1024 * 1024)} MB")
            DetailLine("Schema version", identity.schemaVersion.toString())
            DetailLine("Bundled asset version", identity.bundledAssetVersion.toString())
            DetailLine("Installed asset version", identity.installedAssetVersion.toString())
            DetailLine("Custom profile records present", identity.userEdited.toString())
        }
        Text(
            "The APK asset is never modified. Exports include your edits; imports are validated before the current " +
                "database is replaced, and the previous file is retained as a recovery backup.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        Row {
            TextButton(
                onClick = { exportLauncher.launch("odeeby-vehicle-catalog.db") },
                enabled = !state.loading,
            ) { Text("Export backup") }
            TextButton(
                onClick = { importLauncher.launch(arrayOf("application/octet-stream", "application/x-sqlite3", "*/*")) },
                enabled = !state.loading,
            ) { Text("Import backup") }
        }
        Row {
            TextButton(onClick = viewModel::mergeDatabase, enabled = !state.loading) {
                Text("Merge bundled update")
            }
            TextButton(onClick = { confirmReset = true }, enabled = !state.loading) { Text("Reset") }
        }
        Text(
            "Merge keeps user records while applying newer bundled rows. Reset discards every edit and is only " +
                "available after typing DELETE.",
            style = MaterialTheme.typography.bodySmall,
        )
        state.maintenanceMessage?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp))
        }
    }
    if (confirmReset) {
        CatalogFormDialog(
            "Type DELETE to reset the entire catalog",
            listOf(FormField("Confirmation")),
            { confirmReset = false },
        ) {
            if (it[0] == "DELETE") viewModel.resetDatabase()
            confirmReset = false
        }
    }
}
