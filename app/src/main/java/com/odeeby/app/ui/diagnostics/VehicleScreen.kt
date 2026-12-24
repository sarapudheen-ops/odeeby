package com.odeeby.app.ui.diagnostics

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.odeeby.app.diagnostics.DiagnosticsRepository
import com.odeeby.app.diagnostics.DiagnosticsRepository.ReadSection
import com.odeeby.app.diagnostics.DiagnosticsRepository.Snapshot
import com.odeeby.app.ui.components.CardHeading
import com.odeeby.app.ui.components.EmptyNote
import com.odeeby.app.ui.components.Gauge
import com.odeeby.app.ui.components.GhostButton
import com.odeeby.app.ui.components.HairLine
import com.odeeby.app.ui.components.LabelValueRow
import com.odeeby.app.ui.components.MeterBar
import com.odeeby.app.ui.components.MonoText
import com.odeeby.app.ui.components.OdeebyCard
import com.odeeby.app.ui.components.OdeebyIcon
import com.odeeby.app.ui.components.OdeebyIconView
import com.odeeby.app.ui.components.OdeebyListCard
import com.odeeby.app.ui.components.SectionLabel
import com.odeeby.app.ui.components.StatusChip
import com.odeeby.app.ui.components.Tone
import com.odeeby.app.ui.components.ValueReadout
import com.odeeby.app.ui.components.toneColors
import com.odeeby.app.ui.theme.Corners
import com.odeeby.app.ui.theme.Odeeby
import com.odeeby.app.ui.theme.OdeebyType
import com.odeeby.app.ui.theme.Space
import com.odeeby.core.obd.ObdPids
import com.odeeby.core.obd.PidValue
import com.odeeby.core.obd.VinDecoder
import com.odeeby.core.obd.VinInfo

/**
 * The first real diagnostic screen: what the car is, what it reports, and the
 * live values a mechanic looks at first.
 *
 * Read-only. Codes are shown exactly as the ECU reports them; nothing here can
 * clear them, and nothing is inferred from a missing answer.
 */

/**
 * Live dashboard for the connected car.
 *
 * Reading order is deliberate: what is wrong (the check-engine light and the
 * readiness table), then what the engine is doing right now, then the evidence
 * (codes, freeze frame, monitor tests, module identity). A value the car did
 * not answer is shown as a dash, never as zero.
 */
@Composable
fun VehicleScreen(
    snapshot: Snapshot,
    connected: Boolean,
    actions: VehicleActions,
    busLabel: String? = null,
    modifier: Modifier = Modifier,
) {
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
        item {
            LinkStrip(
                connected = connected,
                reading = snapshot.reading,
                busLabel = busLabel,
                onRefresh = actions.onRefresh,
            )
        }

        if (!connected) {
            item { DisconnectedNote() }
        }
        snapshot.problem?.let { problem ->
            item { ProblemNote(text = problem, title = "The read did not finish") }
        }
        snapshot.lastReadProblem?.let { problem ->
            // Pinned by VehicleScreenTest: the exact sentence the mechanic looks for.
            item { ProblemNote(text = "Last read problem: $problem", title = "Something could not be read") }
        }

        if (connected) {
            item { CheckEngineCard(snapshot) }
            item { ReadinessCard(snapshot) }
        }

        item {
            Column {
                SectionLabel("Live values")
                Spacer(Modifier.height(2.dp))
                Text(
                    "A dash means the car did not answer that PID; it is not shown as zero.",
                    style = OdeebyType.caption,
                    color = Odeeby.colors.faint,
                )
            }
        }
        item { LiveHero(snapshot) }
        item { LiveTiles(snapshot) }

        if (snapshot.storedCodes.isNotEmpty()) {
            item { CodeCard("Stored codes", snapshot.storedCodes, Tone.Danger) }
        }
        if (snapshot.pendingCodes.isNotEmpty()) {
            item { CodeCard("Pending codes", snapshot.pendingCodes, Tone.Warn) }
        }
        if (snapshot.permanentCodes.isNotEmpty()) {
            item { CodeCard("Permanent codes", snapshot.permanentCodes, Tone.Neutral) }
        }

        item { EvidenceSection(snapshot) }
    }
}

// ------------------------------------------------------------------ status

