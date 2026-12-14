package com.odeeby.app.ui.terminal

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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.odeeby.app.ui.components.GhostButton
import com.odeeby.app.ui.components.OdeebyIcon
import com.odeeby.app.ui.components.OdeebyIconView
import com.odeeby.app.ui.components.SectionLabel
import com.odeeby.app.ui.components.StatusChip
import com.odeeby.app.ui.components.Tone
import com.odeeby.app.ui.theme.Corners
import com.odeeby.app.ui.theme.Odeeby
import com.odeeby.app.ui.theme.OdeebyType
import com.odeeby.app.ui.theme.Space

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
 * messages only. A refusal is printed in the transcript with its reason, in
 * the same mono type as the adapter's own replies, so the mechanic cannot
 * mistake a refusal for silence from the car.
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
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = Space.gutter, end = Space.gutter, top = Space.snug, bottom = Space.card),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.snug),
        ) {
            StatusChip(
                label = if (connected) "Connected" else "Not connected",
                tone = if (connected) Tone.Ok else Tone.Neutral,
                dot = connected,
            )
            StatusChip(label = "Read-only", tone = Tone.Accent, icon = OdeebyIcon.Check)
            Spacer(Modifier.weight(1f))
            Text(
                "${lines.size} lines",
                style = OdeebyType.micro,
                color = Odeeby.colors.faint,
            )
        }

        if (!connected) {
            DisconnectedBanner()
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = Space.gutter),
            state = listState,
            contentPadding = PaddingValues(bottom = Space.card),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item { TranscriptFrameTop() }
            itemsIndexed(lines) { _, line ->
                TranscriptLine(line)
            }
        }

        Composer(
            input = input,
            onInputChange = { input = it.uppercase() },
            connected = connected,
            onSend = {
                if (input.isNotBlank()) {
                    actions.onSend(input)
                    input = ""
                }
            },
            onClear = actions.onClear,
            onCopy = {
                val text = lines.joinToString("\n") { it.text }
                if (text.isNotBlank()) clipboard.setText(AnnotatedString(text))
            },
        )
    }
}

@Composable
private fun DisconnectedBanner() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Space.gutter)
            .padding(bottom = Space.card)
            .clip(RoundedCornerShape(Corners.inner))
            .background(Odeeby.colors.surfaceRaised)
            .padding(horizontal = Space.card, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.snug),
    ) {
        OdeebyIconView(OdeebyIcon.Alert, Odeeby.colors.warn, size = 14.dp)
        Text(
            "No adapter connected. Connect first, then the terminal becomes usable.",
            style = OdeebyType.micro,
            color = Odeeby.colors.dim,
        )
    }
}

@Composable
private fun TranscriptFrameTop() {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp),
    ) {
        SectionLabel("Transcript")
    }
}

@Composable
private fun TranscriptLine(line: TerminalLine) {
    val colors = Odeeby.colors
    val (color, weight) = when (line.kind) {
        TerminalLine.Kind.SENT -> colors.primary to false
        TerminalLine.Kind.RECEIVED -> colors.text to false
        TerminalLine.Kind.REFUSED -> colors.danger to true
        TerminalLine.Kind.NOTE -> colors.faint to false
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(
                if (line.kind == TerminalLine.Kind.REFUSED) colors.dangerContainer else Color.Transparent,
            )
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(
            text = line.text,
            style = OdeebyType.monoSmall.copy(
                fontWeight = if (weight) FontWeight.SemiBold else null,
            ),
            color = color,
        )
    }
}

@Composable
private fun Composer(
    input: String,
    onInputChange: (String) -> Unit,
    connected: Boolean,
    onSend: () -> Unit,
    onClear: () -> Unit,
    onCopy: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Odeeby.colors.surface)
            .imePadding()
            .padding(horizontal = Space.gutter, vertical = Space.card),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                value = input,
                onValueChange = onInputChange,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .clip(RoundedCornerShape(Corners.pill))
                    .background(Odeeby.colors.surfaceRaised)
                    .border(1.dp, Odeeby.colors.outline, RoundedCornerShape(Corners.pill))
                    .padding(horizontal = Space.body),
                enabled = connected,
                singleLine = true,
                textStyle = OdeebyType.mono.copy(color = Odeeby.colors.text),
                cursorBrush = SolidColor(Odeeby.colors.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSend() }),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (input.isEmpty()) {
                            Text(
                                text = if (connected) "ATRV, 0100 …" else "Connect first",
                                style = OdeebyType.mono,
                                color = Odeeby.colors.faint,
                            )
                        }
                        inner()
                    }
                },
            )
            Spacer(Modifier.width(Space.snug))
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(Corners.pill))
                    .background(
                        if (connected && input.isNotBlank()) {
                            Odeeby.colors.primary
                        } else {
                            Odeeby.colors.surfaceRaised
                        },
                    )
                    .semantics {
                        contentDescription = "Send command"
                        role = Role.Button
                    }
                    .clickableIf(connected && input.isNotBlank(), onSend),
                contentAlignment = Alignment.Center,
            ) {
                OdeebyIconView(
                    icon = OdeebyIcon.Send,
                    tint = if (connected && input.isNotBlank()) Odeeby.colors.onPrimary else Odeeby.colors.faint,
                    size = 19.dp,
                    strokeWidth = 2.1.dp,
                )
            }
        }
        Spacer(Modifier.height(Space.card))
        Row(horizontalArrangement = Arrangement.spacedBy(Space.body)) {
            TerminalLink(label = "Clear", enabled = true, onClick = onClear)
            TerminalLink(label = "Copy transcript", enabled = true, onClick = onCopy)
        }
    }
}

/** A small text-only action inside the terminal dock. */
@Composable
private fun TerminalLink(label: String, enabled: Boolean, onClick: () -> Unit) {
    // Protocol text: adapter commands are upper case on the wire.
    GhostButton(label = label.uppercase(), onClick = onClick, enabled = enabled)
}

private fun Modifier.clickableIf(enabled: Boolean, onClick: () -> Unit): Modifier =
    if (enabled) clickable(onClick = onClick) else this
