package com.odeeby.app.ui.terminal

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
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
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.odeeby.app.ui.components.CopyReviewDialog
import com.odeeby.app.ui.components.OdeebyIcon
import com.odeeby.app.ui.components.OdeebyIconView
import com.odeeby.app.ui.components.SectionLabel
import com.odeeby.app.ui.components.StatusChip
import com.odeeby.app.ui.components.Tone
import com.odeeby.app.ui.theme.Corners
import com.odeeby.app.ui.theme.Odeeby
import com.odeeby.app.ui.theme.OdeebyType
import com.odeeby.app.ui.theme.Space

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
    state: TerminalState,
    actions: TerminalActions,
    testing: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val connected = state.sessionId != null
    val ready = connected && !state.waiting && !testing
    var input by remember(state.sessionId) { mutableStateOf("") }
    val listState = rememberLazyListState()
    val dragging by listState.interactionSource.collectIsDraggedAsState()
    var follow by remember(state.sessionId) { mutableStateOf(true) }
    val tail = state.lines.lastOrNull()?.id
    var copying by remember(state.sessionId, tail) { mutableStateOf(false) }

    LaunchedEffect(dragging) {
        if (dragging) follow = false
    }
    LaunchedEffect(tail, follow) {
        // Index 0 is the heading. New keys keep following even at the line cap.
        if (follow) listState.scrollToItem(state.lines.size)
    }
    if (copying && state.canCopy) {
        CopyReviewDialog(
            title = "Review transcript",
            summary = "Commands and refusals only. Adapter replies and notes are excluded.",
            onDismiss = { copying = false },
            format = state::export,
        )
    }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = Space.gutter, end = Space.gutter, top = Space.snug, bottom = Space.card),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.snug),
        ) {
            Box(Modifier.weight(1f)) {
                StatusChip(
                    label = if (connected) "Connected · read-only" else "Not connected",
                    tone = if (connected) Tone.Ok else Tone.Neutral,
                    dot = connected,
                )
            }
            TerminalLink(
                label = if (follow) "Pause scroll" else "Follow latest",
                enabled = connected,
                onClick = { follow = !follow },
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
            item { TranscriptFrameTop(state.lines.size) }
            items(state.lines, key = { it.id }) { line ->
                TranscriptLine(line)
            }
        }

        Composer(
            input = input,
            // Preserve the actual input until the ASCII and single-command checks run.
            onInputChange = { input = it },
            ready = ready,
            state = state,
            onSend = {
                if (ready && input.isNotBlank()) {
                    actions.onSend(input)
                    input = ""
                }
            },
            onClear = {
                follow = true
                input = ""
                actions.onClear()
            },
            onCopy = { copying = true },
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
private fun TranscriptFrameTop(count: Int) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp),
    ) {
        SectionLabel(if (count == 0) "Transcript" else "Transcript · $count lines")
        if (count == 0) {
            Text("Adapter queries and supported reads only.", style = OdeebyType.caption, color = Odeeby.colors.dim)
        }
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
    ready: Boolean,
    state: TerminalState,
    onSend: () -> Unit,
    onClear: () -> Unit,
    onCopy: () -> Unit,
) {
    val canSend = ready && input.isNotBlank()
    val hint = when {
        state.sessionId == null -> "Connect first"
        state.waiting -> "Waiting for reply…"
        !ready -> "Self-test running"
        else -> "ATRV, 0100 …"
    }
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
                    .semantics { contentDescription = "Terminal command" }
                    .clip(RoundedCornerShape(Corners.pill))
                    .background(Odeeby.colors.surfaceRaised)
                    .border(1.dp, Odeeby.colors.outline, RoundedCornerShape(Corners.pill))
                    .padding(horizontal = Space.body),
                enabled = ready,
                singleLine = true,
                textStyle = OdeebyType.mono.copy(color = Odeeby.colors.text),
                cursorBrush = SolidColor(Odeeby.colors.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSend() }),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (input.isEmpty()) {
                            Text(
                                text = hint,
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
                        if (canSend) {
                            Odeeby.colors.primary
                        } else {
                            Odeeby.colors.surfaceRaised
                        },
                    )
                    .semantics { contentDescription = "Send command" }
                    .clickable(enabled = canSend, role = Role.Button, onClick = onSend),
                contentAlignment = Alignment.Center,
            ) {
                OdeebyIconView(
                    icon = OdeebyIcon.Send,
                    tint = if (canSend) Odeeby.colors.onPrimary else Odeeby.colors.faint,
                    size = 19.dp,
                    strokeWidth = 2.1.dp,
                )
            }
        }
        Spacer(Modifier.height(Space.card))
        Row(horizontalArrangement = Arrangement.spacedBy(Space.body)) {
            TerminalLink(label = "Clear", enabled = state.lines.isNotEmpty() || input.isNotEmpty(), onClick = onClear)
            TerminalLink(label = "Copy transcript", enabled = state.canCopy, onClick = onCopy)
        }
    }
}

/** A small text-only action inside the terminal dock. */
@Composable
private fun TerminalLink(label: String, enabled: Boolean, onClick: () -> Unit) {
    Text(
        text = label,
        style = OdeebyType.sectionLabel,
        color = if (enabled) Odeeby.colors.primary else Odeeby.colors.faint,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 4.dp),
    )
}
