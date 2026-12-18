package com.odeeby.app.ui.adapter

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.odeeby.app.adapter.AdapterCandidate
import com.odeeby.app.ui.components.GhostButton
import com.odeeby.app.ui.components.HairLine
import com.odeeby.app.ui.components.IconDisc
import com.odeeby.app.ui.components.MeterBar
import com.odeeby.app.ui.components.MonoText
import com.odeeby.app.ui.components.OdeebyCard
import com.odeeby.app.ui.components.OdeebyIcon
import com.odeeby.app.ui.components.OdeebyIconView
import com.odeeby.app.ui.components.PrimaryButton
import com.odeeby.app.ui.components.SectionLabel
import com.odeeby.app.ui.components.StatusChip
import com.odeeby.app.ui.components.Tone
import com.odeeby.app.ui.components.toneColors
import com.odeeby.app.ui.theme.Corners
import com.odeeby.app.ui.theme.Odeeby
import com.odeeby.app.ui.theme.OdeebyType
import com.odeeby.app.ui.theme.Space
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
    val onDatabase: () -> Unit,
    val onPermissions: () -> Unit = {},
)

/** One immutable snapshot of everything the adapter screen draws. */
data class AdapterList(
    val candidates: List<AdapterCandidate>,
    val scanning: Boolean,
    val problem: String?,
    val bluetoothReady: Boolean,
)

/**
 * The adapter connection screen.
 *
 * It answers one question first — is there a live link to the car — then the
 * two ways to get one: pair a known adapter, or scan for a BLE one. Everything
 * else on the screen is either a warning or a list.
 */
@Composable
fun AdapterScreen(
    state: AdapterState,
    list: AdapterList,
    busy: Boolean,
    actions: AdapterActions,
    modifier: Modifier = Modifier,
) {
    val connected = state.link == LinkState.CONNECTED
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = Space.gutter,
            end = Space.gutter,
            top = Space.snug,
            bottom = Space.section,
        ),
        verticalArrangement = Arrangement.spacedBy(Space.card),
    ) {
        item { ConnectionHero(state = state, busy = busy, connected = connected, actions = actions) }

        if (list.problem != null) {
            item { ProblemBanner(text = list.problem) }
        }

        item { ConnectionActions(connected = connected, busy = busy, list = list, actions = actions) }

        item { AdapterListHeader(count = list.candidates.size) }

        if (list.candidates.isEmpty()) {
            item { NoCandidates(scanning = list.scanning) }
        }

        items(list.candidates, key = { "${it.transport.name}:${it.address}" }) { candidate ->
            CandidateRow(
                candidate = candidate,
                enabled = !busy && state.link != LinkState.CONNECTING,
                onConnect = { actions.onConnect(candidate) },
                modifier = Modifier.animateItem(),
            )
        }

        if (state.capabilities != null) {
            item { CapabilityCard(state = state, onSelfTest = actions.onSelfTest, onTerminal = actions.onTerminal) }
        }
    }
}

