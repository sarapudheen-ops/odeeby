package com.odeeby.app.ui.database

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

@Composable
internal fun DatabaseSearchField(
    value: String,
    label: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        modifier = modifier.fillMaxWidth(),
    )
}

@Composable
internal fun LoadMoreRow(hasMore: Boolean, onLoadMore: () -> Unit) {
    if (hasMore) {
        Row(modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = onLoadMore) { Text("Load more") }
        }
    }
}

@Composable
internal fun EmptyDatabaseRow(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(vertical = 8.dp),
    )
}

@Composable
internal fun DetailLine(label: String, value: String?) {
    if (!value.isNullOrBlank()) {
        Text(
            "$label: $value",
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
        )
    }
}
