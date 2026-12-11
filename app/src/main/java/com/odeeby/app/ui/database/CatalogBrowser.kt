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
import androidx.compose.foundation.lazy.LazyRow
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
import com.odeeby.core.data.vehicle.VehicleCatalog
import com.odeeby.core.data.vehicle.VehicleModel

private sealed interface CatalogDialog {
    data class Add(val kind: String) : CatalogDialog
    data class RenameBrand(val brand: Brand) : CatalogDialog
    data class RenameModel(val model: VehicleModel) : CatalogDialog
    data class EditPid(val record: PidRecord?) : CatalogDialog
    data class DeleteBrand(val brand: Brand) : CatalogDialog
    data class DeleteModel(val model: VehicleModel) : CatalogDialog
    data class DeleteProfile(val profile: ProfileSummary) : CatalogDialog
    data class DeletePid(val record: PidRecord) : CatalogDialog
    data object AddAlias : CatalogDialog
    data class RemoveAlias(val alias: String) : CatalogDialog
    data class LinkProfile(val profile: ProfileSummary) : CatalogDialog
    data class UnlinkProfile(val profile: ProfileSummary) : CatalogDialog
}

/** Brand → model → profile → PID browser and its edit dialogs. */
@Composable
fun CatalogBrowser(state: DatabaseUiState, viewModel: DatabaseViewModel) {
    var dialog by remember { mutableStateOf<CatalogDialog?>(null) }
    val selection = state.selection
    when {
        selection.profile != null -> PidList(
            state = state,
            profile = selection.profile,
            viewModel = viewModel,
            onAdd = { dialog = CatalogDialog.EditPid(null) },
            onEdit = { dialog = CatalogDialog.EditPid(it) },
            onDelete = { dialog = CatalogDialog.DeletePid(it) },
            onAlias = { dialog = it },
        )
        selection.model != null -> ProfileList(
            state = state,
            model = selection.model,
            viewModel = viewModel,
            onAdd = { dialog = CatalogDialog.Add("profile") },
            onActivate = viewModel::activateProfile,
            onDelete = { dialog = CatalogDialog.DeleteProfile(it) },
        )
        selection.brand != null -> ModelList(
            state = state,
            brand = selection.brand,
            viewModel = viewModel,
            onAdd = { dialog = CatalogDialog.Add("model") },
            onEdit = { dialog = CatalogDialog.RenameModel(it) },
            onDelete = { dialog = CatalogDialog.DeleteModel(it) },
        )
        else -> BrandList(
            state = state,
            viewModel = viewModel,
            onAdd = { dialog = CatalogDialog.Add("brand") },
            onEdit = { dialog = CatalogDialog.RenameBrand(it) },
            onDelete = { dialog = CatalogDialog.DeleteBrand(it) },
        )
    }
    CatalogEditorDialogs(dialog, viewModel) { dialog = null }
}

