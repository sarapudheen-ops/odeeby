package com.odeeby.app.ui.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.odeeby.app.diagnostics.DiagnosticsRepository
import com.odeeby.app.diagnostics.DiagnosticsRepository.Snapshot
import com.odeeby.core.data.vehicle.PidRecord
import com.odeeby.core.obd.ObdPids
import com.odeeby.core.obd.PidValue

@Composable
fun VehicleScreen(
    snapshot: Snapshot,
    connected: Boolean,
    actions: VehicleActions,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            VehicleHeader(snapshot = snapshot, connected = connected, actions = actions)
        }
        if (snapshot.storedCodes.isNotEmpty()) {
            item { CodeSection("Stored codes", snapshot.storedCodes, MaterialTheme.colorScheme.error) }
        }
        if (snapshot.pendingCodes.isNotEmpty()) {
            item { CodeSection("Pending codes", snapshot.pendingCodes, MaterialTheme.colorScheme.secondary) }
        }
        if (snapshot.permanentCodes.isNotEmpty()) {
            item { CodeSection("Permanent codes", snapshot.permanentCodes, MaterialTheme.colorScheme.onSurface) }
        }
        item {
            Text("Live values", style = MaterialTheme.typography.titleMedium)
            Text(
                "A dash means the car did not answer that PID; it is not shown as zero.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        // Every dashboard PID is listed, answered or not, so a missing sensor
        // is visible instead of quietly disappearing from the list.
        items(DiagnosticsRepository.DASHBOARD_PIDS) { pid ->
            val value = snapshot.values[pid]
            LiveRow(pid = pid, value = value)
        }
        snapshot.catalogProfile?.let { profile ->
            item {
                Text("Catalog live values · $profile", style = MaterialTheme.typography.titleMedium)
                if (snapshot.catalogRecords.isEmpty()) {
                    Text(
                        "Choose up to 12 PIDs with Watch on this profile's database page.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                snapshot.catalogProblem?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
            items(snapshot.catalogRecords, key = { it.key }) { record ->
                CatalogLiveRow(record, snapshot.catalogValues[record.key])
            }
        }
    }
}

@Composable
private fun CodeSection(title: String, codes: List<DiagnosticsRepository.CodeEntry>, colour: Color) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            for (code in codes) {
                Text(code.label, fontFamily = FontFamily.Monospace, color = colour)
                if (code.descriptions.isEmpty()) {
                    Text(
                        "No bundled description. Open Vehicle database to add one.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    code.descriptions.forEach { description ->
                        Text(
                            "${description.source}: ${description.description}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveRow(pid: Int, value: PidValue?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            value?.name ?: fallbackName(pid),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        if (value == null) {
            AssistChip(onClick = {}, label = { Text("—") })
        } else {
            Text(value.formatted, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun CatalogLiveRow(record: PidRecord, value: DiagnosticsRepository.CatalogValue?) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(record.displayName, style = MaterialTheme.typography.bodyMedium)
            Text(
                "${record.command.orEmpty()} · ${record.header ?: "default header"}",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
        }
        val formatted = value?.formatted
        if (formatted == null) {
            val problem = value?.problem
            Text(
                problem ?: "—",
                color = if (problem == null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        } else {
            Text(formatted, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private fun fallbackName(pid: Int): String =
    ObdPids.mode01[pid]?.name ?: "PID 0x%02X".format(pid)

private fun clockText(epochMs: Long): String {
    val seconds = (epochMs / 1000) % 86_400
    val hh = (seconds / 3600).toString().padStart(2, '0')
    val mm = (seconds % 3600 / 60).toString().padStart(2, '0')
    val ss = (seconds % 60).toString().padStart(2, '0')
    return "$hh:$mm:$ss"
}

@Composable
private fun VehicleHeader(
    snapshot: Snapshot,
    connected: Boolean,
    actions: VehicleActions,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = actions.onBack) { Text("Back") }
            TextButton(onClick = actions.onRefresh, enabled = connected && !snapshot.reading) {
                Text(if (snapshot.reading) "Reading…" else "Read again")
            }
            TextButton(onClick = actions.onDatabase) { Text("Database") }
        }
        if (!connected) {
            Text(
                "No adapter connected. Connect first on the adapter screen.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        snapshot.problem?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        snapshot.lastReadProblem?.let {
            Text(
                "Last read problem: $it",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        VehicleCard(snapshot)
        StatusCard(snapshot)
        snapshot.liveEcuId?.let {
            Text(
                "Live values and readiness are read from ECU $it; codes are merged from every ECU.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        MonitorsCard(snapshot)
        FreezeFrameCard(snapshot)
        Mode06Card(snapshot)
        ModuleInfoCard(snapshot)
    }
}

@Composable
private fun FreezeFrameCard(snapshot: Snapshot) {
    val frame = snapshot.freezeFrame ?: return
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Freeze frame", style = MaterialTheme.typography.titleMedium)
            Text(
                "Captured when ${frame.code ?: "a code"} was stored",
                style = MaterialTheme.typography.bodySmall,
            )
            if (frame.values.isEmpty()) {
                Text("The car did not report any captured values.", style = MaterialTheme.typography.bodySmall)
            }
            frame.values.forEach { value ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(value.name, style = MaterialTheme.typography.bodySmall)
                    Text(value.formatted, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun Mode06Card(snapshot: Snapshot) {
    if (snapshot.mode06.isEmpty()) return
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("On-board monitor tests (mode 06)", style = MaterialTheme.typography.titleMedium)
            snapshot.mode06.forEach { test ->
                Text(test.label, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun ModuleInfoCard(snapshot: Snapshot) {
    val hasAnything = snapshot.calibrationIds.isNotEmpty() ||
        snapshot.calibrationVerificationNumbers.isNotEmpty() ||
        snapshot.ecuName != null
    if (!hasAnything) return
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Module identity", style = MaterialTheme.typography.titleMedium)
            snapshot.ecuName?.let { Text("ECU name: $it", style = MaterialTheme.typography.bodySmall) }
            if (snapshot.calibrationIds.isNotEmpty()) {
                Text(
                    "Calibration IDs: ${snapshot.calibrationIds.joinToString(", ")}",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (snapshot.calibrationVerificationNumbers.isNotEmpty()) {
                Text(
                    "CVNs: ${snapshot.calibrationVerificationNumbers.joinToString(", ")}",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun VehicleCard(snapshot: Snapshot) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Vehicle", style = MaterialTheme.typography.titleMedium)
            Text(
                snapshot.vin?.let { "VIN $it" } ?: "VIN not reported",
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                "${snapshot.supported.size} PIDs supported" +
                    (snapshot.lastReadAtMs?.let { " · read at ${clockText(it)}" } ?: ""),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun StatusCard(snapshot: Snapshot) {
    val mil = snapshot.milOn
    val container = if (mil == true) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = container),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                when (mil) {
                    true -> "Check-engine light is ON"
                    false -> "Check-engine light is off"
                    null -> "Check-engine light state unknown"
                },
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                "${snapshot.storedCodes.size} stored · ${snapshot.pendingCodes.size} pending · " +
                    "${snapshot.permanentCodes.size} permanent",
                style = MaterialTheme.typography.bodySmall,
            )
            if (!snapshot.readinessLayoutKnown) {
                Text(
                    "This ECU reports its readiness bytes inconsistently, so no monitor is marked ready.",
                    style = MaterialTheme.typography.bodySmall,
                )
            } else if (snapshot.incompleteMonitors.isNotEmpty()) {
                Text(
                    "Not ready: ${snapshot.incompleteMonitors.joinToString(", ")}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun MonitorsCard(snapshot: Snapshot) {
    if (snapshot.monitors.isEmpty()) return
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Readiness monitors", style = MaterialTheme.typography.titleMedium)
            snapshot.monitors.forEach { monitor ->
                val state = when {
                    !monitor.supported -> "not supported"
                    monitor.complete -> "ready"
                    else -> "not ready"
                }
                Text(
                    "${monitor.name}: $state",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (monitor.supported && !monitor.complete) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                )
            }
        }
    }
}
