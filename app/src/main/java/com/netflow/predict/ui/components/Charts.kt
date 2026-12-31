package com.netflow.predict.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.netflow.predict.R
import com.netflow.predict.ui.state.ThroughputPoint
import com.netflow.predict.ui.state.UsageBucket
import com.netflow.predict.ui.theme.*
import kotlin.math.max
import kotlin.math.roundToInt

// ═════════════════════════════════════════════════════════════════════════════
//  Charts: live throughput (up/down areas), usage bars, sparkline, legend.
//  Time runs left to right, mirrored in right-to-left layouts.
// ═════════════════════════════════════════════════════════════════════════════

// ── Scale ────────────────────────────────────────────────────────────────────

/** Smallest y-axis maximum for rates, so an idle device does not amplify noise. */
private const val MinRateScale = 1_000f

/** Rounds [value] up to 1, 2 or 5 × 10ⁿ so axis labels read cleanly. */
internal fun niceCeiling(value: Float): Float {
    if (value <= 0f) return 1f
    var magnitude = 1f
    while (magnitude * 10f <= value) magnitude *= 10f
    while (magnitude > value) magnitude /= 10f
    val steps = floatArrayOf(1f, 2f, 5f, 10f)
    return steps.first { it * magnitude >= value } * magnitude
}

// ── Throughput ───────────────────────────────────────────────────────────────

/**
 * Live throughput over the last [windowSize] one-second samples: download as a filled
 * area, upload as a line with a lighter fill. The y-scale eases when the peak changes.
 */
@Composable
fun ThroughputChart(
    points: List<ThroughputPoint>,
    modifier: Modifier = Modifier,
    windowSize: Int = 60,
    height: Dp = 120.dp,
) {
    val colors = NetFlowTheme.colors
    val peak = remember(points) {
        points.maxOfOrNull { max(it.upBps, it.downBps) }?.toFloat() ?: 0f
    }
    val targetScale = niceCeiling(max(peak, MinRateScale))
    val scale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = tween(durationMillis = Motion.DurationLong, easing = Motion.StandardEasing),
        label = "throughputScale",
    )
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val description = stringResource(R.string.chart_throughput_description, formatRate(peak.toLong()))
    val visible = points.takeLast(windowSize)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clearAndSetSemantics { contentDescription = description },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawGrid(color = colors.chartGrid)
            if (visible.isEmpty()) return@Canvas
            val download = visible.map { it.downBps.toFloat() }
            val upload = visible.map { it.upBps.toFloat() }
            drawSeries(
                values = download,
                windowSize = windowSize,
                scale = scale,
                color = colors.download,
                fillAlpha = 0.28f,
                rtl = rtl,
            )
            drawSeries(
                values = upload,
                windowSize = windowSize,
                scale = scale,
                color = colors.upload,
                fillAlpha = 0.16f,
                rtl = rtl,
            )
        }
        Text(
            text = formatRate(targetScale.toLong()),
            style = NetFlowTheme.type.numberCaption,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(if (rtl) Alignment.TopEnd else Alignment.TopStart),
        )
    }
}

private fun DrawScope.drawGrid(color: Color) {
    val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
    val stroke = 1.dp.toPx()
    listOf(0f, 0.5f).forEach { fraction ->
        val y = size.height * fraction + stroke / 2
        drawLine(
            color = color,
            start = Offset(0f, y),
            end = Offset(size.width, y),
            strokeWidth = stroke,
            pathEffect = dash,
        )
    }
    drawLine(
        color = color,
        start = Offset(0f, size.height - stroke / 2),
        end = Offset(size.width, size.height - stroke / 2),
        strokeWidth = stroke,
    )
}