@Composable
private fun LinkStrip(
    connected: Boolean,
    reading: Boolean,
    busLabel: String?,
    onRefresh: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = Space.tight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.snug),
    ) {
        StatusChip(
            label = if (connected) "Connected" else "Not connected",
            tone = if (connected) Tone.Ok else Tone.Neutral,
            dot = connected,
        )
        busLabel?.let { bus ->
            StatusChip(label = bus, tone = Tone.Accent)
        }
        Spacer(Modifier.weight(1f))
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = Space.card),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RefreshAction(connected = connected, reading = reading, onRefresh = onRefresh)
    }
}

@Composable
private fun RefreshAction(connected: Boolean, reading: Boolean, onRefresh: () -> Unit) {
    GhostButton(
        label = if (reading) "Reading…" else "Read again",
        onClick = onRefresh,
        enabled = connected && !reading,
        icon = OdeebyIcon.Refresh,
    )
}

@Composable
private fun DisconnectedNote() {
    OdeebyCard(tone = Tone.Neutral) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.card)) {
            OdeebyIconView(OdeebyIcon.Adapter, Odeeby.colors.faint, size = 18.dp)
            Text(
                "No adapter connected. Connect first on the adapter screen.",
                style = OdeebyType.caption,
                color = Odeeby.colors.dim,
            )
        }
    }
}

@Composable
private fun ProblemNote(text: String, title: String) {
    OdeebyCard(tone = Tone.Danger) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.card)) {
            OdeebyIconView(OdeebyIcon.Alert, toneColors(Tone.Danger).content, size = 16.dp)
            Column {
                Text(title, style = OdeebyType.sectionLabel, color = toneColors(Tone.Danger).content)
                Spacer(Modifier.height(2.dp))
                Text(text, style = OdeebyType.caption, color = Odeeby.colors.text)
            }
        }
    }
}

/** The single most important fact on the screen, sized accordingly. */
@Composable
private fun CheckEngineCard(snapshot: Snapshot) {
    val mil = snapshot.milOn
    val tone = when (mil) {
        true -> Tone.Danger
        false -> Tone.Ok
        null -> Tone.Neutral
    }
    val colors = toneColors(tone)
    OdeebyCard(tone = tone) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    when (mil) {
                        true -> "Check-engine light is ON"
                        false -> "Check-engine light is off"
                        null -> "Check-engine light state unknown"
                    },
                    style = OdeebyType.hero,
                    color = if (mil == true) Odeeby.colors.text else colors.content,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    listOf(
                        codeSummary(snapshot, ReadSection.STORED_CODES, "stored", snapshot.storedCodes.size),
                        codeSummary(snapshot, ReadSection.PENDING_CODES, "pending", snapshot.pendingCodes.size),
                        codeSummary(snapshot, ReadSection.PERMANENT_CODES, "permanent", snapshot.permanentCodes.size),
                    ).joinToString(" · "),
                    style = OdeebyType.caption,
                    color = if (mil == true) colors.content else Odeeby.colors.dim,
                )
                lightSource(snapshot)?.let { source ->
                    Spacer(Modifier.height(4.dp))
                    Text(source, style = OdeebyType.caption, color = Odeeby.colors.dim)
                }
            }
            OdeebyIconView(
                icon = when (mil) {
                    true -> OdeebyIcon.Alert
                    false -> OdeebyIcon.Check
                    null -> OdeebyIcon.Vehicle
                },
                tint = colors.content,
                size = 30.dp,
                strokeWidth = 2.2.dp,
            )
        }
        if (snapshot.incompleteMonitors.isNotEmpty()) {
            Spacer(Modifier.height(Space.card))
            HairLine()
            Spacer(Modifier.height(Space.card))
            Text(
                "Not ready: ${snapshot.incompleteMonitors.joinToString(", ")}",
                style = OdeebyType.caption,
                color = Odeeby.colors.warn,
            )
        }
    }
}

internal fun codeSummary(snapshot: Snapshot, section: ReadSection, label: String, count: Int): String = when (section) {
    in snapshot.failedReads -> "$label unavailable"
    in snapshot.notOffered -> "$label not offered by this car"
    else -> "$count $label"
}

/**
 * Where the light's state comes from, when that is not obvious: a module other
 * than the one the readiness table shows, or an earlier read.
 */
internal fun lightSource(snapshot: Snapshot): String? = when {
    snapshot.milOn == null -> null
    ReadSection.STATUS in snapshot.failedReads -> "From an earlier read; the last one failed."
    snapshot.milOn && snapshot.milEcuIds.isNotEmpty() ->
        "Requested by ECU ${snapshot.milEcuIds.joinToString(", ")}"
    else -> null
}

