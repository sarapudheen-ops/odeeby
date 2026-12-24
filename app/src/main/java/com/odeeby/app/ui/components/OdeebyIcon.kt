package com.odeeby.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The app's icon set, drawn with the same skirt-free line work the rest of the
 * UI uses.
 *
 * Deliberately not Material Icons: the project ships no icon dependency, and a
 * dozen hand-drawn glyphs are cheaper than adding one. Every icon is designed
 * in a 24 x 24 box and stroke-drawn, so weight stays consistent with the type.
 */
enum class OdeebyIcon {
    Adapter,
    Vehicle,
    Checklist,
    Terminal,
    Database,
    Chevron,
    Back,
    Refresh,
    Alert,
    Cross,
    Check,
    Bolt,
    Signal,
    Folder,
    Send,
    Plus,
    Trash,
}

@Composable
fun OdeebyIconView(
    icon: OdeebyIcon,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    strokeWidth: Dp = 1.9.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val unit = this.size.minDimension / 24f
        val stroke = Stroke(
            width = strokeWidth.toPx(),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )
        val p = { x: Float, y: Float -> Offset(x * unit, y * unit) }
        drawIcon(icon, tint, stroke, unit, p)
    }
}

private fun DrawScope.drawIcon(
    icon: OdeebyIcon,
    color: Color,
    stroke: Stroke,
    unit: Float,
    p: (Float, Float) -> Offset,
) {
    when (icon) {
        OdeebyIcon.Adapter -> drawAdapter(color, stroke, unit, p)
        OdeebyIcon.Vehicle -> drawVehicle(color, stroke, unit, p)
        OdeebyIcon.Checklist -> drawChecklist(color, stroke, p)
        OdeebyIcon.Terminal -> drawTerminal(color, stroke, p)
        OdeebyIcon.Database -> drawDatabase(color, stroke, unit, p)
        OdeebyIcon.Chevron -> drawChevron(color, stroke, p)
        OdeebyIcon.Back -> drawBack(color, stroke, p)
        OdeebyIcon.Refresh -> drawRefresh(color, stroke, unit, p)
        OdeebyIcon.Alert -> drawAlert(color, stroke, p)
        OdeebyIcon.Cross -> {
            line(color, p(7f, 7f), p(17f, 17f), stroke)
            line(color, p(17f, 7f), p(7f, 17f), stroke)
        }
        OdeebyIcon.Check -> tick(color, stroke, p(6.2f, 12.4f), p(10.2f, 16.4f), p(17.8f, 7.8f))
        OdeebyIcon.Bolt -> drawBolt(color, stroke, p)
        OdeebyIcon.Signal -> drawSignal(color, stroke, unit, p)
        OdeebyIcon.Folder -> drawFolder(color, stroke, p)
        OdeebyIcon.Send -> drawSend(color, stroke, p)
        OdeebyIcon.Plus -> {
            line(color, p(12f, 5.5f), p(12f, 18.5f), stroke)
            line(color, p(5.5f, 12f), p(18.5f, 12f), stroke)
        }
        OdeebyIcon.Trash -> {
            line(color, p(5f, 7f), p(19f, 7f), stroke)
            line(color, p(9.5f, 4f), p(14.5f, 4f), stroke)
            line(color, p(7f, 7f), p(8f, 20f), stroke)
            line(color, p(17f, 7f), p(16f, 20f), stroke)
            line(color, p(8f, 20f), p(16f, 20f), stroke)
        }
    }
}

/** Plug: two prongs, a body and a lead. */
private fun DrawScope.drawAdapter(
    color: Color,
    stroke: Stroke,
    unit: Float,
    p: (Float, Float) -> Offset,
) {
    line(color, p(8.5f, 2.5f), p(8.5f, 7.5f), stroke)
    line(color, p(15.5f, 2.5f), p(15.5f, 7.5f), stroke)
    strokedRoundRect(color, p(5f, 7.5f), p(19f, 13f), 2.2f * unit, stroke)
    line(color, p(12f, 13f), p(12f, 21f), stroke)
    line(color, p(9f, 17.5f), p(15f, 17.5f), stroke)
}

