package com.odeeby.app.ui.adapter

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
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.odeeby.core.obd.SelfTestEntry
import com.odeeby.core.obd.SelfTestReport

/**
 * Adapter & Protocol Self-Test result.
 *
 * This is the handoff artifact: the owner runs it on a Ford/Mazda (MS-CAN),
 * a GM (SW-CAN), a K-line car and a J1850 car, then shares the report so the
 * disputed STN mapping can be pinned. Nothing here writes to a vehicle.
 */
@Composable
fun SelfTestScreen(
    report: SelfTestReport?,
    running: Boolean,
    progress: Pair<Int, Int>,
    onRun: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboardManager.current
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text("Adapter & protocol self-test", style = MaterialTheme.typography.titleLarge)
            Text(
                "Every protocol is selected in turn and asked one read-only question. No write is ever sent. " +
                    "Run it with the engine off and the ignition on, then on a second car if you have one.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (running) {
            item {
                val (done, total) = progress
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Testing protocol $done of $total…", style = MaterialTheme.typography.bodyMedium)
                    if (total > 0) {
                        LinearProgressIndicator(
                            progress = { done.toFloat() / total.toFloat() },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onRun, enabled = !running) {
                    Text(if (report == null) "Start self-test" else "Run again")
                }
                if (report != null) {
                    TextButton(onClick = { clipboard.setText(AnnotatedString(report.toText())) }) {
                        Text("Copy report")
                    }
                    TextButton(onClick = { clipboard.setText(AnnotatedString(report.toJson())) }) {
                        Text("Copy JSON")
                    }
                }
                TextButton(onClick = onBack) { Text("Back") }
            }
        }
        report?.let { finished ->
            item {
                Text(
                    "Adapter: ${finished.adapter ?: "unknown"} · firmware ${finished.firmware ?: "unknown"} · " +
                        "battery ${finished.batteryVoltage ?: "unknown"}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            item {
                Text(
                    "${finished.entries.count { it.selected }} of ${finished.entries.size} presets were accepted.",
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            items(finished.entries, key = { it.protocolId }) { entry -> EntryCard(entry) }
        }
    }
}

@Composable
private fun EntryCard(entry: SelfTestEntry) {
    val answered = entry.probe.answered && entry.probe.response.isNotEmpty()
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = if (answered) {
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
        } else {
            CardDefaults.cardColors()
        },
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "${entry.source} ${entry.preset}",
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                )
                Text(entry.displayName, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            }
            Text(
                text = buildString {
                    append(if (entry.selected) "preset accepted" else "preset refused")
                    append(" · ")
                    append(if (answered) "answered" else if (entry.probe.timedOut) "no answer" else "silent")
                    append(" · ${entry.elapsedMs} ms")
                },
                style = MaterialTheme.typography.bodySmall,
            )
            if (entry.atdpn != null || entry.atdp != null) {
                Text(
                    "ATDP ${entry.atdp ?: "-"} (${entry.atdpn ?: "-"})" + (entry.stprs?.let { " · STPRS $it" } ?: ""),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
            if (entry.probe.request.isNotBlank()) {
                Text(
                    "> ${entry.probe.request}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                )
                entry.probe.response.take(3).forEach {
                    Text("< $it", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                }
            }
            entry.note?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}
