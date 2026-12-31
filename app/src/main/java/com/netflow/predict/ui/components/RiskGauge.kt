package com.netflow.predict.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.netflow.predict.R
import com.netflow.predict.ui.state.RiskLevel
import com.netflow.predict.ui.theme.*

// ═════════════════════════════════════════════════════════════════════════════
//  Risk gauge: a 240° arc showing a 0–100 score in the risk colour.
// ═════════════════════════════════════════════════════════════════════════════

private const val GaugeStartAngle = 150f
private const val GaugeSweep = 240f
private const val MaxScore = 100f

/**
 * Arc gauge for a risk [score] (0 = no concerns, 100 = severe). A null score draws only
 * the track and a dash. The sweep eases to its value.
 */
@Composable
fun RiskGauge(
    score: Int?,
    level: RiskLevel,
    modifier: Modifier = Modifier,
    diameter: Dp = 112.dp,
    strokeWidth: Dp = 10.dp,
) {
    val fraction by animateFloatAsState(
        targetValue = ((score ?: 0) / MaxScore).coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = Motion.DurationLong * 2, easing = Motion.EnterEasing),
        label = "riskGauge",
    )
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val sweepColor = riskColor(level)
    val levelLabel = stringResource(level.labelRes)
    val description = if (score != null) {
        stringResource(R.string.risk_gauge_description, score, levelLabel)
    } else {
        stringResource(R.string.risk_gauge_description_none)
    }
    Box(
        modifier = modifier
            .size(diameter)
            .clearAndSetSemantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = strokeWidth.toPx()
            val arcSize = Size(size.width - stroke, size.height - stroke)
            val topLeft = Offset(stroke / 2, stroke / 2)
            drawArc(
                color = trackColor,
                startAngle = GaugeStartAngle,
                sweepAngle = GaugeSweep,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            if (score != null && fraction > 0f) {
                drawArc(
                    color = sweepColor,
                    startAngle = GaugeStartAngle,
                    sweepAngle = GaugeSweep * fraction,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = score?.let { formatCount(it) } ?: stringResource(R.string.common_dash),
                style = NetFlowTheme.type.numberLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.risk_gauge_of_100),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
