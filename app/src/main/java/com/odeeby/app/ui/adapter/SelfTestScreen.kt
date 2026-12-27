package com.odeeby.app.ui.adapter

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.odeeby.app.ui.components.CardHeading
import com.odeeby.app.ui.components.GhostButton
import com.odeeby.app.ui.components.HairLine
import com.odeeby.app.ui.components.MeterBar
import com.odeeby.app.ui.components.MonoText
import com.odeeby.app.ui.components.OdeebyCard
import com.odeeby.app.ui.components.OdeebyIcon
import com.odeeby.app.ui.components.PrimaryButton
import com.odeeby.app.ui.components.SectionLabel
import com.odeeby.app.ui.components.StatusChip
import com.odeeby.app.ui.components.Tone
import com.odeeby.app.ui.components.toneColors
import com.odeeby.app.ui.theme.Corners
import com.odeeby.app.ui.theme.Odeeby
import com.odeeby.app.ui.theme.OdeebyType
import com.odeeby.app.ui.theme.Space
import com.odeeby.core.obd.SelfTestEntry
import com.odeeby.core.obd.SelfTestReport

/**
 * Adapter & protocol self-test.
 *
 * This is the handoff artifact: the owner runs it on a Ford/Mazda (MS-CAN), a
 * GM (SW-CAN), a K-line car and a J1850 car, then shares the report so the
 * disputed STN mapping can be pinned. Nothing here writes to a vehicle.
 *
 * Layout follows the job: a summary you can judge in one look, then one row per
 * protocol with the verdict first and the raw exchange underneath, because the
 * whole point is to argue from what the adapter actually said.
 */
@Composable
fun SelfTestScreen(
    report: SelfTestReport?,
    running: Boolean,
    progress: Pair<Int, Int>,
    onRun: () -> Unit,
    modifier: Modifier = Modifier,
    connected: Boolean = true,
    problem: String? = null,
) {
    val clipboard = LocalClipboardManager.current
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = Space.gutter,
            end = Space.gutter,
            top = Space.snug,
            bottom = Space.section,
        ),
        verticalArrangement = Arrangement.spacedBy(Space.card),
    ) {
        item {
            if (running) {
                RunningCard(progress = progress)
            } else {
                SummaryCard(
                    report = report,
                    onRun = onRun,
                    onCopyText = { report?.let { clipboard.setText(AnnotatedString(it.toText())) } },
                    onCopyJson = { report?.let { clipboard.setText(AnnotatedString(it.toJson())) } },
                    connected = connected,
                    problem = problem,
                )
            }
        }

        if (!running && report == null) {
            item { ExplainerCard() }
        }

        if (!running && report != null) {
            item {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SectionLabel("Protocol results", modifier = Modifier.weight(1f))
                        Text(
                            "${report.entries.size} presets · read-only",
                            style = OdeebyType.micro,
                            color = Odeeby.colors.faint,
                        )
                    }
                }
            }
            items(report.entries, key = { "${it.source}:${it.preset}" }) { entry ->
                EntryCard(entry)
            }
        }
        item { Spacer(Modifier.height(Space.tight)) }
    }
}

@Composable
private fun SummaryCard(
    report: SelfTestReport?,
    onRun: () -> Unit,
    onCopyText: () -> Unit,
    onCopyJson: () -> Unit,
    connected: Boolean,
    problem: String?,
) {
    val verdict = SelfTestVerdict.of(report)
    OdeebyCard(tone = verdict.tone) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = verdict.headline,
                    style = OdeebyType.hero,
                    color = Odeeby.colors.text,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = verdict.detail,
                    style = OdeebyType.caption,
                    color = Odeeby.colors.dim,
                )
            }
            if (report != null) {
                StatusChip(
                    label = verdict.chip,
                    tone = verdict.tone,
                    icon = if (verdict.allAnswered) OdeebyIcon.Check else null,
                )
            }
        }
        if (report != null && verdict.total > 0) {
            SummaryAdapterLine(report = report, verdict = verdict)
        }
        Spacer(Modifier.height(Space.card))
        PrimaryButton(
            label = if (report == null) "Start self-test" else "Run again",
            onClick = onRun,
            enabled = connected,
            icon = OdeebyIcon.Checklist,
            modifier = Modifier.fillMaxWidth(),
        )
        // A run that ended early still has results; say why the rest is missing.
        val note = problem ?: report?.problem
        if (!connected || note != null) {
            Spacer(Modifier.height(Space.snug))
            Text(
                text = note ?: "Connect an adapter before starting the self-test.",
                style = OdeebyType.caption,
                color = Odeeby.colors.danger,
            )
        }
        if (report != null) {
            Spacer(Modifier.height(Space.snug))
            CopyRow(onCopyText = onCopyText, onCopyJson = onCopyJson)
        }
    }
}

