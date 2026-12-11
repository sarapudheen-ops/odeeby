package com.odeeby.app.ui.database

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Backup, import and reset.
 *
 * Exports and imports go through the Storage Access Framework, which is why the
 * app declares no storage permission: the user picks the file, the system hands
 * back a URI, and only that one file is read or written.
 */
@Composable
fun BackupPanel(viewModel: DatabaseViewModel) {
    val state by viewModel.backup.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var confirmingReset by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.sqlite3"),
    ) { uri -> uri?.let { viewModel.exportTo(context, it) } }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> uri?.let { viewModel.importFrom(context, it) } }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text("Installed catalog", style = MaterialTheme.typography.titleSmall)
                    state.identity?.let { identity ->
                        DetailLine("schema version", identity.schemaVersion.toString())
                        DetailLine("bundled asset version", identity.bundledAssetVersion.toString())
                        DetailLine("installed asset version", identity.installedAssetVersion.toString())
                        DetailLine("file size", "${identity.fileSizeBytes} bytes")
                        DetailLine("user records present", if (identity.userEdited) "yes" else "no")
                    }
                    DetailLine("last install", state.installStatus)
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { exportLauncher.launch("odeeby-catalog-backup.db") }) { Text("Export") }
                TextButton(onClick = { importLauncher.launch(arrayOf("*/*")) }) { Text("Import") }
                TextButton(onClick = viewModel::mergeBundledAsset) { Text("Merge bundled data") }
                TextButton(onClick = { confirmingReset = true }) { Text("Reset to bundled") }
            }
        }
        state.lastResult?.let { result ->
            item {
                Text(result, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(4.dp))
            }
        }
        state.problem?.let { problem ->
            item {
                Text(
                    problem,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(4.dp),
                )
            }
        }
        item {
            Text(
                "An export is a verified SQLite snapshot. An import replaces the catalog only after " +
                    "the new file passes its integrity check, and the previous file is kept as a " +
                    "recovery copy. A reset restores the bundled rows and sets your edited copy aside.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }

    if (confirmingReset) {
        CatalogFormDialog(
            "Reset to bundled",
            listOf(FormField("Type RESET to discard your edits")),
            onDismiss = { confirmingReset = false },
        ) { values ->
            if (values[0].trim().equals("RESET", ignoreCase = true)) viewModel.resetToBundled()
            confirmingReset = false
        }
    }
}