/**
 * Every monitor the ECU reported, supported or not.
 *
 * The list is drawn in full on purpose: hiding an unsupported monitor or an
 * incomplete one is exactly how a readiness table misleads a mechanic.
 */
@Composable
private fun ReadinessCard(snapshot: Snapshot) {
    if (snapshot.monitors.isEmpty()) return
    val ready = snapshot.monitors.count { it.supported && it.complete }
    val supported = snapshot.monitors.count { it.supported }
    OdeebyListCard {
        Column(Modifier.padding(Space.body)) {
            CardHeading(
                title = "Readiness monitors",
                trailing = "$ready of $supported ready",
                trailingTone = Tone.Neutral,
            )
            Spacer(Modifier.height(Space.snug))
            if (supported > 0) {
                MeterBar(
                    fraction = ready.toFloat() / supported.toFloat(),
                    tone = if (ready == supported) Tone.Ok else Tone.Warn,
                    height = 6.dp,
                )
                Spacer(Modifier.height(Space.body))
            }
        }
        snapshot.monitors.forEachIndexed { index, monitor ->
            if (index > 0) {
                HairLine(Modifier.padding(horizontal = Space.body))
            }
            MonitorRow(name = monitor.name, supported = monitor.supported, complete = monitor.complete)
        }
        Spacer(Modifier.height(Space.snug))
    }
}

@Composable
private fun MonitorRow(name: String, supported: Boolean, complete: Boolean) {
    val tone = when {
        !supported -> Tone.Neutral
        complete -> Tone.Ok
        else -> Tone.Warn
    }
    val colors = toneColors(tone)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Space.body, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.card),
    ) {
        OdeebyIconView(
            icon = when {
                !supported -> OdeebyIcon.Cross
                complete -> OdeebyIcon.Check
                else -> OdeebyIcon.Alert
            },
            tint = if (!supported) Odeeby.colors.faint else colors.content,
            size = 15.dp,
            strokeWidth = 2.1.dp,
        )
        // The exact sentence pinned by VehicleScreenTest: "name: state".
        Text(
            text = "$name: ${monitorStateWord(supported, complete)}",
            style = OdeebyType.body,
            color = if (supported && !complete) colors.content else Odeeby.colors.text,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun monitorStateWord(supported: Boolean, complete: Boolean): String = when {
    !supported -> "not supported"
    complete -> "ready"
    else -> "not ready"
}

// -------------------------------------------------------------- live values

private data class Tile(val pid: Int, val label: String)

/** RPM is the one value worth a dial; everything else is a number in a grid. */
private const val RPM_PID = 0x0C

private val SECONDARY_TILES = listOf(
    Tile(0x0D, "Vehicle speed"),
    Tile(0x05, "Coolant"),
    Tile(0x11, "Throttle"),
)

private val GRID_TILES = listOf(
    Tile(0x0F, "Intake air"),
    Tile(0x10, "MAF air flow"),
    Tile(0x42, "Module voltage"),
    Tile(0x2F, "Fuel level"),
    Tile(0x5C, "Oil temperature"),
)

@Composable
private fun LiveHero(snapshot: Snapshot) {
    val rpm = snapshot.values[RPM_PID]
    val rpmValue = rpm?.value
    OdeebyCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Gauge(
                fraction = (rpmValue ?: 0.0).let { v -> (v / 7000.0).toFloat() },
                value = if (rpmValue == null) "—" else "%,.0f".format(rpmValue),
                unit = "rpm",
                label = "Engine RPM",
                diameter = 118.dp,
            )
            Spacer(Modifier.width(Space.body))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Space.card),
            ) {
                SECONDARY_TILES.forEach { tile ->
                    val value = snapshot.values[tile.pid]
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Text(
                            text = tile.label,
                            style = OdeebyType.micro,
                            color = Odeeby.colors.dim,
                            modifier = Modifier.weight(1f),
                        )
                        ValueReadout(
                            value = value?.value?.let { formatNumber(it) } ?: "—",
                            unit = value?.unit.takeIf { !it.isNullOrBlank() },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveTiles(snapshot: Snapshot) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        GRID_TILES.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                pair.forEach { tile ->
                    LiveTile(
                        tile = tile,
                        value = snapshot.values[tile.pid],
                        modifier = Modifier.weight(1f),
                    )
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun LiveTile(tile: Tile, value: PidValue?, modifier: Modifier = Modifier) {
    val colors = Odeeby.colors
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(Corners.card))
            .background(colors.surface)
            .border(1.dp, colors.outline, RoundedCornerShape(Corners.card))
            .padding(horizontal = Space.body, vertical = Space.card),
        verticalArrangement = Arrangement.spacedBy(Space.snug),
    ) {
        Text(
            text = tile.label,
            style = OdeebyType.micro,
            color = colors.dim,
            maxLines = 1,
        )
        if (value == null) {
            Text("—", style = OdeebyType.value, color = colors.faint)
        } else {
            Text(
                text = buildString {
                    append(value.value?.let { formatNumber(it) } ?: value.formatted)
                    value.unit.takeIf { it.isNotBlank() }?.let { append(" ").append(it) }
                },
                style = OdeebyType.value,
                color = colors.text,
                maxLines = 1,
            )
        }
    }
}

/**
 * Trims a decoded number to something a person reads at a glance: whole rpm,
 * one decimal for litres/volts/percent, two only when the value is small.
 */
internal fun formatNumber(value: Double): String = when {
    value.isNaN() -> "—"
    kotlin.math.abs(value) >= 100 -> "%,.0f".format(value)
    kotlin.math.abs(value) >= 10 -> "%.1f".format(value)
    else -> "%.2f".format(value)
}

// ------------------------------------------------------------------- codes

@Composable
private fun CodeCard(title: String, codes: List<DiagnosticsRepository.CodeEntry>, tone: Tone) {
    val colors = toneColors(tone)
    OdeebyListCard(tone = tone) {
        Row(
            modifier = Modifier.padding(horizontal = Space.body, vertical = Space.body),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OdeebyIconView(
                icon = if (tone == Tone.Danger) OdeebyIcon.Alert else OdeebyIcon.Checklist,
                tint = colors.content,
                size = 16.dp,
            )
            Spacer(Modifier.width(Space.snug))
            Text(
                title,
                style = OdeebyType.sectionLabel,
                color = colors.content,
                modifier = Modifier.weight(1f),
            )
            Text(
                codes.size.toString(),
                style = OdeebyType.micro.copy(fontWeight = FontWeight.Bold),
                color = colors.content,
            )
        }
        codes.forEachIndexed { index, code ->
            if (index > 0) HairLine(Modifier.padding(horizontal = Space.body))
            // The exact label pinned by VehicleScreenTest: "P0301 · ECU 7E8".
            Text(
                text = code.label,
                style = OdeebyType.mono.copy(fontWeight = FontWeight.Bold),
                color = Odeeby.colors.text,
                modifier = Modifier.padding(horizontal = Space.body, vertical = 10.dp),
            )
        }
        Spacer(Modifier.height(Space.snug))
    }
}

// ---------------------------------------------------------------- evidence

@Composable
private fun EvidenceSection(snapshot: Snapshot) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.card)) {
        SectionLabel("Evidence")
        snapshot.liveEcuId?.let { ecu ->
            // Pinned by VehicleScreenTest, word for word.
            Text(
                "Live values and readiness are read from ECU $ecu; codes are merged from every ECU.",
                style = OdeebyType.caption,
                color = Odeeby.colors.faint,
            )
        }
        FreezeFrameCard(snapshot)
        Mode06Card(snapshot)
        ModuleInfoCard(snapshot)
        VehicleCard(snapshot)
    }
}

