package com.odeeby.app.ui.database

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.odeeby.app.ui.components.GhostButton
import com.odeeby.app.ui.components.MonoText
import com.odeeby.app.ui.components.OdeebyCard
import com.odeeby.app.ui.components.OdeebyIcon
import com.odeeby.app.ui.components.OdeebyListCard
import com.odeeby.app.ui.components.PrimaryButton
import com.odeeby.app.ui.components.SectionLabel
import com.odeeby.app.ui.theme.Corners
import com.odeeby.app.ui.theme.Odeeby
import com.odeeby.app.ui.theme.OdeebyType
import com.odeeby.app.ui.theme.Space
import com.odeeby.core.data.vehicle.DtcRecord

private enum class DatabaseTab(val label: String) { CATALOG("Catalog"), DTC("DTC lookup"), BACKUP("Backup") }

/**
 * Offline catalog browser/editor, trouble-code lookup and workshop backups.
 *
 * The catalog answers questions that need no car and no network:
 * "what does P0301 mean here" and "what PIDs does this model use". The catalog
 * supports workshop copies so shared bundled records remain unchanged.
 */
@Composable
fun DatabaseScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: DatabaseViewModel = viewModel(),
) {
    val controller = viewModel.controller
    val state by controller.ui.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(DatabaseTab.CATALOG) }
    BackHandler(enabled = state.editor == null) {
        val selection = state.page.selection
        when {
            tab != DatabaseTab.CATALOG -> tab = DatabaseTab.CATALOG
            selection.profile != null -> controller.backToProfiles()
            selection.model != null -> controller.backToModels()
            selection.brand != null -> controller.backToBrands()
            else -> onBack()
        }
    }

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
                    "${it.brands} brands · ${it.models} models · ${it.pids} PIDs · ${it.dtcCodes} descriptions",
                    style = OdeebyType.micro,
                    color = Odeeby.colors.faint,
                )
            }
        }
        SegmentedTabs(current = tab, onSelect = { tab = it })
        state.message?.let { message ->
            Row(Modifier.padding(horizontal = Space.gutter), verticalAlignment = Alignment.CenterVertically) {
                Text(message, color = Odeeby.colors.danger, style = OdeebyType.caption, modifier = Modifier.weight(1f))
                GhostButton("Retry", onClick = controller::refresh, compact = true)
            }
        }
        Box(modifier = Modifier.weight(1f)) {
            when (tab) {
                DatabaseTab.CATALOG -> CatalogBrowser(state.page, controller)
                DatabaseTab.BACKUP -> WorkshopBackupPanel(state, controller)
                DatabaseTab.DTC -> DtcLookupPanel(
                    lookup = state.lookup,
                    onDraft = controller::draft,
                    onLookup = controller::findDtc,
                    onAdd = { controller.open(CatalogEditor.Description(state.lookup.draft)) },
                    onBrands = {
                        controller.backToBrands()
                        tab = DatabaseTab.CATALOG
                    },
                )
            }
        }
    }
    state.backup.pending?.let { reviewed ->
        RestoreDialog(reviewed.editCount, onConfirm = { controller.restoreBackup(reviewed) }, onCancel = controller::dismissBackup)
    }
    state.editor?.let { editor ->
        CatalogFormDialog(
            editor,
            state.formValues,
            state.saving,
            state.formError,
            onChange = controller::change,
            onDismiss = controller::dismiss,
            onConfirm = { controller.save(editor) },
        )
    }
}

/** Database sections with a single selected pill. */
@Composable
private fun SegmentedTabs(current: DatabaseTab, onSelect: (DatabaseTab) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Space.gutter, vertical = Space.card)
            .clip(RoundedCornerShape(Corners.pill))
            .background(Odeeby.colors.surfaceRaised)
            .selectableGroup()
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
                    .selectable(selected = selected, role = Role.Tab, onClick = { onSelect(entry) })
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
internal fun DtcLookupPanel(
    lookup: DtcLookup,
    onDraft: (String) -> Unit,
    onLookup: (String) -> Unit,
    onAdd: () -> Unit,
    onBrands: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = Space.gutter, end = Space.gutter, bottom = Space.section),
        verticalArrangement = Arrangement.spacedBy(Space.card),
    ) {
        item {
            OdeebyCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("Look up a code", modifier = Modifier.weight(1f))
                    Text(
                        "Back to brands",
                        style = OdeebyType.micro,
                        color = Odeeby.colors.primary,
                        modifier = Modifier.clip(RoundedCornerShape(Corners.pill))
                            .clickable(onClick = onBrands)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                Row(
                    modifier = Modifier.padding(top = Space.snug),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Space.snug),
                ) {
                    BasicField(lookup.draft, onDraft, "P0301", Modifier.weight(1f))
                    PrimaryButton(label = "Look up", onClick = { onLookup(lookup.draft) }, compact = true)
                }
                Spacer(Modifier.height(Space.snug))
                GhostButton(label = "Add a description", onClick = onAdd, icon = OdeebyIcon.Plus, compact = true)
            }
        }
        val note = when {
            lookup.problem != null -> lookup.problem
            lookup.loading -> "Looking up ${lookup.submitted}…"
            lookup.submitted == null -> "Enter a code to see every description. Add a source and description when one is missing."
            lookup.results.isEmpty() -> "No descriptions found for ${lookup.submitted}."
            else -> null
        }
        if (note != null) {
            item {
                OdeebyCard {
                    Text(note, style = OdeebyType.caption, color = if (lookup.problem == null) Odeeby.colors.dim else Odeeby.colors.danger)
                }
            }
        } else {
            item {
                val count = lookup.results.size
                val label = if (count == 1) "description" else "descriptions"
                SectionLabel("$count $label for ${lookup.submitted}")
            }
            items(lookup.results, key = { "${it.source}:${it.seq}" }) { result -> DtcResultCard(result) }
        }
    }
}

@Composable
private fun DtcResultCard(result: DtcRecord) {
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
            }
            Spacer(Modifier.height(4.dp))
            Text(result.description.ifBlank { "Description unavailable" }, style = OdeebyType.body, color = Odeeby.colors.text)
        }
    }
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
