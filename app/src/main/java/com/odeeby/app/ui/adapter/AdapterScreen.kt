package com.odeeby.app.ui.adapter

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.odeeby.app.adapter.AdapterCandidate
import com.odeeby.core.obd.AdapterState
import com.odeeby.core.obd.LinkState
import com.odeeby.core.obd.Transport

/** Everything the adapter screen can ask the app to do. */
data class AdapterActions(
    val onRefresh: () -> Unit,
    val onScan: () -> Unit,
    val onConnect: (AdapterCandidate) -> Unit,
    val onDisconnect: () -> Unit,
    val onSelfTest: () -> Unit,
    val onTerminal: () -> Unit,
    val onVehicle: () -> Unit,
)

/** One immutable snapshot of everything the adapter screen draws. */
data class AdapterList(
    val candidates: List<AdapterCandidate>,
    val scanning: Boolean,
    val problem: String?,
    val bluetoothReady: Boolean,
)

/**
 * Adapter connection screen, in plain garage language.
 *
 * The whole screen is read-only: it lists adapters, connects, shows what the
 * adapter reports and how much battery the car has.
 */
@Composable
fun AdapterScreen(
    state: AdapterState,
    list: AdapterList,
    busy: Boolean,
    actions: AdapterActions,
    modifier: Modifier = Modifier,
) {
    val candidates = list.candidates
    val scanning = list.scanning
    val problem = list.problem
    val bluetoothReady = list.bluetoothReady
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            ConnectionCard(
                state = state,
                busy = busy,
                bluetoothReady = bluetoothReady,
                onDisconnect = actions.onDisconnect,
                onRefresh = actions.onRefresh,
                onScan = actions.onScan,
                onTerminal = actions.onTerminal,
                onVehicle = actions.onVehicle,
            )
        }
        if (problem != null) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = problem,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }
        item {
            Text("Adapters near you", style = MaterialTheme.typography.titleMedium)
            Text(
                text = "Pair \"vLinker MC-Android\" in Android Bluetooth settings first (PIN 1234). " +
                    "The app talks to it only when you tap Connect.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (candidates.isEmpty()) {
            item {
                Text(
                    text = if (scanning) "Scanning for BLE adapters…" else "No adapters listed yet.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        items(candidates, key = { "${it.transport.name}:${it.address}" }) { candidate ->
            CandidateRow(
                candidate = candidate,
                enabled = !busy && state.link != LinkState.CONNECTING,
                onConnect = { actions.onConnect(candidate) },
            )
        }
        if (state.capabilities != null) {
            item {
                CapabilityCard(state = state, onSelfTest = actions.onSelfTest)
            }
        }
    }
}

@Composable
private fun ConnectionCard(
    state: AdapterState,
    busy: Boolean,
    bluetoothReady: Boolean,
    onDisconnect: () -> Unit,
    onRefresh: () -> Unit,
    onScan: () -> Unit,
    onTerminal: () -> Unit,
    onVehicle: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (busy || state.initialising || state.link == LinkState.CONNECTING) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                }
                Text(
                    text = when {
                        busy || state.initialising -> "Connecting…"
                        state.link == LinkState.CONNECTED -> "Connected"
                        state.link == LinkState.FAILED -> "Not connected"
                        else -> "No adapter connected"
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            state.identity?.let {
                Text(
                    text = "${it.name} · ${it.transport.name}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            val volts = state.voltage
            if (volts != null) {
                val text = when {
                    volts < AdapterState.VOLTAGE_CRITICAL -> "Battery %.1f V — too low, charge or start the car first."
                    volts < AdapterState.VOLTAGE_WARN -> "Battery %.1f V — low. Readings may be unreliable."
                    else -> "Battery %.1f V — good."
                }
                Text(
                    text = String.format(text, volts),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (state.voltageLow) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
            }
            state.protocol?.let {
                Text("Protocol: ${it.displayName}", style = MaterialTheme.typography.bodyMedium)
            }
            state.lastError?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.link == LinkState.CONNECTED) {
                    OutlinedButton(onClick = onDisconnect) { Text("Disconnect") }
                    TextButton(onClick = onVehicle) { Text("Vehicle") }
                    TextButton(onClick = onTerminal) { Text("Raw terminal") }
                } else {
                    Button(onClick = onRefresh, enabled = bluetoothReady && !busy) { Text("Refresh list") }
                    OutlinedButton(onClick = onScan, enabled = bluetoothReady && !busy) { Text("Scan for BLE") }
                }
            }
        }
    }
}

@Composable
private fun CandidateRow(candidate: AdapterCandidate, enabled: Boolean, onConnect: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(candidate.name, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = "${candidate.transport.name} · ${candidate.address}" +
                        if (candidate.bonded) " · paired" else "",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                )
                if (!candidate.vgate) {
                    Text(
                        "Not recognised as a vLinker. It may still work, but it is not supported.",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            if (candidate.vgate) {
                AssistChip(
                    onClick = {},
                    label = { Text("vLinker") },
                    colors = AssistChipDefaults.assistChipColors(),
                )
            }
            Button(onClick = onConnect, enabled = enabled) { Text("Connect") }
        }
    }
}

@Composable
private fun CapabilityCard(state: AdapterState, onSelfTest: () -> Unit) {
    val caps = state.capabilities ?: return
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("What this adapter reports", style = MaterialTheme.typography.titleMedium)
            CapabilityLine("Adapter", caps.adapterName)
            CapabilityLine("Device", caps.deviceId)
            CapabilityLine("Firmware", caps.firmwareVersion)
            CapabilityLine("STN firmware", caps.stnFirmware)
            CapabilityLine("STN device", caps.stnDevice)
            CapabilityLine(
                "Long requests",
                when (caps.longRequestSupported) {
                    true -> "supported (~${caps.maxLongRequestBytes ?: "?"} bytes)"
                    false -> "not supported"
                    null -> "not checked"
                },
            )
            CapabilityLine(
                "VT commands",
                if (caps.supportedVtCommands.isEmpty()) {
                    "none answered (firmware 2.2.x may not have them)"
                } else {
                    caps.supportedVtCommands.joinToString(", ")
                },
            )
            TextButton(onClick = onSelfTest, enabled = !state.selfTestRunning) {
                Text(if (state.selfTestRunning) "Self-test running…" else "Run adapter & protocol self-test")
            }
            Text(
                "The self-test only reads. It selects each protocol, asks the car one read-only question " +
                    "and saves a report you can share.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun CapabilityLine(label: String, value: String?) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("$label:", style = MaterialTheme.typography.labelMedium)
        Text(value ?: "not reported", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
    }
}

/** Kept adjacent to the screen so the transport labels stay in one place. */
internal fun transportLabel(transport: Transport): String = when (transport) {
    Transport.SPP -> "Bluetooth Classic"
    Transport.BLE -> "Bluetooth LE"
}
