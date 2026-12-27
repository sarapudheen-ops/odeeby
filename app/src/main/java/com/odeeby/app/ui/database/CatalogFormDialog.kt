package com.odeeby.app.ui.database

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import com.odeeby.app.ui.theme.Odeeby
import com.odeeby.app.ui.theme.OdeebyType

/** A small scrollable editor used for every catalog record type. */
@Composable
fun CatalogFormDialog(
    title: String,
    fields: List<FormField>,
    onDismiss: () -> Unit,
    saving: Boolean = false,
    errorMessage: String? = null,
    onClearField: ((Int) -> Unit)? = null,
    onConfirm: (List<String>) -> Unit,
) {
    val values = remember(fields) { fields.map { it.initial }.toMutableStateList() }
    var clearedFields by remember(fields) { mutableStateOf(setOf<Int>()) }
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                fields.forEachIndexed { index, field ->
                    Row {
                        OutlinedTextField(
                            value = values[index],
                            onValueChange = {
                                values[index] = it
                                clearedFields = clearedFields - index
                            },
                            label = { Text(field.label + if (index in clearedFields) " (cleared)" else "") },
                            singleLine = true,
                            enabled = !saving,
                            modifier = Modifier.weight(1f),
                        )
                        if (field.clearable && onClearField != null) {
                            TextButton(
                                onClick = {
                                    values[index] = ""
                                    clearedFields = clearedFields + index
                                    onClearField(index)
                                },
                                enabled = !saving,
                            ) {
                                Text("Clear")
                            }
                        }
                    }
                }
                errorMessage?.let { message ->
                    Text(message, style = OdeebyType.caption, color = Odeeby.colors.danger)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(values.toList()) }, enabled = !saving) {
                Text(if (saving) "Saving…" else "Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !saving) { Text("Cancel") }
        },
    )
}