@Composable
private fun FreezeFrameCard(snapshot: Snapshot) {
    val frame = snapshot.freezeFrame ?: return
    OdeebyCard {
        CardHeading("Freeze frame")
        Spacer(Modifier.height(2.dp))
        // The exact sentence pinned by VehicleScreenTest.
        Text(
            "Captured when ${frame.code ?: "a code"} was stored",
            style = OdeebyType.caption,
            color = Odeeby.colors.dim,
        )
        Spacer(Modifier.height(Space.card))
        if (frame.values.isEmpty()) {
            EmptyNote("The car did not report any captured values.")
        } else {
            frame.values.forEach { value ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Text(
                        value.name,
                        style = OdeebyType.caption,
                        color = Odeeby.colors.dim,
                        modifier = Modifier.weight(1f),
                    )
                    MonoText(value.formatted, color = Odeeby.colors.text)
                }
            }
        }
    }
}

@Composable
private fun Mode06Card(snapshot: Snapshot) {
    if (snapshot.mode06.isEmpty() && snapshot.mode06Problem == null) return
    OdeebyListCard {
        Column(Modifier.padding(Space.body)) {
            CardHeading("On-board monitor tests (mode 06)", trailing = "${snapshot.mode06.size}")
        }
        snapshot.mode06Problem?.let { problem ->
            Text(
                text = problem,
                style = OdeebyType.caption,
                color = Odeeby.colors.warn,
                modifier = Modifier.padding(horizontal = Space.body, vertical = 9.dp),
            )
        }
        snapshot.mode06.forEachIndexed { index, test ->
            if (index > 0) HairLine(Modifier.padding(horizontal = Space.body))
            // The exact label pinned by VehicleScreenTest.
            MonoText(
                text = test.label,
                modifier = Modifier.padding(horizontal = Space.body, vertical = 9.dp),
                style = OdeebyType.monoSmall,
            )
        }
        Spacer(Modifier.height(Space.snug))
    }
}

