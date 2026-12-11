package com.odeeby.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.odeeby.app.ui.theme.Corners
import com.odeeby.app.ui.theme.Odeeby
import com.odeeby.app.ui.theme.OdeebyType
import com.odeeby.app.ui.theme.Space

/**
 * The app's surface language.
 *
 * A card is one idea: a status, a group of numbers, a list. Screens never draw
 * a bare box; they combine these pieces so radius, padding and type stay
 * consistent across all five screens.
 */

/** The semantic meaning of a colour, so screens never pick colours by hand. */
enum class Tone { Neutral, Accent, Ok, Warn, Danger }

/** Foreground/background pair for a [Tone] under the current theme. */
data class ToneColors(val content: Color, val container: Color, val line: Color)

@Composable
fun toneColors(tone: Tone): ToneColors {
    val c = Odeeby.colors
    return when (tone) {
        Tone.Neutral -> ToneColors(c.text, c.neutralContainer, c.outline)
        Tone.Accent -> ToneColors(c.primary, c.primaryContainer, c.primary.copy(alpha = 0.35f))
        Tone.Ok -> ToneColors(c.ok, c.okContainer, c.ok.copy(alpha = 0.3f))
        Tone.Warn -> ToneColors(c.warn, c.warnContainer, c.warn.copy(alpha = 0.3f))
        Tone.Danger -> ToneColors(c.danger, c.dangerContainer, c.danger.copy(alpha = 0.32f))
    }
}

/** The standard card: quiet surface, hairline border, generous radius. */
@Composable
fun OdeebyCard(
    modifier: Modifier = Modifier,
    tone: Tone? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = Odeeby.colors
    val colors = tone?.let { toneColors(it) }
    val shape = RoundedCornerShape(Corners.card)
    val base = modifier
        .fillMaxWidth()
        .clip(shape)
        .background(colors?.container ?: c.surface, shape)
        .border(BorderStroke(1.dp, colors?.line ?: c.outline), shape)
        .let { if (onClick != null) it.clickable(onClick = onClick) else it }
    Column(base.padding(Space.body), content = content)
}

/** A card with no padding, for lists of rows that draw their own padding. */
@Composable
fun OdeebyListCard(
    modifier: Modifier = Modifier,
    tone: Tone? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = Odeeby.colors
    val colors = tone?.let { toneColors(it) }
    val shape = RoundedCornerShape(Corners.card)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors?.container ?: c.surface, shape)
            .border(
                BorderStroke(1.dp, colors?.line ?: c.outline),
                shape,
            ),
        content = content,
    )
}

/**
 * The small label that opens a card or a section.
 *
 * Wording is passed through unchanged: the label style carries the weight and
 * tracking that make it read as a label, so a heading like "Freeze frame" keeps
 * the exact words the screen is specified to show.
 */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, color: Color? = null) {
    Text(
        text = text,
        style = OdeebyType.sectionLabel,
        color = color ?: Odeeby.colors.dim,
        modifier = modifier,
    )
}

/** Card heading row: label on the left, an optional right-hand count or unit. */
@Composable
fun CardHeading(
    title: String,
    modifier: Modifier = Modifier,
    trailing: String? = null,
    trailingTone: Tone = Tone.Neutral,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SectionLabel(title, modifier = Modifier.weight(1f))
        if (trailing != null) {
            Text(
                text = trailing,
                style = OdeebyType.micro,
                color = toneColors(trailingTone).content,
            )
        }
    }
}

/**
 * A status pill.
 *
 * [dot] draws a filled disc first, which is how a live state (connected,
 * running) is distinguished from a static label such as a bus name.
 */
@Composable
fun StatusChip(
    label: String,
    tone: Tone,
    modifier: Modifier = Modifier,
    dot: Boolean = false,
    icon: OdeebyIcon? = null,
) {
    val colors = toneColors(tone)
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(colors.container)
            .padding(horizontal = if (dot || icon != null) 9.dp else 11.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (dot) {
            Box(
                Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(colors.content),
            )
        }
        if (icon != null) {
            OdeebyIconView(icon, colors.content, size = 13.dp, strokeWidth = 2.dp)
        }
        Text(label, style = OdeebyType.micro.copy(fontWeight = FontWeight.Bold), color = colors.content)
    }
}

/** Circular icon badge used as the visual anchor of a row or hero card. */
@Composable
fun IconDisc(
    icon: OdeebyIcon?,
    tone: Tone,
    size: Dp = 40.dp,
    modifier: Modifier = Modifier,
) {
    val colors = toneColors(tone)
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(colors.container),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) {
            OdeebyIconView(icon, colors.content, size = size * 0.55f, strokeWidth = 2.dp)
        }
    }
}

/** A small monospaced value: codes, addresses, CAN bytes. */
@Composable
fun MonoText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color? = null,
    style: TextStyle = OdeebyType.mono,
) {
    Text(
        text = text,
        style = style.copy(fontFamily = FontFamily.Monospace),
        color = color ?: Odeeby.colors.text,
        modifier = modifier,
    )
}

/** Big tabular number with a unit set beside it, baseline-aligned. */
@Composable
fun ValueReadout(
    value: String,
    unit: String?,
    modifier: Modifier = Modifier,
    color: Color? = null,
    valueStyle: TextStyle = OdeebyType.value,
) {
    Row(modifier = modifier, verticalAlignment = Alignment.Bottom) {
        Text(
            text = value,
            style = valueStyle,
            color = color ?: Odeeby.colors.text,
            maxLines = 1,
        )
        if (!unit.isNullOrEmpty()) {
            Spacer(Modifier.width(4.dp))
            Text(
                text = unit,
                style = OdeebyType.micro,
                color = Odeeby.colors.faint,
                modifier = Modifier.padding(bottom = 3.dp),
                maxLines = 1,
            )
        }
    }
}