@Composable
private fun ConnectionHero(
    state: AdapterState,
    busy: Boolean,
    connected: Boolean,
    actions: AdapterActions,
) {
    val working = busy || state.initialising || state.link == LinkState.CONNECTING
    val tone = heroTone(working = working, connected = connected, state = state)
    val colors = toneColors(tone)
    OdeebyCard(tone = if (working || connected || tone == Tone.Danger) tone else null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (working) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(Corners.pill))
                        .background(colors.container),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = colors.content,
                    )
                }
            } else {
                IconDisc(
                    icon = if (connected) OdeebyIcon.Signal else OdeebyIcon.Adapter,
                    tone = tone,
                    size = 44.dp,
                )
            }
            Spacer(Modifier.width(Space.card))
            Column(Modifier.weight(1f)) {
                // Pinned by AdapterScreenTest, word for word, in every idle state.
                Text(
                    text = when {
                        working -> "Connecting…"
                        connected -> "Connected"
                        state.link == LinkState.FAILED -> "Not connected"
                        else -> "No adapter connected"
                    },
                    style = OdeebyType.hero,
                    color = Odeeby.colors.text,
                )
                Text(
                    text = heroDetail(working = working, connected = connected, state = state),
                    style = OdeebyType.caption,
                    color = Odeeby.colors.dim,
                )
            }
        }

        if (connected) {
            Spacer(Modifier.height(Space.card))
            HairLine()
            Spacer(Modifier.height(Space.card))
            state.protocol?.let { protocol ->
                Text("Protocol: ${protocol.displayName}", style = OdeebyType.caption, color = Odeeby.colors.dim)
                Spacer(Modifier.height(2.dp))
            }
        }

        state.voltage?.let { volts ->
            Spacer(Modifier.height(if (connected) Space.snug else Space.card))
            BatteryBlock(volts = volts, low = state.voltageLow)
        }

        state.lastError?.let { error ->
            Spacer(Modifier.height(Space.snug))
            Text(error, style = OdeebyType.caption, color = toneColors(Tone.Danger).content)
        }

        if (connected) {
            Spacer(Modifier.height(Space.card))
            Column(verticalArrangement = Arrangement.spacedBy(Space.snug)) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.snug)) {
                    GhostButton(
                        label = "Vehicle",
                        onClick = actions.onVehicle,
                        icon = OdeebyIcon.Vehicle,
                        modifier = Modifier.weight(1f),
                    )
                    GhostButton(
                        label = "Terminal",
                        onClick = actions.onTerminal,
                        icon = OdeebyIcon.Terminal,
                        modifier = Modifier.weight(1f),
                    )
                }
                GhostButton(
                    label = "Disconnect",
                    onClick = actions.onDisconnect,
                    tone = Tone.Danger,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/**
 * Battery voltage with its meaning spelled out.
 *
 * The label is the sentence the old screen used, unchanged, because it is the
 * exact wording a mechanic has been told to look for.
 */
/** One decision in one place: what colour the connection card takes. */
private fun heroTone(working: Boolean, connected: Boolean, state: AdapterState): Tone = when {
    working -> Tone.Accent
    connected -> Tone.Ok
    state.link == LinkState.FAILED || state.lastError != null -> Tone.Danger
    else -> Tone.Neutral
}

/** The one-line explanation under the connection headline. */
private fun heroDetail(working: Boolean, connected: Boolean, state: AdapterState): String = when {
    working -> "Talking to the adapter. Keep the phone close."
    connected -> state.identity?.let { "${it.name} · ${transportLabel(it.transport)}" } ?: "Link is live."
    else -> "Pair the adapter in Android settings, then connect."
}

@Composable
private fun BatteryBlock(volts: Double, low: Boolean) {
    val tone = when {
        volts < AdapterState.VOLTAGE_CRITICAL -> Tone.Danger
        low -> Tone.Warn
        else -> Tone.Ok
    }
    val text = when {
        volts < AdapterState.VOLTAGE_CRITICAL -> "Battery %.1f V — too low, charge or start the car first."
        low -> "Battery %.1f V — low. Readings may be unreliable."
        else -> "Battery %.1f V — good."
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Battery", modifier = Modifier.weight(1f))
            MonoText(
                text = "%.1f V".format(volts),
                style = OdeebyType.mono.copy(fontWeight = FontWeight.Bold),
                color = toneColors(tone).content,
            )
        }
        // 11.0 V (dead) to 14.5 V (charging) is the useful range for a 12 V car.
        MeterBar(
            fraction = ((volts - 11.0) / 3.5).toFloat(),
            tone = tone,
            height = 7.dp,
        )
        Text(String.format(text, volts), style = OdeebyType.caption, color = toneColors(tone).content)
        if (tone != Tone.Ok) {
            Text(
                "Charge or start the car before diagnosing.",
                style = OdeebyType.micro,
                color = Odeeby.colors.faint,
            )
        }
    }
}

@Composable
private fun ProblemBanner(text: String) {
    OdeebyCard(tone = Tone.Danger) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.card)) {
            OdeebyIconView(OdeebyIcon.Alert, toneColors(Tone.Danger).content, size = 16.dp)
            Text(text, style = OdeebyType.caption, color = Odeeby.colors.text, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun ConnectionActions(
    connected: Boolean,
    busy: Boolean,
    list: AdapterList,
    actions: AdapterActions,
) {
    if (connected) return
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        // "Refresh list" is pinned by AdapterScreenTest.
        PrimaryButton(
            label = if (list.bluetoothReady) "Refresh list" else "Bluetooth settings",
            onClick = if (list.bluetoothReady) actions.onRefresh else actions.onPermissions,
            enabled = !busy,
            icon = OdeebyIcon.Refresh,
            modifier = Modifier.weight(1f),
        )
        GhostButton(
            label = if (list.scanning) "Stop scan" else "Scan for BLE",
            onClick = actions.onScan,
            enabled = list.bluetoothReady && !busy,
            icon = OdeebyIcon.Signal,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun AdapterListHeader(count: Int) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Adapters near you", modifier = Modifier.weight(1f))
            if (count > 0) {
                StatusChip(label = "$count found", tone = Tone.Accent)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "Pair “vLinker MC-Android” in Android Bluetooth settings first (PIN 1234). " +
                "The app talks to it only when you tap Connect.",
            style = OdeebyType.caption,
            color = Odeeby.colors.faint,
        )
    }
}

@Composable
private fun NoCandidates(scanning: Boolean) {
    OdeebyCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.card)) {
            if (scanning) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = Odeeby.colors.primary,
                )
            } else {
                OdeebyIconView(OdeebyIcon.Signal, Odeeby.colors.faint, size = 17.dp)
            }
            Text(
                // Pinned by AdapterScreenTest: the exact sentence shown when
                // the list is empty, whether or not Bluetooth is ready.
                text = if (scanning) "Scanning for BLE adapters…" else "No adapters listed yet.",
                style = OdeebyType.caption,
                color = Odeeby.colors.dim,
            )
        }
    }
}

