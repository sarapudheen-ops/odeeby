package com.odeeby.app.ui.database

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import com.odeeby.app.ui.components.GhostButton
import com.odeeby.app.ui.components.MonoText
import com.odeeby.app.ui.components.OdeebyCard
import com.odeeby.app.ui.components.OdeebyIcon
import com.odeeby.app.ui.components.OdeebyIconView
import com.odeeby.app.ui.components.PrimaryButton
import com.odeeby.app.ui.components.SectionLabel
import com.odeeby.app.ui.components.Tone
import com.odeeby.app.ui.theme.Corners
import com.odeeby.app.ui.theme.Odeeby
import com.odeeby.app.ui.theme.OdeebyType
import com.odeeby.app.ui.theme.Space
import com.odeeby.core.data.vehicle.Brand
import com.odeeby.core.data.vehicle.ProfileSummary
import com.odeeby.core.data.vehicle.VehicleModel

/** Brand → model → profile → PID. Edits are always scoped to the displayed selection. */
@Composable
fun CatalogBrowser(state: CatalogPage, controller: DatabaseController) {
    val (brand, model, profile) = state.selection
    when {
        model != null && profile != null -> PidList(state, model, profile, controller)
        model != null -> ProfileList(state, model, controller)
        brand != null -> ModelList(state, brand, controller)
        else -> BrandList(state, controller)
    }
}

@Composable
private fun BrandList(state: CatalogPage, controller: DatabaseController) {
    CatalogListFrame(
        spec = CatalogFrameSpec("brands", "Brands", null, "Add brand"),
        listState = rememberLazyListState(),
        query = state.filters.brands,
        actions = CatalogFrameActions({ controller.open(CatalogEditor.BrandName()) }, controller::filterBrands),
    ) {
        items(state.brands, key = { it.id }) { brand ->
            CatalogRow(brand.name, "Brand ${brand.id}", { controller.selectBrand(brand) }) {
                controller.open(CatalogEditor.BrandName(brand))
            }
        }
    }
}

@Composable
private fun ModelList(state: CatalogPage, brand: Brand, controller: DatabaseController) {
    CatalogListFrame(
        spec = CatalogFrameSpec(brand.id, brand.name, controller::backToBrands, "Add model"),
        listState = rememberLazyListState(),
        query = state.filters.models,
        actions = CatalogFrameActions({ controller.open(CatalogEditor.ModelName(brand)) }, controller::filterModels),
    ) {
        items(state.models, key = { it.id }) { model ->
            CatalogRow(model.name, "Model ${model.id}", { controller.selectModel(model) }) {
                controller.open(CatalogEditor.ModelName(brand, model))
            }
        }
    }
}

@Composable
private fun ProfileList(state: CatalogPage, model: VehicleModel, controller: DatabaseController) {
    CatalogListFrame(
        spec = CatalogFrameSpec(model.id, model.name, controller::backToModels, "Add profile"),
        listState = rememberLazyListState(),
        query = "",
        actions = CatalogFrameActions({ controller.open(CatalogEditor.Profile(model)) }, null),
    ) {
        items(state.profiles, key = { "${it.shard}/${it.docKey}" }) { profile ->
            val count = if (profile.pidCount == 0) "No PID definitions" else "${profile.pidCount} PIDs"
            CatalogRow(
                profile.title,
                "$count · ${profile.aliases.firstOrNull().orEmpty()}",
                { controller.selectProfile(profile) },
            )
        }
        if (state.profiles.isEmpty() && !state.loading) {
            item {
                Text(
                    "No profiles for this model. Add one to start entering PIDs.",
                    style = OdeebyType.caption,
                    color = Odeeby.colors.dim,
                )
            }
        }
    }
}

