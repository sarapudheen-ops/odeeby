package com.odeeby.app.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.odeeby.app.ui.theme.Odeeby
import com.odeeby.app.ui.theme.OdeebyType
import com.odeeby.app.ui.theme.Space

// Leave room in the binder transaction, including UTF-16 and metadata. Never silently cut a JSON document.
private const val MAX_CLIP_CHARACTERS = 128 * 1024

/** Review the exact text to copy. Each new dialog starts with raw adapter data excluded. */
@Composable
fun CopyReviewDialog(
    title: String,
    summary: String,
    onDismiss: () -> Unit,
    format: (includeReplies: Boolean) -> String,
) {
    val context = LocalContext.current
    var includeReplies by remember { mutableStateOf(false) }
    var failed by remember(includeReplies) { mutableStateOf(false) }
    val text = remember(includeReplies) { format(includeReplies) }
    val tooLarge = text.length > MAX_CLIP_CHARACTERS
    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = onDismiss,
        title = { Text(title, style = OdeebyType.screenTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.snug)) {
                Text(
                    text = if (includeReplies) {
                        "Raw replies can contain a VIN or other identifiers. Only share with a trusted recipient."
                    } else {
                        summary
                    },
                    color = if (includeReplies) Odeeby.colors.warn else Odeeby.colors.dim,
                    style = OdeebyType.caption,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().toggleable(
                        value = includeReplies,
                        role = Role.Checkbox,
                        onValueChange = { includeReplies = it },
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Space.snug),
                ) {
                    Checkbox(checked = includeReplies, onCheckedChange = null)
                    Text("Include raw replies", style = OdeebyType.body, modifier = Modifier.padding(vertical = 12.dp))
                }
                when {
                    tooLarge -> Text("Too large for the clipboard. Choose the summary instead.", color = Odeeby.colors.danger)
                    failed -> Text("Could not use the clipboard. Try again.", color = Odeeby.colors.danger)
                    else -> key(includeReplies) { CopyPreview(text, Modifier.weight(1f, fill = false)) }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !tooLarge && text.isNotBlank(),
                onClick = { if (copySensitive(context, text)) onDismiss() else failed = true },
            ) { Text("Copy now") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun CopyPreview(text: String, modifier: Modifier) {
    val lines = remember(text) { text.lines() }
    LazyColumn(
        modifier
            .fillMaxWidth()
            .heightIn(max = 224.dp)
            .background(Odeeby.colors.surfaceRaised)
            .padding(Space.snug),
    ) {
        items(lines) { line -> MonoText(line, style = OdeebyType.monoSmall) }
    }
}

internal fun sensitiveClip(text: String): ClipData = ClipData.newPlainText("Odeeby", text).apply {
    // ClipDescription.EXTRA_IS_SENSITIVE on API 33+, with the same key on older Android versions.
    description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
}

private fun copySensitive(context: Context, text: String): Boolean = try {
    val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
    clipboard.setPrimaryClip(sensitiveClip(text))
    true
} catch (_: RuntimeException) {
    false
}
