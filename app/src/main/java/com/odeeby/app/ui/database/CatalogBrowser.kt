package com.odeeby.app.ui.database

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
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
    var deletingPid by remember { mutableStateOf<PidRecord?>(null) }
    val selection = state.selection

    when {
        selection.profile != null -> PidList(
            state = state,
            profile = selection.profile,
            viewModel = viewModel,
            onAdd = { adding = "pid" },
            onEdit = { editingPid = it },
            onDelete = { deletingPid = it },
        )
        selection.model != null -> ProfileList(
            state = state,
            model = selection.model,
            viewModel = viewModel,
            onAdd = { adding = "profile" },
        )
        selection.brand != null -> ModelList(
            state = state,
            brand = selection.brand,
            viewModel = viewModel,
            onAdd = { adding = "model" },
            onEdit = { editingModel = it },
        )
        else -> BrandList(
            state = state,
            viewModel = viewModel,
            onAdd = { adding = "brand" },
            onEdit = { editingBrand = it },
        )
    }

    EditorDialogs(
        adding = adding,
        editingBrand = editingBrand,
        editingModel = editingModel,
        editingPid = editingPid,
        deletingPid = deletingPid,
        viewModel = viewModel,
        dismiss = {
            adding = null
            editingBrand = null
            editingModel = null
            editingPid = null
            deletingPid = null
        },
    )
}

@Composable
private fun BrandList(
    state: DatabaseUiState,
    viewModel: DatabaseViewModel,
    onAdd: () -> Unit,
    onEdit: (Brand) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    LaunchedEffect(query) { viewModel.filterBrands(query) }
    CatalogListFrame("Brands", null, "Add brand", onAdd, query, { query = it }) {
        items(state.brands, key = { it.id }) { brand ->
            CatalogRow(brand.name, "Brand ${brand.id}", { viewModel.selectBrand(brand) }) {
                onEdit(brand)
            }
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
) {
    var query by remember { mutableStateOf("") }
    LaunchedEffect(query) { viewModel.filterModels(query) }
    CatalogListFrame(brand.name, viewModel::backToBrands, "Add model", onAdd, query, { query = it }) {
        items(state.models, key = { it.id }) { model ->
            CatalogRow(model.name, "Model ${model.id}", { viewModel.selectModel(model) }) {
                onEdit(model)
            }
        }
    }
}

@Composable
private fun ProfileList(
    state: DatabaseUiState,
    model: VehicleModel,
    viewModel: DatabaseViewModel,
    onAdd: () -> Unit,
) {
    CatalogListFrame(model.name, viewModel::backToModels, "Add profile", onAdd, "", null) {
        items(state.profiles, key = { "${it.shard}/${it.docKey}" }) { profile ->
            CatalogRow(
                profile.title,
                "${profile.pidCount} PIDs · ${profile.aliases.firstOrNull().orEmpty()}",
                { viewModel.selectProfile(profile) },
            )
        }
        if (state.profiles.isEmpty()) {
            item { Text("No profiles for this model. Add one to start entering PIDs.") }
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
    var query by remember { mutableStateOf("") }
    LaunchedEffect(query) { viewModel.filterPids(query) }
    CatalogListFrame(profile.title, viewModel::backToProfiles, "Add PID", onAdd, query, { query = it }) {
        items(state.pids, key = { it.seq }) { pid ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(pid.displayName, style = MaterialTheme.typography.titleSmall)
                    Text(
                        "${pid.command.orEmpty()} · ${pid.header ?: "default header"}",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { onEdit(pid) }) { Text("Edit") }
                        TextButton(onClick = { onDelete(pid) }) { Text("Delete") }
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogListFrame(
    title: String,
    onBack: (() -> Unit)?,
    addLabel: String,
    onAdd: () -> Unit,
    query: String,
    onQueryChange: ((String) -> Unit)?,
    content: LazyListScope.() -> Unit,
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            onBack?.let { TextButton(onClick = it) { Text("Back") } }
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = onAdd) { Text(addLabel) }
        }
        if (onQueryChange != null) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                label = { Text("Filter") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

@Composable
private fun CatalogRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    onEdit: (() -> Unit)? = null,
) {
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodySmall)
            }
            onEdit?.let { TextButton(onClick = it) { Text("Rename") } }
        }
    }
}

@Composable
private fun EditorDialogs(
    adding: String?,
    editingBrand: Brand?,
    editingModel: VehicleModel?,
    editingPid: PidRecord?,
    deletingPid: PidRecord?,
    viewModel: DatabaseViewModel,
    dismiss: () -> Unit,
) {
    when (adding) {
        "brand" -> CatalogFormDialog("Add brand", listOf(FormField("Brand name")), dismiss) {
            viewModel.addBrand(it[0])
            dismiss()
        }
        "model" -> CatalogFormDialog("Add model", listOf(FormField("Model name")), dismiss) {
            viewModel.addModel(it[0])
            dismiss()
        }
        "profile" -> CatalogFormDialog(
            "Add profile",
            listOf(FormField("Alias (optional; blank generates one)")),
            dismiss,
        ) {
            viewModel.addProfile(it[0])
            dismiss()
        }
        "pid" -> PidEditorDialog(null, dismiss) {
            viewModel.savePid(null, it)
            dismiss()
        }
    }
    editingBrand?.let { brand ->
        CatalogFormDialog("Rename brand", listOf(FormField("Brand name", brand.name)), dismiss) {
            viewModel.renameBrand(brand, it[0])
            dismiss()
        }
    }
    editingModel?.let { model ->
        CatalogFormDialog("Rename model", listOf(FormField("Model name", model.name)), dismiss) {
            viewModel.renameModel(model, it[0])
            dismiss()
        }
    }
    editingPid?.let { pid ->
        PidEditorDialog(pid, dismiss) {
            viewModel.savePid(pid, it)
            dismiss()
        }
    }
    deletingPid?.let { pid ->
        CatalogFormDialog("Type DELETE to remove ${pid.displayName}", listOf(FormField("Confirmation")), dismiss) {
            if (it[0] == "DELETE") viewModel.deletePid(pid)
            dismiss()
        }
    }
}

@Composable
private fun PidEditorDialog(record: PidRecord?, onDismiss: () -> Unit, onSave: (PidForm) -> Unit) {
    val form = record?.let(PidForm::from) ?: PidForm()
    val fields = listOf(
        FormField("Command (required)", form.command),
        FormField("Name (required)", form.name),
        FormField("Short name", form.shortName),
        FormField("Header", form.header),
        FormField("Unit code", form.unitCode),
        FormField("Multiplier", form.multiplier),
        FormField("Divisor", form.divisor),
        FormField("Offset", form.offset),
        FormField("Minimum", form.minimum),
        FormField("Maximum", form.maximum),
    )
    CatalogFormDialog(if (record == null) "Add PID" else "Edit PID", fields, onDismiss) { values ->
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
            ),
        )
    }
}