@Composable
private fun PidList(state: CatalogPage, model: VehicleModel, profile: ProfileSummary, controller: DatabaseController) {
    val addLabel = if (profile.editable) "Add PID" else "Make copy"
    val add = {
        val action = if (profile.editable) CatalogEditor.Pid(profile) else CatalogEditor.Profile(model, profile)
        controller.open(action)
    }
    CatalogListFrame(
        spec = CatalogFrameSpec(profile.title, profile.title, controller::backToProfiles, addLabel),
        listState = rememberLazyListState(),
        query = state.filters.pids,
        actions = CatalogFrameActions(add, controller::filterPids),
    ) {
        item {
            val note = if (profile.editable) {
                "Workshop profile for ${model.name}. Changes here do not change the live dashboard."
            } else {
                "Read-only reference. Make a copy to edit PIDs for ${model.name} without changing other vehicles."
            }
            Text(note, style = OdeebyType.caption, color = Odeeby.colors.dim)
        }
        if (state.pids.isEmpty() && !state.loading) {
            item {
                val text = if (state.filters.pids.isBlank()) "No PID definitions in this profile." else "No matching PIDs."
                Text(text, style = OdeebyType.caption, color = Odeeby.colors.dim)
            }
        }
        items(state.pids, key = { "${it.shard}/${it.docKey}/${it.seq}" }) { pid ->
            OdeebyCard {
                Text(pid.displayName, style = OdeebyType.cardTitle, color = Odeeby.colors.text)
                Spacer(Modifier.height(3.dp))
                MonoText(
                    text = "${pid.command?.ifBlank { null } ?: "no command"} · ${pid.header ?: "default header"}",
                    style = OdeebyType.monoSmall,
                    color = Odeeby.colors.dim,
                )
                if (profile.editable) {
                    Spacer(Modifier.height(Space.snug))
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.snug)) {
                        GhostButton(label = "Edit", onClick = { controller.open(CatalogEditor.Pid(profile, pid)) }, compact = true)
                        GhostButton(
                            label = "Delete",
                            onClick = { controller.open(CatalogEditor.Delete(profile, pid)) },
                            compact = true,
                            tone = Tone.Danger,
                        )
                    }
                }
            }
        }
    }
}

/** Everything the list frame needs that is not per-level. */
private data class CatalogFrameSpec(
    val level: Any,
    val title: String,
    val onBack: (() -> Unit)?,
    val addLabel: String,
)

/** The two things the frame can ask for. */
private data class CatalogFrameActions(
    val onAdd: () -> Unit,
    val onQueryChange: ((String) -> Unit)?,
)

@Composable
private fun CatalogListFrame(
    spec: CatalogFrameSpec,
    listState: LazyListState,
    query: String,
    actions: CatalogFrameActions,
    content: LazyListScope.() -> Unit,
) {
    // One scroll state per level: drilling into a model must not leave the
    // brand list scrolled halfway down when you come back to it.
    LaunchedEffect(spec.level, query) { listState.scrollToItem(0) }
    Column(Modifier.fillMaxSize()) {
        CatalogFrameHeader(spec = spec, actions = actions)
        if (actions.onQueryChange != null) {
            CatalogFilterField(query = query, onQueryChange = actions.onQueryChange)
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            state = listState,
            contentPadding = PaddingValues(
                start = Space.gutter,
                end = Space.gutter,
                bottom = Space.section,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

@Composable
private fun CatalogFrameHeader(spec: CatalogFrameSpec, actions: CatalogFrameActions) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Space.gutter, vertical = Space.snug),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.snug),
    ) {
        spec.onBack?.let { back ->
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(Corners.pill))
                    .clickable(onClick = back)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OdeebyIconView(OdeebyIcon.Back, Odeeby.colors.primary, size = 14.dp, strokeWidth = 2.2.dp)
                Spacer(Modifier.width(2.dp))
                Text("Back", style = OdeebyType.micro, color = Odeeby.colors.primary)
            }
        }
        SectionLabel(spec.title, modifier = Modifier.weight(1f))
        PrimaryButton(label = spec.addLabel, onClick = actions.onAdd, icon = OdeebyIcon.Plus, compact = true)
    }
}

@Composable
private fun CatalogFilterField(query: String, onQueryChange: (String) -> Unit) {
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Space.gutter)
            .padding(bottom = Space.card)
            .clip(RoundedCornerShape(Corners.pill))
            .background(Odeeby.colors.surfaceRaised)
            .padding(horizontal = Space.body, vertical = 11.dp),
        textStyle = OdeebyType.body.copy(color = Odeeby.colors.text),
        cursorBrush = SolidColor(Odeeby.colors.primary),
        decorationBox = { inner ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Text("Filter", style = OdeebyType.body, color = Odeeby.colors.faint)
                }
                inner()
            }
        },
    )
}

@Composable
private fun CatalogRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    onEdit: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Corners.card))
            .background(Odeeby.colors.surface)
            .border(1.dp, Odeeby.colors.outline, RoundedCornerShape(Corners.card))
            .clickable(onClick = onClick)
            .padding(horizontal = Space.body, vertical = Space.card),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = OdeebyType.cardTitle, color = Odeeby.colors.text)
            if (subtitle.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, style = OdeebyType.micro, color = Odeeby.colors.faint)
            }
        }
        onEdit?.let {
            GhostButton(label = "Rename", onClick = it, compact = true, tone = Tone.Neutral)
        }
        Spacer(Modifier.width(Space.snug))
        OdeebyIconView(OdeebyIcon.Chevron, Odeeby.colors.faint, size = 16.dp, strokeWidth = 2.dp)
    }
}
