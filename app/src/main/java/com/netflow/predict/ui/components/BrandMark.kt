package com.netflow.predict.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// ═════════════════════════════════════════════════════════════════════════════
//  NetFlow brand mark: a shield carrying a pulse line (same geometry as the
//  launcher icon), drawn in the theme accent.
// ═════════════════════════════════════════════════════════════════════════════

/** Design grid of the mark's path data. */
private const val MarkViewport = 24f

private const val ShieldPathData =
    "M12,2.2 L19.6,5.1 C19.9,5.2 20,5.5 20,5.8 L20,11 C20,16.2 16.7,20.4 12.3,21.8 " +
        "C12.1,21.9 11.9,21.9 11.7,21.8 C7.3,20.4 4,16.2 4,11 L4,5.8 C4,5.5 4.1,5.2 4.4,5.1 Z"

private const val PulsePathData = "M7.2,12.6 L9.4,12.6 L10.9,9.2 L13.1,15.4 L14.6,12.6 L16.8,12.6"

/** Decorative brand mark; place the app name next to it for screen readers. */
@Composable
fun BrandMark(modifier: Modifier = Modifier, size: Dp = 56.dp) {
    val shield = remember { PathParser().parsePathString(ShieldPathData).toPath() }
    val pulse = remember { PathParser().parsePathString(PulsePathData).toPath() }
    val accent = MaterialTheme.colorScheme.primary
    val onAccent = MaterialTheme.colorScheme.onPrimary
    Canvas(
        modifier = modifier
            .size(size)
            .clearAndSetSemantics {},
    ) {
        scale(scale = this.size.minDimension / MarkViewport, pivot = Offset.Zero) {
            drawPath(
                path = shield,
                brush = Brush.verticalGradient(
                    colors = listOf(accent, accent.copy(alpha = 0.78f)),
                    startY = 0f,
                    endY = MarkViewport,
                ),
            )
            drawPath(
                path = pulse,
                color = onAccent,
                style = Stroke(width = 1.7f, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }
}
