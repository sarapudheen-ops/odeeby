package com.odeeby.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.odeeby.app.ui.theme.Odeeby
import com.odeeby.app.ui.theme.OdeebyType

/**
 * A dial for one live value.
 *
 * The arc is decoration around a number that is always printed in full, so the
 * gauge never becomes the only way to read a value. The sweep starts at 7
 * o'clock and runs 260 degrees, the layout every dashboard tachometer uses, so
 * the needle position reads without a legend.
 */
@Composable
fun Gauge(
    fraction: Float,
    value: String,
    unit: String,
    label: String,
    modifier: Modifier = Modifier,
    diameter: Dp = 132.dp,
    tone: Tone = Tone.Accent,
) {
    val colors = toneColors(tone)
    // Token reads are @Composable, so they cannot happen inside DrawScope.
    val track = Odeeby.colors.surfaceRaised
    val animated by animateFloatAsState(
        targetValue = fraction.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 420),
        label = "gauge",
    )
    Box(modifier = modifier.size(diameter), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.size(diameter)) {
            val stroke = size.minDimension * 0.075f
            val inset = stroke / 2f + 1.dp.toPx()
            val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
            val topLeft = Offset(inset, inset)
            drawArc(
                color = track,
                startAngle = START,
                sweepAngle = SWEEP,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            if (animated > 0.001f) {
                drawArc(
                    color = colors.content,
                    startAngle = START,
                    sweepAngle = SWEEP * animated,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
            }
        }
        Column(
            modifier = Modifier.width(diameter),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = value,
                style = OdeebyType.gaugeValue,
                color = Odeeby.colors.text,
                textAlign = TextAlign.Center,
            )
            Text(text = unit, style = OdeebyType.micro, color = Odeeby.colors.dim)
            Text(
                text = label,
                style = OdeebyType.micro,
                color = Odeeby.colors.faint,
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
        }
    }
}

private const val START = 140f
private const val SWEEP = 260f