/** Adapter identity plus the progress meter, under the summary headline. */
@Composable
private fun SummaryAdapterLine(report: SelfTestReport, verdict: SelfTestVerdict) {
    Spacer(Modifier.height(Space.card))
    MeterBar(fraction = verdict.fraction, tone = verdict.tone, height = 6.dp)
    Spacer(Modifier.height(Space.card))
    MonoText(
        text = "${report.adapter ?: "unknown adapter"} · firmware ${report.firmware ?: "unknown"} · " +
            "battery ${report.batteryVoltage ?: "unknown"}",
        style = OdeebyType.monoSmall,
        color = Odeeby.colors.faint,
    )
}

@Composable
private fun CopyRow(onCopyText: () -> Unit, onCopyJson: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(Space.snug)) {
        GhostButton(label = "Copy report", onClick = onCopyText, modifier = Modifier.weight(1f))
        GhostButton(label = "Copy JSON", onClick = onCopyJson, modifier = Modifier.weight(1f))
    }
}

/**
 * Everything the summary says, decided once.
 *
 * Keeping the wording and the colour here means the headline, the chip and the
 * meter can never disagree about whether the run went well.
 */
private data class SelfTestVerdict(
    val total: Int,
    val answered: Int,
    val accepted: Int,
    val tone: Tone,
) {
    val allAnswered: Boolean get() = total > 0 && answered == total
    val fraction: Float get() = if (total == 0) 0f else answered.toFloat() / total.toFloat()
    val chip: String get() = if (allAnswered) "all answered" else "$answered / $total"

    val headline: String
        get() = when {
            total == 0 -> "No self-test yet"
            answered == 0 -> "No protocol answered"
            else -> "$answered of $total protocols answered"
        }

    val detail: String
        get() = when {
            total == 0 -> "A read-only sweep of every protocol this adapter knows."
            answered == 0 -> "The adapter took the presets but the car never answered."
            else -> "$accepted of $total presets were accepted."
        }

    companion object {
        fun of(report: SelfTestReport?): SelfTestVerdict {
            val executable = report?.entries.orEmpty().filter { it.probe.request.isNotBlank() }
            val total = executable.size
            val answered = executable.count { it.probe.answered && it.probe.response.isNotEmpty() }
            val accepted = executable.count { it.selected }
            val tone = when {
                total == 0 -> Tone.Neutral
                answered == total -> Tone.Ok
                answered > 0 -> Tone.Warn
                else -> Tone.Danger
            }
            return SelfTestVerdict(total = total, answered = answered, accepted = accepted, tone = tone)
        }
    }
}

@Composable
private fun RunningCard(progress: Pair<Int, Int>) {
    val (done, total) = progress
    val fraction by animateFloatAsState(
        targetValue = if (total > 0) done.toFloat() / total.toFloat() else 0f,
        animationSpec = tween(320),
        label = "selfTestProgress",
    )
    OdeebyCard(tone = Tone.Accent) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(Corners.pill))
                    .background(toneColors(Tone.Accent).container),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(19.dp),
                    strokeWidth = 2.dp,
                    color = Odeeby.colors.primary,
                )
            }
            Spacer(Modifier.width(Space.card))
            Column(Modifier.weight(1f)) {
                Text(
                    "Testing protocol $done of $total…",
                    style = OdeebyType.hero,
                    color = Odeeby.colors.text,
                )
                Text(
                    "Read-only. Leave the ignition on until it finishes.",
                    style = OdeebyType.caption,
                    color = Odeeby.colors.dim,
                )
            }
        }
        if (total > 0) {
            Spacer(Modifier.height(Space.body))
            MeterBar(fraction = fraction, tone = Tone.Accent, height = 6.dp)
        }
    }
}

@Composable
private fun ExplainerCard() {
    OdeebyCard {
        CardHeading("How to run it")
        Spacer(Modifier.height(Space.card))
        Step(1, "Ignition on, engine off. The battery must read 12 V or more.")
        Step(2, "Start the self-test and wait; it selects each protocol in turn.")
        Step(3, "Repeat on a second car if you have one, then share both reports.")
        Spacer(Modifier.height(Space.card))
        HairLine()
        Spacer(Modifier.height(Space.card))
        Text(
            "Every executable protocol is asked one read-only question. Deliberately skipped presets are not failures.",
            style = OdeebyType.micro,
            color = Odeeby.colors.faint,
        )
    }
}

