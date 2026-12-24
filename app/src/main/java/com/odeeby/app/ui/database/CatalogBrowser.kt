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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import com.odeeby.core.data.vehicle.PidRecord
import com.odeeby.core.data.vehicle.ProfileSummary
import com.odeeby.core.data.vehicle.VehicleModel

/** Brand → model → profile → PID browser and its edit dialogs. */
@Composable
fun CatalogBrowser(state: DatabaseUiState, viewModel: DatabaseViewModel) {
    var adding by remember { mutableStateOf<String?>(null) }
    var editingBrand by remember { mutableStateOf<Brand?>(null) }
    var editingModel by remember { mutableStateOf<VehicleModel?>(null) }
    var editingPid by remember { mutableStateOf<PidRecord?>(null) }
    var deleting by remember { mutableStateOf<PendingDelete?>(null) }
    val selection = state.selection

    when {
        selection.profile != null -> PidList(
            state = state,
            profile = selection.profile,
            viewModel = viewModel,
            onAdd = { adding = "pid" },
            onEdit = { editingPid = it },
            onDelete = { pid -> deleting = PendingDelete(pid.displayName) { viewModel.deletePid(pid, it) } },
        )
        selection.model != null -> ProfileList(
            state = state,
            model = selection.model,
            viewModel = viewModel,
            onAdd = { adding = "profile" },
            onDelete = { profile ->
                deleting = PendingDelete("${profile.title} from ${selection.model.name}") { viewModel.removeProfile(profile, it) }
            },
        )
        selection.brand != null -> ModelList(
            state = state,
            brand = selection.brand,
            viewModel = viewModel,
            onAdd = { adding = "model" },
            onEdit = { editingModel = it },
            onDelete = { model -> deleting = PendingDelete(model.name) { viewModel.deleteModel(model, it) } },
        )
        else -> BrandList(
            state = state,
            viewModel = viewModel,
            onAdd = { adding = "brand" },
            onEdit = { editingBrand = it },
            onDelete = { brand ->
                deleting = PendingDelete("${brand.name} and all its models") { viewModel.deleteBrand(brand, it) }
            },
        )
    }

    EditorDialogs(
        selection = EditorSelection(
            adding = adding,
            editingBrand = editingBrand,
            editingModel = editingModel,
            editingPid = editingPid,
            deleting = deleting,
        ),
        state = state,
        viewModel = viewModel,
        dismiss = {
            adding = null
            editingBrand = null
            editingModel = null
            editingPid = null
            deleting = null
            viewModel.clearMessage()
        },
    )
}

@Composable
private fun BrandList(
    state: DatabaseUiState,
    viewModel: DatabaseViewModel,
    onAdd: () -> Unit,
    onEdit: (Brand) -> Unit,
    onDelete: (Brand) -> Unit,
) {
    LaunchedEffect(state.brandQuery) { viewModel.filterBrands(state.brandQuery) }
    CatalogListFrame(
        spec = CatalogFrameSpec("brands", "Brands", null, "Add brand"),
        listState = rememberLazyListState(),
        query = state.brandQuery,
        actions = CatalogFrameActions(onAdd = onAdd, onQueryChange = viewModel::filterBrands),
    ) {
        items(state.brands, key = { it.id }) { brand ->
            CatalogRow(
                title = brand.name,
                subtitle = "Brand ${brand.id}",
                onClick = { viewModel.selectBrand(brand) },
                onDelete = { onDelete(brand) },
                onEdit = { onEdit(brand) },
            )
        }
    }
}

@Composable
private fun ModelList(
    state: DatabaseUiState,
    brand: Brand,
    viewModel: DatabaseViewModel,
    onAdd: () -> Unit,
    onEdit: (VehicleModel) -> Unit,
    onDelete: (VehicleModel) -> Unit,
) {
    LaunchedEffect(state.modelQuery) { viewModel.filterModels(state.modelQuery) }
    CatalogListFrame(
        spec = CatalogFrameSpec(brand.id, brand.name, viewModel::backToBrands, "Add model"),
        listState = rememberLazyListState(),
        query = state.modelQuery,
        actions = CatalogFrameActions(onAdd = onAdd, onQueryChange = viewModel::filterModels),
    ) {
        items(state.models, key = { it.id }) { model ->
            CatalogRow(
                title = model.name,
                subtitle = "Model ${model.id}",
                onClick = { viewModel.selectModel(model) },
                onDelete = { onDelete(model) },
                onEdit = { onEdit(model) },
            )
        }
    }
}