@Composable
private fun ModuleInfoCard(snapshot: Snapshot) {
    val hasAnything = snapshot.calibrationIds.isNotEmpty() ||
        snapshot.calibrationVerificationNumbers.isNotEmpty() ||
        snapshot.ecuName != null
    if (!hasAnything) return
    OdeebyCard {
        CardHeading("Module identity")
        Spacer(Modifier.height(Space.card))
        snapshot.ecuName?.let { LabelValueRow("ECU name", it) }
        if (snapshot.calibrationIds.isNotEmpty()) {
            LabelValueRow("Calibration IDs", snapshot.calibrationIds.joinToString(", "), mono = true)
        }
        if (snapshot.calibrationVerificationNumbers.isNotEmpty()) {
            LabelValueRow("CVNs", snapshot.calibrationVerificationNumbers.joinToString(", "), mono = true)
        }
    }
}

@Composable
private fun VehicleCard(snapshot: Snapshot) {
    val supported = if (ReadSection.SUPPORTED_PIDS in snapshot.failedReads) {
        "PIDs unavailable"
    } else {
        "${snapshot.supported.size} PIDs supported"
    }
    OdeebyCard {
        CardHeading("Vehicle")
        Spacer(Modifier.height(Space.card))
        MonoText(
            text = when {
                ReadSection.VEHICLE_INFO in snapshot.failedReads -> "VIN read failed"
                snapshot.vin != null -> "VIN ${snapshot.vin}"
                else -> "VIN not reported"
            },
            style = OdeebyType.mono.copy(fontWeight = FontWeight.Bold),
            color = Odeeby.colors.text,
        )
        Spacer(Modifier.height(Space.snug))
        Text(
            supported + (snapshot.lastReadAtMs?.let { " · read at ${clockText(it)}" } ?: ""),
            style = OdeebyType.caption,
            color = Odeeby.colors.faint,
        )
        val vinInfo = remember(snapshot.vin) { snapshot.vin?.let(VinDecoder::decode) }
        if (vinInfo != null && ReadSection.VEHICLE_INFO !in snapshot.failedReads) {
            Spacer(Modifier.height(Space.snug))
            Text(
                "${vinInfo.manufacturer ?: "Manufacturer unknown"} · ${vinInfo.country ?: "Country unknown"}",
                style = OdeebyType.caption,
                color = Odeeby.colors.dim,
            )
            Text(
                "Model year: ${vinInfo.modelYearText.ifEmpty { "unknown" }}",
                style = OdeebyType.caption,
                color = Odeeby.colors.dim,
            )
            Text(
                "Check digit: ${checkDigitText(vinInfo)}",
                style = OdeebyType.caption,
                color = if (vinInfo.checkDigitValid || !vinInfo.checkDigitRequired) {
                    Odeeby.colors.dim
                } else {
                    Odeeby.colors.danger
                },
            )
        }
    }
}

/**
 * Outside North America and China position 9 of the VIN is usually a filler,
 * so a mismatch there says nothing about the VIN and must not look like a fault.
 */
internal fun checkDigitText(info: VinInfo): String = when {
    info.checkDigitValid -> "valid"
    info.checkDigitRequired -> "invalid"
    else -> "not used by this maker"
}

/** Kept for the header; UTC clock so a report can be matched to a log line. */
internal fun clockText(epochMs: Long): String {
    val seconds = (epochMs / 1000) % 86_400
    val hh = (seconds / 3600).toString().padStart(2, '0')
    val mm = (seconds % 3600 / 60).toString().padStart(2, '0')
    val ss = (seconds % 60).toString().padStart(2, '0')
    return "$hh:$mm:$ss"
}

/** Fallback title for a value the car answered without a known definition. */
internal fun fallbackName(pid: Int): String =
    ObdPids.mode01[pid]?.name ?: "PID 0x%02X".format(pid)