@Composable
private fun Step(number: Int, text: String) {
    Row(
        modifier = Modifier.padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(Space.card),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(RoundedCornerShape(Corners.pill))
                .background(Odeeby.colors.surfaceRaised),
            contentAlignment = Alignment.Center,
        ) {
            Text("$number", style = OdeebyType.micro, color = Odeeby.colors.dim)
        }
        Text(text, style = OdeebyType.caption, color = Odeeby.colors.dim, modifier = Modifier.weight(1f))
    }
}

/**
 * One protocol result.
 *
 * The left rail is the verdict: green answered, red no answer. The row answers
 * "did the adapter take the preset, did the car speak, and what was said".
 */
private data class EntryStatus(
    val skipped: Boolean,
    val answered: Boolean,
    val tone: Tone,
    val label: String,
    val description: String,
)

private fun statusOf(entry: SelfTestEntry): EntryStatus {
    val skipped = entry.probe.request.isBlank()
    val answered = !skipped && entry.probe.answered && entry.probe.response.isNotEmpty()
    val tone = when {
        skipped -> Tone.Neutral
        answered -> Tone.Ok
        entry.probe.timedOut -> Tone.Danger
        else -> Tone.Warn
    }
    val label = when {
        skipped -> "skipped"
        answered -> "answered"
        entry.probe.timedOut -> "no answer"
        else -> "silent"
    }
    val description = if (skipped) {
        "deliberately skipped"
    } else {
        (if (entry.selected) "preset accepted" else "preset refused") + " · " +
            (if (answered) "answered" else if (entry.probe.timedOut) "no answer" else "silent") +
            " · ${entry.elapsedMs} ms"
    }
    return EntryStatus(skipped, answered, tone, label, description)
}

@Composable
private fun EntryCard(entry: SelfTestEntry) {
    val status = statusOf(entry)
    val skipped = status.skipped
    val answered = status.answered
    val tone = status.tone
    val colors = toneColors(tone)
    val shape = RoundedCornerShape(Corners.card)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Odeeby.colors.surface)
            .border(1.dp, Odeeby.colors.outline, shape),
    ) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            // Verdict rail: full height of the row, inset so it reads as a mark
            // rather than a frame edge.
            Box(
                Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .padding(top = Space.card, bottom = Space.card)
                    .background(colors.content),
            )
            Column(Modifier.padding(Space.body)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MonoText(
                        text = "${entry.source} ${entry.preset}",
                        style = OdeebyType.monoSmall,
                        color = Odeeby.colors.faint,
                    )
                    Spacer(Modifier.width(Space.snug))
                    Text(
                        entry.displayName,
                        style = OdeebyType.cardTitle,
                        color = Odeeby.colors.text,
                        modifier = Modifier.weight(1f),
                    )
                    StatusChip(
                        label = status.label,
                        tone = tone,
                        icon = if (answered) OdeebyIcon.Check else if (skipped) null else OdeebyIcon.Cross,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = status.description,
                    style = OdeebyType.caption,
                    color = Odeeby.colors.dim,
                )
                if (entry.atdpn != null || entry.atdp != null) {
                    Spacer(Modifier.height(3.dp))
                    MonoText(
                        text = "ATDP ${entry.atdp ?: "-"} (${entry.atdpn ?: "-"})" +
                            (entry.stprs?.let { " · STPRS $it" } ?: ""),
                        style = OdeebyType.monoSmall,
                        color = Odeeby.colors.faint,
                    )
                }
                if (entry.probe.request.isNotBlank()) {
                    Spacer(Modifier.height(Space.snug))
                    MonoText(
                        text = "> ${entry.probe.request}",
                        style = OdeebyType.monoSmall,
                        color = Odeeby.colors.primary,
                    )
                    entry.probe.response.take(3).forEach { line ->
                        MonoText(text = "< $line", style = OdeebyType.monoSmall, color = Odeeby.colors.dim)
                    }
                }
                entry.note?.let { note ->
                    Spacer(Modifier.height(4.dp))
                    Text(note, style = OdeebyType.micro, color = colors.content)
                }
            }
        }
    }
}