/** A car in profile with two wheels. */
private fun DrawScope.drawVehicle(
    color: Color,
    stroke: Stroke,
    unit: Float,
    p: (Float, Float) -> Offset,
) {
    val body = Path().apply {
        moveTo(p(3.2f, 14.5f).x, p(3.2f, 14.5f).y)
        lineTo(p(5.6f, 9.2f).x, p(5.6f, 9.2f).y)
        lineTo(p(8.2f, 7.6f).x, p(8.2f, 7.6f).y)
        lineTo(p(15.8f, 7.6f).x, p(15.8f, 7.6f).y)
        lineTo(p(18.4f, 9.2f).x, p(18.4f, 9.2f).y)
        lineTo(p(20.8f, 14.5f).x, p(20.8f, 14.5f).y)
        close()
    }
    drawPath(body, color, style = stroke)
    drawCircle(color, radius = 1.9f * unit, center = p(7.6f, 17.4f), style = stroke)
    drawCircle(color, radius = 1.9f * unit, center = p(16.4f, 17.4f), style = stroke)
}

/** A checked box and three rules. */
private fun DrawScope.drawChecklist(color: Color, stroke: Stroke, p: (Float, Float) -> Offset) {
    drawRoundRect(
        color = color,
        topLeft = p(3f, 3.5f),
        size = Size(7.5f * (p(1f, 1f).x - p(0f, 0f).x), 7.5f * (p(1f, 1f).y - p(0f, 0f).y)),
        cornerRadius = CornerRadius(2f * (p(1f, 1f).x - p(0f, 0f).x)),
        style = stroke,
    )
    tick(color, stroke, p(4.8f, 7.2f), p(6.3f, 9f), p(9f, 5.2f))
    line(color, p(13.5f, 5.2f), p(21f, 5.2f), stroke)
    line(color, p(13.5f, 10.5f), p(21f, 10.5f), stroke)
    line(color, p(3f, 16f), p(21f, 16f), stroke)
    line(color, p(3f, 20.2f), p(15.5f, 20.2f), stroke)
}

/** A prompt chevron and a cursor rule. */
private fun DrawScope.drawTerminal(color: Color, stroke: Stroke, p: (Float, Float) -> Offset) {
    val chevron = Path().apply {
        moveTo(p(4f, 5.5f).x, p(4f, 5.5f).y)
        lineTo(p(11f, 12f).x, p(11f, 12f).y)
        lineTo(p(4f, 18.5f).x, p(4f, 18.5f).y)
    }
    drawPath(chevron, color, style = stroke)
    line(color, p(13.2f, 18.5f), p(21f, 18.5f), stroke)
}

/** Three stacked discs: a top ellipse, two lower rims, two uprights. */
private fun DrawScope.drawDatabase(
    color: Color,
    stroke: Stroke,
    unit: Float,
    p: (Float, Float) -> Offset,
) {
    drawOval(color, topLeft = p(4f, 3.4f), size = Size(16f * unit, 6.4f * unit), style = stroke)
    drawArc(
        color,
        startAngle = 0f,
        sweepAngle = 180f,
        useCenter = false,
        topLeft = p(4f, 11.8f),
        size = Size(16f * unit, 6.4f * unit),
        style = stroke,
    )
    drawArc(
        color,
        startAngle = 0f,
        sweepAngle = 180f,
        useCenter = false,
        topLeft = p(4f, 16.2f),
        size = Size(16f * unit, 6.4f * unit),
        style = stroke,
    )
    line(color, p(4f, 6.6f), p(4f, 19.4f), stroke)
    line(color, p(20f, 6.6f), p(20f, 19.4f), stroke)
}

private fun DrawScope.drawChevron(color: Color, stroke: Stroke, p: (Float, Float) -> Offset) {
    val path = Path().apply {
        moveTo(p(9.5f, 5.5f).x, p(9.5f, 5.5f).y)
        lineTo(p(16f, 12f).x, p(16f, 12f).y)
        lineTo(p(9.5f, 18.5f).x, p(9.5f, 18.5f).y)
    }
    drawPath(path, color, style = stroke)
}

private fun DrawScope.drawBack(color: Color, stroke: Stroke, p: (Float, Float) -> Offset) {
    val path = Path().apply {
        moveTo(p(14.5f, 5.5f).x, p(14.5f, 5.5f).y)
        lineTo(p(8f, 12f).x, p(8f, 12f).y)
        lineTo(p(14.5f, 18.5f).x, p(14.5f, 18.5f).y)
    }
    drawPath(path, color, style = stroke)
}

