package com.odeeby.app.ui.database

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.odeeby.app.datapack.DataPackScreen
import com.odeeby.app.ui.components.GhostButton
import com.odeeby.app.ui.components.MonoText
import com.odeeby.app.ui.components.OdeebyCard
import com.odeeby.app.ui.components.OdeebyIcon
import com.odeeby.app.ui.components.OdeebyIconView
import com.odeeby.app.ui.components.OdeebyListCard
import com.odeeby.app.ui.components.PrimaryButton
import com.odeeby.app.ui.components.SectionLabel
import com.odeeby.app.ui.theme.Corners
import com.odeeby.app.ui.theme.Odeeby
import com.odeeby.app.ui.theme.OdeebyType
import com.odeeby.app.ui.theme.Space
import com.odeeby.core.data.vehicle.DtcRecord

private enum class DatabaseTab(val label: String) { CATALOG("Catalog"), DTC("DTC lookup"), PACKS("Data packs") }

/**
 * Offline catalog browser/editor and trouble-code lookup.
 *
 * These tabs answer questions the app can answer with no car and no network:
 * "what does P0301 mean here" and "what PIDs does this model use". The catalog
 * is editable in place, so the browser is also the editor.
 */
@Composable
fun DatabaseScreen(
    modifier: Modifier = Modifier,
    viewModel: DatabaseViewModel = viewModel(),
    connected: Boolean = false,
) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    var tab by remember { mutableStateOf(DatabaseTab.CATALOG) }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Space.gutter, vertical = Space.snug),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = Odeeby.colors.primary,
                )
                Spacer(Modifier.width(Space.snug))
            }
            state.stats?.let {
                Text(
                    "${it.brands} brands · ${it.models} models · ${it.pids} PIDs · ${it.dtcCodes} DTCs",
                    style = OdeebyType.micro,
                    color = Odeeby.colors.faint,
                )
            }
        }
        SegmentedTabs(current = tab, onSelect = { tab = it })
        state.message?.let { message ->
            Text(
                message,
                color = Odeeby.colors.danger,
                style = OdeebyType.caption,
                modifier = Modifier.padding(horizontal = Space.gutter, vertical = 6.dp),
            )
        }
        Box(modifier = Modifier.weight(1f)) {
            when (tab) {
                DatabaseTab.CATALOG -> CatalogBrowser(state = state, viewModel = viewModel)
                DatabaseTab.DTC -> DtcLookupPanel(state = state, viewModel = viewModel)
                DatabaseTab.PACKS -> DataPackScreen(connected = connected)
            }
        }
    }
}

/** Segmented control with a single selected pill. */
@Composable
private fun SegmentedTabs(current: DatabaseTab, onSelect: (DatabaseTab) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Space.gutter, vertical = Space.card)
            .clip(RoundedCornerShape(Corners.pill))
            .background(Odeeby.colors.surfaceRaised)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        DatabaseTab.entries.forEach { entry ->
            val selected = entry == current
            val background by animateColorAsState(
                targetValue = if (selected) Odeeby.colors.surface else androidx.compose.ui.graphics.Color.Transparent,
                label = "segment",
            )
            val content by animateColorAsState(
                targetValue = if (selected) Odeeby.colors.text else Odeeby.colors.dim,
                label = "segmentText",
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(Corners.pill))
                    .background(background)
                    .clickable { onSelect(entry) }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    entry.label,
                    style = OdeebyType.button.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium),
                    color = content,
                )
            }
        }
    }
}

