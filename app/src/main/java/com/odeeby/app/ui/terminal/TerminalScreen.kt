package com.odeeby.app.ui.terminal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

/** One line in the terminal transcript. */
data class TerminalLine(
    val text: String,
    val kind: Kind,
) {
    enum class Kind { SENT, RECEIVED, REFUSED, NOTE }
}

/** Everything the terminal screen can ask the app to do. */
data class TerminalActions(
    val onSend: (String) -> Unit,
    val onClear: () -> Unit,
)

/**
 * Expert raw terminal.
 *
 * It is deliberately narrow: adapter commands and read-only diagnostic
 * messages only. Every refusal is shown in place with the reason, in the same
 * transcript, so the mechanic can see exactly what the app would not send.
 * The terminal can never obtain a write grant.
 */
@Composable
fun TerminalScreen(
    lines: List<TerminalLine>,
    connected: Boolean,
    actions: TerminalActions,
    modifier: Modifier = Modifier,
) {
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val clipboard = LocalClipboardManager.current

    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.animateScrollToItem(lines.lastIndex)
    }

    Column(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            state = listState,
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (lines.isEmpty()) {
                item {
                    Text(
                        "Type an adapter command such as ATRV, or a read-only message such as 0100. " +
                            "Anything that changes the car is refused here; use a proper function for that.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            items(lines) { line ->
                val colour = when (line.kind) {
                    TerminalLine.Kind.SENT -> MaterialTheme.colorScheme.primary
                    TerminalLine.Kind.RECEIVED -> MaterialTheme.colorScheme.onSurface
                    TerminalLine.Kind.REFUSED -> MaterialTheme.colorScheme.error
                    TerminalLine.Kind.NOTE -> MaterialTheme.colorScheme.secondary
                }
                Text(
                    text = line.text,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = colour,
                )
            }
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!connected) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "No adapter connected. Connect first, then the terminal becomes usable.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                }
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.uppercase() },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Command") },
                    singleLine = true,
                    enabled = connected,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (input.isNotBlank()) {
                                actions.onSend(input)
                                input = ""
                            }
                        },
                    ),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            if (input.isNotBlank()) {
                                actions.onSend(input)
                                input = ""
                            }
                        },
                        enabled = connected && input.isNotBlank(),
                    ) { Text("Send") }
                    TextButton(onClick = actions.onClear) { Text("Clear") }
                    TextButton(
                        onClick = {
                            val text = lines.joinToString("\n") { it.text }
                            if (text.isNotBlank()) clipboard.setText(AnnotatedString(text))
                        },
                    ) { Text("Copy transcript") }
                }
            }
        }
    }
}
