package com.odeeby.app.ui.database

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

private enum class DatabaseTab { CATALOG, DTC }

/** Offline catalog browser/editor and trouble-code lookup. */
@Composable
fun DatabaseScreen(
    viewModel: DatabaseViewModel = viewModel(),
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    var tab by remember { mutableStateOf(DatabaseTab.CATALOG) }
    Column(modifier = modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("Back") }
            Text("Vehicle database", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            if (state.loading) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        }
        state.stats?.let {
            Text(
                "${it.brands} brands · ${it.models} models · ${it.pids} PIDs · ${it.dtcCodes} DTCs",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { tab = DatabaseTab.CATALOG }) { Text("Catalog") }
            TextButton(onClick = { tab = DatabaseTab.DTC }) { Text("DTC lookup") }
        }
        state.message?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        Box(modifier = Modifier.weight(1f)) {
            when (tab) {
                DatabaseTab.CATALOG -> CatalogBrowser(state = state, viewModel = viewModel)
                DatabaseTab.DTC -> DtcLookupPanel(state = state, viewModel = viewModel)
            }
        }
    }
}

@Composable
private fun DtcLookupPanel(state: DatabaseUiState, viewModel: DatabaseViewModel) {
    var code by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = code,
                onValueChange = { code = it },
                label = { Text("DTC code (for example P0301)") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { viewModel.findDtc(code) }) { Text("Look up") }
            TextButton(onClick = { adding = true }) { Text("Add") }
        }
        if (state.dtcResults.isEmpty()) {
            Text(
                "Enter a code to see every bundled description. Add a source and description when one is missing.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(state.dtcResults, key = { "${it.source}:${it.seq}" }) { result ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            "${result.source} · ${result.code}",
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(result.description, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
    if (adding) {
        CatalogFormDialog(
            "Add DTC description",
            listOf(FormField("Source", "CUSTOM"), FormField("Code", code), FormField("Description")),
            onDismiss = { adding = false },
        ) {
            viewModel.addDtc(it[0], it[1], it[2])
            code = it[1]
            adding = false
        }
    }
}
