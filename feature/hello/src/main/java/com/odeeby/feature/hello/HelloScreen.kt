package com.odeeby.feature.hello

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.odeeby.core.obd.Protocol
import com.odeeby.core.obd.Protocols

/**
 * M0 hello-world screen. It proves the app, the design system and the
 * protocol catalog compile and run. Real connection UI arrives in M1.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HelloScreen() {
    val protocols = remember { Protocols.all }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Odeeby") },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Text(
                    text = "Professional OBD-II diagnostics",
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    text = "vLinker MC+ · offline-first · read-only by default",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                )
            }
            item {
                Text(
                    text = "Protocol catalog (${protocols.size} presets)",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            items(protocols, key = { it.id }) { protocol ->
                ProtocolRow(protocol)
            }
        }
    }
}

@Composable
private fun ProtocolRow(protocol: Protocol) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = protocol.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${protocol.source} ${protocol.preset}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
            Text(
                text = protocol.description,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (!protocol.sourceDocumented) {
                Text(
                    text = "Unverified mapping — pin with the adapter self-test",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}