@Composable
private fun CandidateRow(
    candidate: AdapterCandidate,
    enabled: Boolean,
    onConnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Odeeby.colors
    val shape = RoundedCornerShape(Corners.card)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.outline, shape)
            .padding(Space.body),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconDisc(
                icon = OdeebyIcon.Signal,
                tone = if (candidate.vgate) Tone.Accent else Tone.Neutral,
                size = 36.dp,
            )
            Spacer(Modifier.width(Space.card))
            Column(Modifier.weight(1f)) {
                Text(candidate.name, style = OdeebyType.cardTitle, color = colors.text, maxLines = 1)
                Spacer(Modifier.height(2.dp))
                MonoText(
                    text = "${candidate.transport.name} · ${candidate.address}",
                    style = OdeebyType.monoSmall,
                    color = colors.faint,
                )
            }
            if (candidate.bonded) {
                StatusChip(label = "Paired", tone = Tone.Ok)
            }
        }
        if (candidate.vgate) {
            Spacer(Modifier.height(Space.card))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusChip(label = "vLinker", tone = Tone.Accent, icon = OdeebyIcon.Check)
                Spacer(Modifier.weight(1f))
                PrimaryButton(
                    label = "Connect",
                    onClick = onConnect,
                    enabled = enabled,
                    compact = true,
                )
            }
        } else {
            Spacer(Modifier.height(Space.card))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Not recognised as a vLinker. It may still work, but it is not supported.",
                    style = OdeebyType.micro,
                    color = colors.faint,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(Space.snug))
                GhostButton(label = "Connect", onClick = onConnect, enabled = enabled, compact = true)
            }
        }
    }
}

@Composable
private fun CapabilityCard(state: AdapterState, onSelfTest: () -> Unit, onTerminal: () -> Unit) {
    val caps = state.capabilities ?: return
    OdeebyCard {
        SectionLabel("What this adapter reports")
        Spacer(Modifier.height(Space.card))
        CapabilityLine("Adapter", caps.adapterName)
        CapabilityLine("Device", caps.deviceId)
        CapabilityLine("Firmware", caps.firmwareVersion)
        CapabilityLine("STN firmware", caps.stnFirmware)
        CapabilityLine("STN device", caps.stnDevice)
        CapabilityLine(
            label = "Long requests",
            value = when (caps.longRequestSupported) {
                true -> "supported (~${caps.maxLongRequestBytes ?: "?"} bytes)"
                false -> "not supported"
                null -> "not checked"
            },
        )
        CapabilityLine(
            label = "VT commands",
            value = if (caps.supportedVtCommands.isEmpty()) {
                "none answered"
            } else {
                caps.supportedVtCommands.joinToString(", ")
            },
        )
        Spacer(Modifier.height(Space.card))
        HairLine()
        Spacer(Modifier.height(Space.card))
        Row(horizontalArrangement = Arrangement.spacedBy(Space.snug)) {
            PrimaryButton(
                label = if (state.selfTestRunning) "Self-test running…" else "Run self-test",
                onClick = onSelfTest,
                enabled = !state.selfTestRunning,
                icon = OdeebyIcon.Checklist,
                modifier = Modifier.weight(1f),
            )
            GhostButton(label = "Terminal", onClick = onTerminal, icon = OdeebyIcon.Terminal)
        }
        Spacer(Modifier.height(Space.snug))
        Text(
            "The self-test only reads. It selects each protocol, asks the car one read-only question " +
                "and saves a report you can share.",
            style = OdeebyType.micro,
            color = Odeeby.colors.faint,
        )
    }
}

@Composable
private fun CapabilityLine(label: String, value: String?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(Space.snug),
    ) {
        Text(label, style = OdeebyType.caption, color = Odeeby.colors.dim, modifier = Modifier.width(104.dp))
        Text(
            value ?: "not reported",
            style = OdeebyType.caption,
            color = if (value == null) Odeeby.colors.faint else Odeeby.colors.text,
            modifier = Modifier.weight(1f),
        )
    }
}

/** Kept adjacent to the screen so the transport labels stay in one place. */
internal fun transportLabel(transport: Transport): String = when (transport) {
    Transport.SPP -> "Bluetooth Classic"
    Transport.BLE -> "Bluetooth LE"
}