@Composable
private fun BrandList(
    state: DatabaseUiState,
    viewModel: DatabaseViewModel,
    onAdd: () -> Unit,
    onEdit: (Brand) -> Unit,
    onDelete: (Brand) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    LaunchedEffect(query) { viewModel.filterBrands(query) }
    CatalogListFrame("Brands", null, "Add brand", onAdd, query, { query = it }) {
        items(state.brands, key = { it.id }) { brand ->
            CatalogRow(brand.name, "Brand ${brand.id}", { viewModel.selectBrand(brand) }, { onEdit(brand) }) {
                onDelete(brand)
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
    onDelete: (VehicleModel) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    LaunchedEffect(query) { viewModel.filterModels(query) }
    CatalogListFrame(brand.name, viewModel::backToBrands, "Add model", onAdd, query, { query = it }) {
        items(state.models, key = { it.id }) { model ->
            CatalogRow(model.name, "Model ${model.id}", { viewModel.selectModel(model) }, { onEdit(model) }) {
                onDelete(model)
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
    onActivate: (ProfileSummary) -> Unit,
    onDelete: (ProfileSummary) -> Unit,
) {
    CatalogListFrame(model.name, viewModel::backToModels, "Add profile", onAdd, "", null) {
        items(state.profiles, key = { it.key }) { profile ->
            CatalogRow(
                title = profile.title,
                subtitle = "${profile.pidCount} PIDs · ${profile.aliases.firstOrNull().orEmpty()}",
                onClick = { viewModel.selectProfile(profile) },
                onEdit = { onActivate(profile) },
                editLabel = if (state.dashboardProfileKey == profile.key) "Active" else "Use",
                onDelete = if (profile.shard == VehicleCatalog.CUSTOM_SHARD) {
                    { onDelete(profile) }
                } else {
                    null
                },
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
    onAlias: (CatalogDialog) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val editable = profile.shard == VehicleCatalog.CUSTOM_SHARD
    LaunchedEffect(query) { viewModel.filterPids(query) }
    val addLabel = if (editable) "Add PID" else null
    CatalogListFrame(profile.title, viewModel::backToProfiles, addLabel, onAdd, query, { query = it }) {
        item {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text("Aliases: ${profile.aliases.joinToString(", ")}", style = MaterialTheme.typography.bodySmall)
                if (editable) {
                    LazyRow {
                        item { TextButton(onClick = { onAlias(CatalogDialog.AddAlias) }) { Text("Add alias") } }
                        if (profile.aliases.size > 1) {
                            items(profile.aliases, key = { it }) { alias ->
                                TextButton(onClick = { onAlias(CatalogDialog.RemoveAlias(alias)) }) {
                                    Text("Remove $alias")
                                }
                            }
                        }
                        item {
                            TextButton(onClick = { onAlias(CatalogDialog.LinkProfile(profile)) }) {
                                Text("Link model")
                            }
                        }
                        item {
                            TextButton(onClick = { onAlias(CatalogDialog.UnlinkProfile(profile)) }) {
                                Text("Unlink model")
                            }
                        }
                    }
                } else {
                    Text(
                        "Bundled profile is read-only. Watch a PID to add it to diagnostics, " +
                            "or create a custom profile to enter your own.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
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
                        if (editable) {
                            TextButton(onClick = { onEdit(pid) }) { Text("Edit") }
                            TextButton(onClick = { onDelete(pid) }) { Text("Delete") }
                        }
                        val watched = state.dashboardProfileKey == profile.key && pid.seq in state.dashboardPidSequences
                        TextButton(onClick = { viewModel.toggleDashboardPid(pid) }) {
                            Text(if (watched) "Unwatch" else "Watch")
                        }
                    }
                }
            }
        }
        item { LoadMoreRow(state.pidsNextKey != null, viewModel::nextPids) }
    }
}

@Composable
private fun CatalogListFrame(
    title: String,
    onBack: (() -> Unit)?,
    addLabel: String?,
    onAdd: () -> Unit,
    query: String,
    onQueryChange: ((String) -> Unit)?,
    content: LazyListScope.() -> Unit,
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            onBack?.let { TextButton(onClick = it) { Text("Back") } }
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            addLabel?.let { TextButton(onClick = onAdd) { Text(it) } }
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
    editLabel: String = "Rename",
    onDelete: (() -> Unit)? = null,
) {
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodySmall)
            }
            onEdit?.let { TextButton(onClick = it) { Text(editLabel) } }
            onDelete?.let { TextButton(onClick = it) { Text("Delete") } }
        }
    }
}

@Composable
private fun CatalogEditorDialogs(
    dialog: CatalogDialog?,
    viewModel: DatabaseViewModel,
    dismiss: () -> Unit,
) {
    when (dialog) {
        null -> Unit
        is CatalogDialog.Add -> AddCatalogDialog(dialog.kind, viewModel, dismiss)
        is CatalogDialog.RenameBrand -> CatalogFormDialog(
            "Rename brand",
            listOf(FormField("Brand name", dialog.brand.name)),
            dismiss,
        ) {
            viewModel.renameBrand(dialog.brand, it[0])
            dismiss()
        }
        is CatalogDialog.RenameModel -> CatalogFormDialog(
            "Rename model",
            listOf(FormField("Model name", dialog.model.name)),
            dismiss,
        ) {
            viewModel.renameModel(dialog.model, it[0])
            dismiss()
        }
        is CatalogDialog.EditPid -> PidEditorDialog(dialog.record, dismiss) {
            viewModel.savePid(dialog.record, it)
            dismiss()
        }
        is CatalogDialog.DeleteBrand -> DeleteCatalogDialog("brand ${dialog.brand.name}", dismiss) {
            viewModel.deleteBrand(dialog.brand)
            dismiss()
        }
        is CatalogDialog.DeleteModel -> DeleteCatalogDialog("model ${dialog.model.name}", dismiss) {
            viewModel.deleteModel(dialog.model)
            dismiss()
        }
        is CatalogDialog.DeleteProfile -> DeleteCatalogDialog("profile ${dialog.profile.title}", dismiss) {
            viewModel.deleteProfile(dialog.profile)
            dismiss()
        }
        is CatalogDialog.DeletePid -> DeleteCatalogDialog("PID ${dialog.record.displayName}", dismiss) {
            viewModel.deletePid(dialog.record)
            dismiss()
        }
        CatalogDialog.AddAlias -> CatalogFormDialog("Add alias", listOf(FormField("Alias")), dismiss) {
            viewModel.addProfileAlias(it[0])
            dismiss()
        }
        is CatalogDialog.RemoveAlias -> DeleteCatalogDialog("alias ${dialog.alias}", dismiss) {
            viewModel.removeProfileAlias(dialog.alias)
            dismiss()
        }
        is CatalogDialog.LinkProfile -> CatalogFormDialog(
            "Link ${dialog.profile.title} to another model",
            listOf(FormField("Target model ID"), FormField("New alias for the link")),
            dismiss,
        ) {
            viewModel.linkProfile(dialog.profile, it[0], it[1])
            dismiss()
        }
        is CatalogDialog.UnlinkProfile -> DeleteCatalogDialog(
            "this model's link to ${dialog.profile.title}",
            dismiss,
        ) {
            viewModel.unlinkProfile(dialog.profile)
            dismiss()
        }
    }
}

@Composable
private fun AddCatalogDialog(kind: String, viewModel: DatabaseViewModel, dismiss: () -> Unit) {
    when (kind) {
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
    }
}

@Composable
private fun DeleteCatalogDialog(target: String, dismiss: () -> Unit, confirm: () -> Unit) {
    CatalogFormDialog("Type DELETE to remove $target", listOf(FormField("Confirmation")), dismiss) {
        if (it[0] == "DELETE") confirm() else dismiss()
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
        FormField("Data length", form.dataLength),
        FormField("Bits", form.bits),
        FormField("Bit index", form.bitIndex),
        FormField("Function", form.function),
        FormField("Round", form.round),
        FormField("Signed (true/false)", form.signed),
        FormField("Response bytes (true/false)", form.responseBytes),
        FormField("ABRP role", form.abrpRole),
        FormField("Text values", form.textValues),
        FormField("Skip cycles", form.skipCycles),
        FormField("Before command", form.beforeCommand),
        FormField("After command", form.afterCommand),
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
                dataLength = values[10],
                bits = values[11],
                bitIndex = values[12],
                function = values[13],
                round = values[14],
                signed = values[15],
                responseBytes = values[16],
                abrpRole = values[17],
                textValues = values[18],
                skipCycles = values[19],
                beforeCommand = values[20],
                afterCommand = values[21],
            ),
        )
    }
}