/**
 * A horizontal bar for a 0..1 fraction: battery voltage, fuel level, a test
 * that is part-done. Always carries the numeric value beside it; the bar is
 * the shape of the value, never the only way to read it.
 */
@Composable
fun MeterBar(
    fraction: Float,
    tone: Tone,
    modifier: Modifier = Modifier,
    height: Dp = 8.dp,
) {
    val colors = toneColors(tone)
    val clamped = fraction.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .background(Odeeby.colors.surfaceRaised),
    ) {
        if (clamped > 0f) {
            Box(
                Modifier
                    .fillMaxWidth(clamped)
                    .height(height)
                    .clip(CircleShape)
                    .background(colors.content),
            )
        }
    }
}

/** A one-pixel rule with the card's own soft colour. */
@Composable
fun HairLine(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(Odeeby.colors.outlineSoft),
    )
}

/** Empty/placeholder content with a calm explanation, never a bare "—". */
@Composable
fun EmptyNote(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = OdeebyType.caption,
        color = Odeeby.colors.faint,
        modifier = modifier,
    )
}

/**
 * Single-line label/value row used inside cards.
 *
 * The row is one text node, `label: value`, so the sentence reads and copies as
 * a single fact and stays greppable on screen — the screen's wording is part of
 * its contract, so splitting the label and the value into two composables is not
 * allowed even though it would be a touch easier to align. The label keeps its
 * dimmer colour through [SpanStyle] instead of being a separate composable.
 * With [mono] the whole row is monospace, keeping protocol values in one voice.
 */
@Composable
fun LabelValueRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color? = null,
    mono: Boolean = false,
) {
    val style = if (mono) OdeebyType.monoSmall else OdeebyType.caption
    // Hoisted out of remember: Odeeby.colors is a composable getter.
    val labelColor = Odeeby.colors.dim
    val rowColor = valueColor ?: Odeeby.colors.text
    val row = remember(label, value, labelColor, rowColor) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = labelColor)) { append("$label: ") }
            withStyle(SpanStyle(color = rowColor)) { append(value) }
        }
    }
    Text(text = row, style = style, modifier = modifier.fillMaxWidth())
}

/** Keeps [LocalContentColor] meaningful for text drawn inside a tinted surface. */
@Composable
fun TintedContent(tone: Tone, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalContentColor provides toneColors(tone).content,
        content = content,
    )
}

/**
 * The filled action: one per screen where possible, always the thing the
 * mechanic most likely wants next.
 */
@Composable
fun PrimaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: OdeebyIcon? = null,
    compact: Boolean = false,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(if (compact) 38.dp else 48.dp),
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = Odeeby.colors.primary,
            contentColor = Odeeby.colors.onPrimary,
            disabledContainerColor = Odeeby.colors.surfaceRaised,
            disabledContentColor = Odeeby.colors.faint,
        ),
        contentPadding = PaddingValues(horizontal = if (compact) 16.dp else 20.dp),
    ) {
        if (icon != null) {
            OdeebyIconView(icon, LocalContentColor.current, size = 15.dp, strokeWidth = 2.1.dp)
            Spacer(Modifier.width(7.dp))
        }
        Text(
            text = label,
            style = OdeebyType.button.copy(fontSize = if (compact) 12.5.sp else 13.5.sp),
            maxLines = 1,
        )
    }
}

/**
 * The last startup crash, shown at the top of the app.
 *
 * A crash during composition leaves the launch window on screen and nothing
 * else. This turns the stored trace into a sentence the person holding the
 * phone can read and copy, instead of an empty screen they have to guess at.
 */
@Composable
fun CrashBanner(trace: String, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val firstLine = trace.lineSequence()
        .map { it.trim() }
        .firstOrNull { it.isNotEmpty() && !it.startsWith("Odeeby stopped") }
        ?: "no detail was recorded"
    OdeebyCard(modifier = modifier, tone = Tone.Danger) {
        SectionLabel("Last launch failed", color = toneColors(Tone.Danger).content)
        Spacer(Modifier.height(Space.snug))
        Text(
            text = firstLine.take(300),
            style = OdeebyType.caption,
            color = toneColors(Tone.Danger).content,
        )
        Spacer(Modifier.height(Space.card))
        PrimaryButton(label = "Dismiss", onClick = onDismiss, compact = true)
    }
}

/**
 * The quiet action: outlined-on-surface, used when a filled button would
 * compete with [PrimaryButton] or when the action is secondary.
 */
@Composable
fun GhostButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: OdeebyIcon? = null,
    tone: Tone = Tone.Accent,
    compact: Boolean = false,
) {
    val colors = if (enabled) toneColors(tone) else toneColors(Tone.Neutral)
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(if (compact) 38.dp else 48.dp),
        shape = CircleShape,
        border = BorderStroke(1.dp, if (enabled) colors.line else Odeeby.colors.outline),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = if (enabled) colors.content else Odeeby.colors.faint,
            disabledContentColor = Odeeby.colors.faint,
        ),
        contentPadding = PaddingValues(horizontal = if (compact) 14.dp else 18.dp),
    ) {
        if (icon != null) {
            OdeebyIconView(icon, LocalContentColor.current, size = 15.dp, strokeWidth = 2.1.dp)
            Spacer(Modifier.width(7.dp))
        }
        Text(
            text = label,
            style = OdeebyType.button.copy(fontSize = if (compact) 12.5.sp else 13.5.sp),
            maxLines = 1,
        )
    }
}
