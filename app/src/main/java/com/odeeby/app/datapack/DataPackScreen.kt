package com.odeeby.app.datapack

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.odeeby.app.ui.components.GhostButton
import com.odeeby.app.ui.components.MeterBar
import com.odeeby.app.ui.components.MonoText
import com.odeeby.app.ui.components.OdeebyCard
import com.odeeby.app.ui.components.PrimaryButton
import com.odeeby.app.ui.components.SectionLabel
import com.odeeby.app.ui.components.Tone
import com.odeeby.app.ui.theme.Odeeby
import com.odeeby.app.ui.theme.OdeebyType
import com.odeeby.app.ui.theme.Space
import com.odeeby.core.obd.PidDefinition

/** Imports, exports and exercises manufacturer packs without any cloud service. */
@Composable
fun DataPackScreen(
    connected: Boolean,
    modifier: Modifier = Modifier,
    viewModel: DataPackViewModel = viewModel(),
) {
    val context = LocalContext.current
    val active by viewModel.active.collectAsStateWithLifecycle()
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::import)
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val raw = viewModel.exportActive()
        if (uri != null && raw != null) {
            context.contentResolver.openOutputStream(uri)?.use { output -> output.write(raw.toByteArray()) }
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = Space.gutter, end = Space.gutter, bottom = Space.section),
        verticalArrangement = Arrangement.spacedBy(Space.card),
    ) {
        item {
            OdeebyCard {
                SectionLabel("Manufacturer data packs")
                Spacer(Modifier.height(Space.snug))
                Text(
                    active?.let { "${it.displayName ?: it.id} · ${it.version}" }
                        ?: "Import a JSON pack to decode manufacturer PIDs and DTCs offline.",
                    style = OdeebyType.caption,
                    color = Odeeby.colors.dim,
                )
                Spacer(Modifier.height(Space.card))
                Row(horizontalArrangement = Arrangement.spacedBy(Space.snug)) {
                    PrimaryButton(
                        label = "Import JSON",
                        onClick = { importLauncher.launch(arrayOf("application/json", "text/plain")) },
                        modifier = Modifier.weight(1f),
                    )
                    GhostButton(
                        label = "Export",
                        onClick = { exportLauncher.launch("${active?.id ?: "data-pack"}.json") },
                        enabled = active != null,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (active != null) {
                    Spacer(Modifier.height(Space.snug))
                    GhostButton(label = "Delete active pack", onClick = viewModel::deleteActive)
                }
            }
        }
        ui.message?.let { message ->
            item {
                Text(message, style = OdeebyType.caption, color = Odeeby.colors.danger)
            }
        }
        val pack = active
        if (pack == null) {
            item {
                Text(
                    "Packs are validated before storage. Provenance stays attached to every definition.",
                    style = OdeebyType.caption,
                    color = Odeeby.colors.faint,
                )
            }
        } else {
            item {
                Text(
                    "${pack.brand ?: "Generic"} · ${pack.provenance.source} · ${pack.provenance.license} · " +
                        "${pack.provenance.verification}",
                    style = OdeebyType.caption,
                    color = Odeeby.colors.faint,
                )
            }
            if (pack.pids.isNotEmpty()) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.snug)) {
                        if (ui.running) {
                            PrimaryButton(
                                label = "Stop guided test",
                                onClick = viewModel::stopGuidedTest,
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            PrimaryButton(
                                label = "Run guided test",
                                onClick = viewModel::runGuidedTest,
                                enabled = connected && !ui.busy,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    if (ui.running) {
                        Spacer(Modifier.height(Space.snug))
                        MeterBar(
                            fraction = ui.progress.second.takeIf { it > 0 }?.let { ui.progress.first.toFloat() / it } ?: 0f,
                            tone = Tone.Accent,
                            height = 6.dp,
                        )
                    }
                }
                item { SectionLabel("Data-pack PIDs") }
                items(pack.pids, key = { it.id }) { definition ->
                    PidCard(
                        definition = definition,
                        result = ui.results[definition.id],
                        enabled = connected && !ui.busy,
                        onRead = { viewModel.read(definition) },
                    )
                }
            }
            if (pack.dtcs.isNotEmpty()) {
                item { SectionLabel("Data-pack DTCs") }
                items(pack.dtcs, key = { it.code }) { dtc ->
                    OdeebyCard {
                        MonoText(dtc.code, color = Odeeby.colors.primary)
                        Text(dtc.description, style = OdeebyType.body, color = Odeeby.colors.text)
                    }
                }
            }
        }
    }
}

@Composable
private fun PidCard(
    definition: PidDefinition,
    result: String?,
    enabled: Boolean,
    onRead: () -> Unit,
) {
    OdeebyCard {
        Text(definition.name, style = OdeebyType.cardTitle, color = Odeeby.colors.text)
        Spacer(Modifier.height(3.dp))
        MonoText(
            text = "${definition.mode}:${definition.pid} · ${definition.formula} · ${definition.unit ?: "raw"}",
            color = Odeeby.colors.faint,
            style = OdeebyType.monoSmall,
        )
        Spacer(Modifier.height(Space.snug))
        Row(horizontalArrangement = Arrangement.spacedBy(Space.snug)) {
            PrimaryButton(label = "Read", onClick = onRead, enabled = enabled, compact = true)
            result?.let {
                Text(it, style = OdeebyType.caption, color = Odeeby.colors.text)
            }
        }
    }
}