/** Draws one smoothed series aligned to the right edge (newest sample last). */
private fun DrawScope.drawSeries(
    values: List<Float>,
    windowSize: Int,
    scale: Float,
    color: Color,
    fillAlpha: Float,
    rtl: Boolean,
) {
    if (values.isEmpty()) return
    val step = size.width / (windowSize - 1).coerceAtLeast(1)
    val firstSlot = windowSize - values.size
    val strokeWidth = 2.dp.toPx()
    val usableHeight = size.height - strokeWidth
    fun xAt(index: Int): Float {
        val x = (firstSlot + index) * step
        return if (rtl) size.width - x else x
    }
    fun yAt(value: Float): Float = size.height - strokeWidth / 2 - (value / scale).coerceIn(0f, 1f) * usableHeight

    val line = Path().apply {
        moveTo(xAt(0), yAt(values[0]))
        for (i in 1 until values.size) {
            val startX = xAt(i - 1)
            val endX = xAt(i)
            val midX = (startX + endX) / 2
            // Horizontal control points: smooth, and never overshoots between samples.
            cubicTo(
                x1 = midX,
                y1 = yAt(values[i - 1]),
                x2 = midX,
                y2 = yAt(values[i]),
                x3 = endX,
                y3 = yAt(values[i]),
            )
        }
    }
    val area = Path().apply {
        addPath(line)
        lineTo(xAt(values.lastIndex), size.height)
        lineTo(xAt(0), size.height)
        close()
    }
    drawPath(
        path = area,
        brush = Brush.verticalGradient(
            colors = listOf(color.copy(alpha = fillAlpha), color.copy(alpha = 0f)),
            startY = 0f,
            endY = size.height,
        ),
    )
    drawPath(
        path = line,
        color = color,
        style = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
}

// ── Usage bars ───────────────────────────────────────────────────────────────

/**
 * Stacked bars of received (bottom) and sent (top) bytes per bucket, oldest first.
 * Tapping a bar highlights it and shows its values above the chart; tapping it again clears
 * the selection. Every [labelEvery]-th bucket is labelled on the x-axis with [label].
 *
 * @param description accessibility summary of the whole chart.
 */
@Composable
fun UsageBarChart(
    buckets: List<UsageBucket>,
    label: @Composable (UsageBucket) -> String,
    description: String,
    modifier: Modifier = Modifier,
    labelEvery: Int = 1,
    height: Dp = 132.dp,
) {
    val colors = NetFlowTheme.colors
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val peak = remember(buckets) { buckets.maxOfOrNull { it.bytesSent + it.bytesReceived } ?: 0L }
    val scale = niceCeiling(max(peak.toFloat(), 1f))
    var selected by remember(buckets.size) { mutableIntStateOf(-1) }
    val grow = remember { Animatable(0f) }
    LaunchedEffect(peak > 0) {
        if (peak > 0) grow.animateTo(1f, tween(durationMillis = Motion.DurationLong, easing = Motion.EnterEasing))
    }
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val selectedBucket = buckets.getOrNull(selected)

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selectedBucket != null) {
                Text(
                    text = stringResource(
                        R.string.chart_bucket_value,
                        label(selectedBucket),
                        formatBytes(selectedBucket.bytesSent),
                        formatBytes(selectedBucket.bytesReceived),
                    ),
                    style = NetFlowTheme.type.numberCaption,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            } else {
                Text(
                    text = formatBytes(scale.toLong()),
                    style = NetFlowTheme.type.numberCaption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(height)
                .semantics { contentDescription = description }
                .pointerInput(buckets.size, rtl) {
                    detectTapGestures { offset ->
                        if (buckets.isEmpty()) return@detectTapGestures
                        val slot = size.width.toFloat() / buckets.size
                        val raw = (offset.x / slot).toInt().coerceIn(0, buckets.lastIndex)
                        val index = if (rtl) buckets.lastIndex - raw else raw
                        selected = if (selected == index) -1 else index
                    }
                },
        ) {
            drawGrid(color = colors.chartGrid)
            if (buckets.isEmpty()) return@Canvas
            val slot = size.width / buckets.size
            val barWidth = (slot * 0.62f).coerceAtMost(28.dp.toPx())
            val radius = CornerRadius((barWidth / 2).coerceAtMost(4.dp.toPx()))
            buckets.forEachIndexed { index, bucket ->
                val position = if (rtl) buckets.lastIndex - index else index
                val left = position * slot + (slot - barWidth) / 2
                val alpha = if (selected >= 0 && selected != index) 0.45f else 1f
                val total = (bucket.bytesSent + bucket.bytesReceived).toFloat()
                if (total <= 0f) {
                    drawRoundRect(
                        color = trackColor,
                        topLeft = Offset(left, size.height - 2.dp.toPx()),
                        size = Size(barWidth, 2.dp.toPx()),
                        cornerRadius = CornerRadius(1.dp.toPx()),
                    )
                    return@forEachIndexed
                }
                val totalHeight = (total / scale).coerceIn(0f, 1f) * size.height * grow.value
                val sentHeight = totalHeight * (bucket.bytesSent / total)
                val receivedHeight = totalHeight - sentHeight
                drawBarSegment(
                    left = left,
                    top = size.height - receivedHeight,
                    width = barWidth,
                    height = receivedHeight,
                    color = colors.download.copy(alpha = alpha),
                    radius = radius,
                    roundTop = sentHeight <= 0f,
                )
                drawBarSegment(
                    left = left,
                    top = size.height - totalHeight,
                    width = barWidth,
                    height = sentHeight,
                    color = colors.upload.copy(alpha = alpha),
                    radius = radius,
                    roundTop = true,
                )
            }
        }
        Spacer(Modifier.height(Spacing.xs))
        AxisLabels(
            labels = buckets.mapIndexed { index, bucket ->
                if (index % labelEvery == 0) label(bucket) else null
            },
            rtl = rtl,
        )
    }
}

private fun DrawScope.drawBarSegment(
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    color: Color,
    radius: CornerRadius,
    roundTop: Boolean,
) {
    if (height <= 0f) return
    val path = Path().apply {
        addRoundRect(
            RoundRect(
                left = left,
                top = top,
                right = left + width,
                bottom = top + height,
                topLeftCornerRadius = if (roundTop) radius else CornerRadius.Zero,
                topRightCornerRadius = if (roundTop) radius else CornerRadius.Zero,
                bottomLeftCornerRadius = CornerRadius.Zero,
                bottomRightCornerRadius = CornerRadius.Zero,
            ),
        )
    }
    drawPath(path = path, color = color)
}

/** X-axis labels centred under their bar slots; null entries leave the slot unlabelled. */
@Composable
private fun AxisLabels(labels: List<String?>, rtl: Boolean) {
    val style = NetFlowTheme.type.numberCaption
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Layout(
        modifier = Modifier
            .fillMaxWidth()
            .clearAndSetSemantics {},
        content = {
            labels.forEach { text ->
                Text(text = text.orEmpty(), style = style, color = color, maxLines = 1)
            }
        },
    ) { measurables, constraints ->
        val placeables = measurables.map { it.measure(Constraints()) }
        val width = constraints.maxWidth
        val height = placeables.maxOfOrNull { it.height } ?: 0
        val slot = if (labels.isEmpty()) 0f else width.toFloat() / labels.size
        val positioned = placeables.indices
            .filter { labels[it] != null }
            .map { index ->
                val placeable = placeables[index]
                val position = if (rtl) labels.lastIndex - index else index
                val center = position * slot + slot / 2
                val x = (center - placeable.width / 2f).roundToInt()
                    .coerceIn(0, (width - placeable.width).coerceAtLeast(0))
                x to placeable
            }
            .sortedBy { it.first }
        val gap = Spacing.xs.roundToPx()
        layout(width, height) {
            var nextFree = Int.MIN_VALUE
            positioned.forEach { (x, placeable) ->
                if (x >= nextFree) {
                    placeable.place(x = x, y = 0)
                    nextFree = x + placeable.width + gap
                }
            }
        }
    }
}

// ── Sparkline ────────────────────────────────────────────────────────────────

/** Minimal trend line of [values] (oldest first) with a soft fill. Decorative: no semantics. */
@Composable
fun Sparkline(
    values: List<Long>,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(modifier = modifier.clearAndSetSemantics {}) {
        if (values.size < 2) return@Canvas
        val peak = values.max().coerceAtLeast(1L).toFloat()
        drawSeries(
            values = values.map { it.toFloat() },
            windowSize = values.size,
            scale = peak,
            color = color,
            fillAlpha = 0.22f,
            rtl = rtl,
        )
    }
}

// ── Legend ───────────────────────────────────────────────────────────────────

/** "● Sent  ● Received" legend matching the chart colours. */
@Composable
fun ChartLegend(modifier: Modifier = Modifier) {
    val colors = NetFlowTheme.colors
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(Spacing.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LegendItem(color = colors.upload, label = stringResource(R.string.chart_legend_sent))
        LegendItem(color = colors.download, label = stringResource(R.string.chart_legend_received))
    }
}

@Composable
private fun LegendItem(color: Color, label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs + Spacing.xxs),
    ) {
        Box(
            Modifier
                .size(8.dp)
                .background(color = color, shape = PillShape),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