/** A circular arrow with a folded head. */
private fun DrawScope.drawRefresh(
    color: Color,
    stroke: Stroke,
    unit: Float,
    p: (Float, Float) -> Offset,
) {
    drawArc(
        color,
        startAngle = 40f,
        sweepAngle = 285f,
        useCenter = false,
        topLeft = p(4.5f, 4.5f),
        size = Size(15f * unit, 15f * unit),
        style = stroke,
    )
    val head = Path().apply {
        moveTo(p(15.5f, 2.4f).x, p(15.5f, 2.4f).y)
        lineTo(p(15.8f, 7.4f).x, p(15.8f, 7.4f).y)
        lineTo(p(11f, 6.6f).x, p(11f, 6.6f).y)
    }
    drawPath(head, color, style = stroke)
}

private fun DrawScope.drawAlert(color: Color, stroke: Stroke, p: (Float, Float) -> Offset) {
    line(color, p(12f, 3.5f), p(12f, 14f), stroke)
    drawCircle(color, radius = 1.35f * (p(1f, 1f).x - p(0f, 0f).x), center = p(12f, 19.4f))
}

private fun DrawScope.drawBolt(color: Color, stroke: Stroke, p: (Float, Float) -> Offset) {
    val path = Path().apply {
        moveTo(p(13.2f, 2.5f).x, p(13.2f, 2.5f).y)
        lineTo(p(5.2f, 13.6f).x, p(5.2f, 13.6f).y)
        lineTo(p(11.2f, 13.6f).x, p(11.2f, 13.6f).y)
        lineTo(p(10.4f, 21.5f).x, p(10.4f, 21.5f).y)
        lineTo(p(18.8f, 10.2f).x, p(18.8f, 10.2f).y)
        lineTo(p(12.6f, 10.2f).x, p(12.6f, 10.2f).y)
        close()
    }
    drawPath(path, color, style = stroke)
}

/** A dot with three arcs opening right: a live radio link. */
private fun DrawScope.drawSignal(
    color: Color,
    stroke: Stroke,
    unit: Float,
    p: (Float, Float) -> Offset,
) {
    drawCircle(color, radius = 1.6f * unit, center = p(5.6f, 12f))
    for (radius in listOf(4.2f, 7.6f, 11f)) {
        drawArc(
            color,
            startAngle = -50f,
            sweepAngle = 100f,
            useCenter = false,
            topLeft = Offset(p(5.6f, 12f).x - radius * unit, p(5.6f, 12f).y - radius * unit),
            size = Size(radius * 2 * unit, radius * 2 * unit),
            style = stroke,
        )
    }
}

private fun DrawScope.drawFolder(color: Color, stroke: Stroke, p: (Float, Float) -> Offset) {
    val path = Path().apply {
        moveTo(p(3f, 6.5f).x, p(3f, 6.5f).y)
        lineTo(p(9.6f, 6.5f).x, p(9.6f, 6.5f).y)
        lineTo(p(11.8f, 9.4f).x, p(11.8f, 9.4f).y)
        lineTo(p(21f, 9.4f).x, p(21f, 9.4f).y)
        lineTo(p(21f, 19.5f).x, p(21f, 19.5f).y)
        lineTo(p(3f, 19.5f).x, p(3f, 19.5f).y)
        close()
    }
    drawPath(path, color, style = stroke)
}

private fun DrawScope.drawSend(color: Color, stroke: Stroke, p: (Float, Float) -> Offset) {
    line(color, p(4f, 20f), p(20f, 12f), stroke)
    line(color, p(20f, 12f), p(4f, 4f), stroke)
    line(color, p(4f, 4f), p(4f, 10f), stroke)
    line(color, p(4f, 10f), p(13f, 12f), stroke)
}

private fun DrawScope.line(color: Color, from: Offset, to: Offset, stroke: Stroke) {
    drawLine(color, from, to, strokeWidth = stroke.width, cap = stroke.cap)
}

private fun DrawScope.tick(
    color: Color,
    stroke: Stroke,
    first: Offset,
    middle: Offset,
    last: Offset,
) {
    val path = Path().apply {
        moveTo(first.x, first.y)
        lineTo(middle.x, middle.y)
        lineTo(last.x, last.y)
    }
    drawPath(path, color, style = stroke)
}

/** Rounded rectangle with the icon's stroke weight, corners from two points. */
private fun DrawScope.strokedRoundRect(
    color: Color,
    topLeft: Offset,
    bottomRight: Offset,
    radius: Float,
    stroke: Stroke,
) {
    drawRoundRect(
        color = color,
        topLeft = topLeft,
        size = Size(bottomRight.x - topLeft.x, bottomRight.y - topLeft.y),
        cornerRadius = CornerRadius(radius, radius),
        style = stroke,
    )
}
