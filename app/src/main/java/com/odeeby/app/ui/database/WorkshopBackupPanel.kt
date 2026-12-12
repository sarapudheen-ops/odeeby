package com.odeeby.app.ui.database

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.odeeby.app.ui.components.OdeebyCard
import com.odeeby.app.ui.components.PrimaryButton
import com.odeeby.app.ui.components.SectionLabel
import com.odeeby.app.ui.theme.Odeeby
import com.odeeby.app.ui.theme.OdeebyType
import com.odeeby.app.ui.theme.Space
import java.time.LocalDate

// Ask the system picker for local documents, without any broad storage permissions.
private object CreateBackupFile : ActivityResultContracts.CreateDocument("application/octet-stream") {
    override fun createIntent(context: Context, input: String): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private object ChooseBackupFile : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private fun ContentResolver.readBackup(uri: Uri) = checkNotNull(openInputStream(uri))

@Composable
internal fun WorkshopBackupPanel(state: DatabaseUiState, controller: DatabaseController) {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val create = rememberLauncherForActivityResult(CreateBackupFile) { uri ->
        if (uri != null) {
            controller.exportBackup(
                create = {
                    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
                    checkNotNull(resolver.openOutputStream(uri, "wt"))
                },
                readBack = { resolver.readBackup(uri) },
            )
        }
    }
    val choose = rememberLauncherForActivityResult(ChooseBackupFile) { uri ->
        if (uri != null) {
            controller.reviewBackup {
                require(uri.scheme == ContentResolver.SCHEME_CONTENT)
                resolver.readBackup(uri)
            }
        }
    }
    BackupOptions(state) { export ->
        controller.dismissBackup()
        try {
            if (export) create.launch("Odeeby-${LocalDate.now()}.odeeby") else choose.launch(arrayOf("*/*"))
        } catch (_: ActivityNotFoundException) {
            controller.pickerUnavailable()
        } catch (_: SecurityException) {
            controller.pickerUnavailable()
        }
    }
}

@Composable
internal fun BackupOptions(state: DatabaseUiState, onPickFile: (export: Boolean) -> Unit) {
    val edits = state.stats?.trackedEdits
    val transfer = state.backup
    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Space.gutter),
        verticalArrangement = Arrangement.spacedBy(Space.card),
    ) {
        OdeebyCard {
            SectionLabel("Workshop backup")
            val label = when {
                state.stats == null -> if (state.loading) "Opening catalog…" else "Catalog unavailable"
                edits == null -> "Earlier catalog · incomplete edit history"
                edits == 0L -> "No workshop edits"
                edits == 1L -> "1 workshop edit"
                else -> "$edits workshop edits"
            }
            Text(label, style = OdeebyType.body, color = Odeeby.colors.text, modifier = Modifier.padding(vertical = Space.snug))
            val explanation = when {
                state.stats == null -> null
                edits == null -> "Existing records are preserved. This installation cannot safely export or restore a partial history."
                edits == 0L -> "Choose a trusted file for this base catalog. You’ll confirm before any edits are applied."
                else -> "Save the edit history, including changed or deleted text. The file is not encrypted. Choose private local storage."
            }
            if (explanation != null) Text(explanation, style = OdeebyType.caption, color = Odeeby.colors.dim)
            if (edits != null) {
                Spacer(Modifier.height(Space.body))
                PrimaryButton(
                    label = if (edits > 0) "Create backup" else "Choose backup",
                    onClick = { onPickFile(edits > 0) },
                    enabled = !transfer.busy && transfer.pending == null,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            val message = if (transfer.busy) "Working…" else transfer.problem ?: transfer.notice
            if (message != null) {
                Text(
                    message,
                    style = OdeebyType.caption,
                    color = if (transfer.problem == null) Odeeby.colors.text else Odeeby.colors.danger,
                    modifier = Modifier.padding(top = Space.snug).semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        OdeebyCard {
            SectionLabel("Recovery")
            Text(
                "Restore only on a fresh installation with no edits. Files don’t include the bundled catalog, vehicle scans or " +
                    "terminal replies. Check the restored data before retiring the original device. Never clear app data to restore.",
                style = OdeebyType.caption,
                color = Odeeby.colors.dim,
                modifier = Modifier.padding(top = Space.snug),
            )
        }
        Spacer(Modifier.height(Space.card))
    }
}

@Composable
internal fun RestoreDialog(editCount: Int, onConfirm: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(if (editCount == 1) "Restore 1 workshop edit?" else "Restore $editCount workshop edits?") },
        text = {
            Text(
                "Only use your own trusted backup. A checksum can detect damage but cannot verify who created the file. " +
                    "This applies all edits to this catalog. There’s no automatic undo.",
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Restore edits") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}