@Composable
private fun ProfileList(
    state: DatabaseUiState,
    model: VehicleModel,
    viewModel: DatabaseViewModel,
    onAdd: () -> Unit,
    onDelete: (ProfileSummary) -> Unit,
) {
    CatalogListFrame(
        spec = CatalogFrameSpec(model.id, model.name, viewModel::backToModels, "Add profile"),
        listState = rememberLazyListState(),
        query = "",
        actions = CatalogFrameActions(onAdd = onAdd, onQueryChange = null),
    ) {
        items(state.profiles, key = { "${it.shard}/${it.docKey}" }) { profile ->
            CatalogRow(
                title = profile.title,
                subtitle = "${profile.pidCount} PIDs · ${profile.aliases.firstOrNull().orEmpty()}",
                onClick = { viewModel.selectProfile(profile) },
                onDelete = { onDelete(profile) },
            )
        }
        if (state.profiles.isEmpty()) {
            item {
                Text(
                    "No profiles for this model. Add one to start entering PIDs.",
                    style = OdeebyType.caption,
                    color = Odeeby.colors.faint,
                )
            }
        }
    }
}

@Composable
private fun PidList(
    state: DatabaseUiState,
    profile: ProfileSummary,
    viewModel: DatabaseViewModel,
    onAdd: () -> Unit,
    onEdit: (PidRecord) -> Unit,
    onDelete: (PidRecord) -> Unit,
) {
    LaunchedEffect(state.pidQuery) { viewModel.filterPids(state.pidQuery) }
    CatalogListFrame(
        spec = CatalogFrameSpec(profile.docKey, profile.title, viewModel::backToProfiles, "Add PID"),
        listState = rememberLazyListState(),
        query = state.pidQuery,
        actions = CatalogFrameActions(onAdd = onAdd, onQueryChange = viewModel::filterPids),
    ) {
        items(state.pids, key = { it.seq }) { pid ->
            OdeebyCard {
                Text(pid.displayName, style = OdeebyType.cardTitle, color = Odeeby.colors.text)
                Spacer(Modifier.height(3.dp))
                MonoText(
                    text = "${pid.command.orEmpty()} · ${pid.header ?: "default header"}",
                    style = OdeebyType.monoSmall,
                    color = Odeeby.colors.faint,
                )
                Spacer(Modifier.height(Space.snug))
                Row(horizontalArrangement = Arrangement.spacedBy(Space.snug)) {
                    GhostButton(label = "Edit", onClick = { onEdit(pid) }, compact = true)
                    GhostButton(label = "Delete", onClick = { onDelete(pid) }, compact = true, tone = Tone.Danger)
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
    LaunchedEffect(spec.level) { listState.scrollToItem(0) }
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
            GhostButton(label = "Back", onClick = back, icon = OdeebyIcon.Back)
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
    onDelete: () -> Unit,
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
        DeleteButton(title, onDelete)
        OdeebyIconView(OdeebyIcon.Chevron, Odeeby.colors.faint, size = 16.dp, strokeWidth = 2.dp)
    }
}

/** Trash button for a list row; [name] tells a screen reader which row it belongs to. */
@Composable
internal fun DeleteButton(name: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.semantics { contentDescription = "Delete $name" }) {
        OdeebyIconView(OdeebyIcon.Trash, Odeeby.colors.danger, size = 18.dp)
    }
}

/** A deletion waiting for its typed confirmation. [run] calls its argument once the row is gone. */
internal class PendingDelete(val what: String, val run: (onSuccess: () -> Unit) -> Unit)

/** Asks for the word DELETE before running [pending]. */
@Composable
internal fun ConfirmDeleteDialog(pending: PendingDelete, state: DatabaseUiState, dismiss: () -> Unit) {
    CatalogFormDialog(
        "Type DELETE to remove ${pending.what}",
        listOf(FormField("Confirmation")),
        dismiss,
        saving = state.saving,
        errorMessage = state.message,
    ) { values ->
        if (values[0].trim() == "DELETE") pending.run(dismiss) else dismiss()
    }
}

private data class EditorSelection(
    val adding: String?,
    val editingBrand: Brand?,
    val editingModel: VehicleModel?,
    val editingPid: PidRecord?,
    val deleting: PendingDelete?,
)

@Composable
private fun EditorDialogs(
    selection: EditorSelection,
    state: DatabaseUiState,
    viewModel: DatabaseViewModel,
    dismiss: () -> Unit,
) {
    val adding = selection.adding
    val editingBrand = selection.editingBrand
    val editingModel = selection.editingModel
    val editingPid = selection.editingPid
    when (adding) {
        "brand" -> CatalogFormDialog(
            "Add brand",
            listOf(FormField("Brand name")),
            dismiss,
            saving = state.saving,
            errorMessage = state.message,
        ) {
            viewModel.addBrand(it[0]) { dismiss() }
        }
        "model" -> CatalogFormDialog(
            "Add model",
            listOf(FormField("Model name")),
            dismiss,
            saving = state.saving,
            errorMessage = state.message,
        ) {
            viewModel.addModel(it[0]) { dismiss() }
        }
        "profile" -> CatalogFormDialog(
            "Add profile",
            listOf(FormField("Alias (optional; blank generates one)")),
            dismiss,
            saving = state.saving,
            errorMessage = state.message,
        ) {
            viewModel.addProfile(it[0]) { dismiss() }
        }
        "pid" -> PidEditorDialog(null, dismiss, state.saving, state.message) {
            viewModel.savePid(null, it) { dismiss() }
        }
    }
    editingBrand?.let { brand ->
        CatalogFormDialog(
            "Rename brand",
            listOf(FormField("Brand name", brand.name)),
            dismiss,
            saving = state.saving,
            errorMessage = state.message,
        ) {
            viewModel.renameBrand(brand, it[0]) { dismiss() }
        }
    }
    editingModel?.let { model ->
        CatalogFormDialog(
            "Rename model",
            listOf(FormField("Model name", model.name)),
            dismiss,
            saving = state.saving,
            errorMessage = state.message,
        ) {
            viewModel.renameModel(model, it[0]) { dismiss() }
        }
    }
    editingPid?.let { pid ->
        PidEditorDialog(pid, dismiss, state.saving, state.message) {
            viewModel.savePid(pid, it) { dismiss() }
        }
    }
    selection.deleting?.let { ConfirmDeleteDialog(it, state, dismiss) }
}

@Composable
private fun PidEditorDialog(
    record: PidRecord?,
    onDismiss: () -> Unit,
    saving: Boolean,
    errorMessage: String?,
    onSave: (PidForm) -> Unit,
) {
    val form = record?.let(PidForm::from) ?: PidForm()
    var cleared by remember(record) { mutableStateOf(setOf<PidNumericField>()) }
    val fields = listOf(
        FormField("Command (required)", form.command),
        FormField("Name (required)", form.name),
        FormField("Short name", form.shortName),
        FormField("Header", form.header),
        FormField("Unit code", form.unitCode, clearable = true),
        FormField("Multiplier", form.multiplier, clearable = true),
        FormField("Divisor", form.divisor, clearable = true),
        FormField("Offset", form.offset, clearable = true),
        FormField("Minimum", form.minimum, clearable = true),
        FormField("Maximum", form.maximum, clearable = true),
    )
    CatalogFormDialog(
        title = if (record == null) "Add PID" else "Edit PID",
        fields = fields,
        onDismiss = onDismiss,
        saving = saving,
        errorMessage = errorMessage,
        onClearField = { index ->
            when (index) {
                4 -> cleared = cleared + PidNumericField.UNIT
                5 -> cleared = cleared + PidNumericField.MULTIPLIER
                6 -> cleared = cleared + PidNumericField.DIVISOR
                7 -> cleared = cleared + PidNumericField.OFFSET
                8 -> cleared = cleared + PidNumericField.MINIMUM
                9 -> cleared = cleared + PidNumericField.MAXIMUM
            }
        },
    ) { values ->
        onSave(
            PidForm(
                command = values[0],
                name = values[1],
                shortName = values[2],
                header = values[3],
                unitCode = values[4],
                multiplier = values[5],
                divisor = values[6],
                offset = values[7],
                minimum = values[8],
                maximum = values[9],
                clearFields = cleared,
            ),
        )
    }
}