@Composable
private fun DtcLookupPanel(state: DatabaseUiState, viewModel: DatabaseViewModel) {
    var code by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<PendingDelete?>(null) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = Space.gutter, end = Space.gutter, bottom = Space.section),
        verticalArrangement = Arrangement.spacedBy(Space.card),
    ) {
        item {
            OdeebyCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("Look up a code", modifier = Modifier.weight(1f))
                    if (state.selection.brand != null) {
                        GhostButton(
                            label = "Back to brands",
                            onClick = { viewModel.backToBrands() },
                            compact = true,
                        )
                    }
                }
                Row(
                    modifier = Modifier.padding(top = Space.snug),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Space.snug),
                ) {
                    DtcField(
                        value = code,
                        onValueChange = { code = it.uppercase() },
                        placeholder = "P0301",
                        modifier = Modifier.weight(1f),
                    )
                    PrimaryButton(
                        label = "Look up",
                        onClick = { viewModel.findDtc(code) },
                        enabled = code.isNotBlank(),
                        compact = true,
                    )
                }
                Spacer(Modifier.height(Space.snug))
                Row(horizontalArrangement = Arrangement.spacedBy(Space.snug)) {
                    GhostButton(
                        label = "Add a description",
                        onClick = { adding = true },
                        icon = OdeebyIcon.Plus,
                        compact = true,
                    )
                }
            }
        }

        if (state.dtcResults.isEmpty()) {
            item {
                OdeebyCard {
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.card)) {
                        OdeebyIconView(OdeebyIcon.Database, Odeeby.colors.faint, size = 17.dp)
                        Text(
                            if (state.dtcQuery == null) {
                                "Enter a code to see every bundled description. Add a source and description when one is missing."
                            } else {
                                "No descriptions found for ${state.dtcQuery}. Add one if it is missing."
                            },
                            style = OdeebyType.caption,
                            color = Odeeby.colors.faint,
                        )
                    }
                }
            }
        } else {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("${state.dtcResults.size} descriptions", modifier = Modifier.weight(1f))
                    MonoText(
                        text = state.dtcQuery.orEmpty(),
                        style = OdeebyType.monoSmall,
                        color = Odeeby.colors.primary,
                    )
                }
            }
            items(state.dtcResults, key = { "${it.source}:${it.seq}" }) { result ->
                DtcResultCard(result) {
                    deleting = PendingDelete("the ${result.source} description of ${result.code}") { viewModel.deleteDtc(result, it) }
                }
            }
        }
    }
    if (adding) {
        AddDtcDialog(code = code, state = state, viewModel = viewModel) { added ->
            if (added != null) code = added
            adding = false
            viewModel.clearMessage()
        }
    }
    deleting?.let { pending ->
        ConfirmDeleteDialog(pending, state) {
            deleting = null
            viewModel.clearMessage()
        }
    }
}

/** [onClose] receives the code that was saved, or null when the user cancelled. */
@Composable
private fun AddDtcDialog(code: String, state: DatabaseUiState, viewModel: DatabaseViewModel, onClose: (String?) -> Unit) {
    CatalogFormDialog(
        "Add DTC description",
        listOf(FormField("Source", "CUSTOM"), FormField("Code", code), FormField("Description")),
        onDismiss = { onClose(null) },
        saving = state.saving,
        errorMessage = state.message,
    ) { values ->
        viewModel.addDtc(values[0], values[1], values[2]) { onClose(values[1]) }
    }
}

@Composable
private fun DtcResultCard(result: DtcRecord, onDelete: () -> Unit) {
    OdeebyListCard {
        Column(Modifier.padding(Space.body)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MonoText(
                    text = result.code,
                    style = OdeebyType.mono.copy(fontWeight = FontWeight.Bold),
                    color = Odeeby.colors.primary,
                )
                Spacer(Modifier.width(Space.snug))
                Text(
                    result.source,
                    style = OdeebyType.micro,
                    color = Odeeby.colors.faint,
                    modifier = Modifier.weight(1f),
                )
                DeleteButton("${result.source} ${result.code}", onDelete)
            }
            Spacer(Modifier.height(4.dp))
            Text(result.description, style = OdeebyType.body, color = Odeeby.colors.text)
        }
    }
}

@Composable
private fun DtcField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    BasicField(value = value, onValueChange = onValueChange, placeholder = placeholder, modifier = modifier)
}

@Composable
private fun BasicField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        modifier = modifier
            .clip(RoundedCornerShape(Corners.pill))
            .background(Odeeby.colors.surfaceRaised)
            .padding(horizontal = Space.body, vertical = 12.dp),
        textStyle = OdeebyType.mono.copy(color = Odeeby.colors.text),
        cursorBrush = SolidColor(Odeeby.colors.primary),
        decorationBox = { inner ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    Text(placeholder, style = OdeebyType.mono, color = Odeeby.colors.faint)
                }
                inner()
            }
        },
    )
}
