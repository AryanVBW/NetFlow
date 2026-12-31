package com.netflow.predict.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.netflow.predict.R
import com.netflow.predict.ui.theme.*

// ═════════════════════════════════════════════════════════════════════════════
//  Empty, error and loading (skeleton) states.
// ═════════════════════════════════════════════════════════════════════════════

// ── Empty & error ────────────────────────────────────────────────────────────

/**
 * Calm, centred explanation of why there is nothing to show, with an optional action.
 * Use [compact] inside cards, the full size for whole screens.
 */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    compact: Boolean = false,
) {
    val tone = NetFlowTheme.colors.neutral
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                horizontal = if (compact) Spacing.lg else Spacing.xxxl,
                vertical = if (compact) Spacing.xl else Spacing.huge,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Box(
            modifier = Modifier
                .size(if (compact) 44.dp else IconSize.illustration)
                .background(color = tone.container, shape = MaterialTheme.shapes.large),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(if (compact) IconSize.md - 2.dp else 30.dp),
            )
        }
        Spacer(Modifier.height(Spacing.xs))
        Text(
            text = title,
            style = if (compact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        if (body != null) {
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(Spacing.xs))
            FilledTonalButton(onClick = onAction) { Text(actionLabel) }
        }
    }
}

/** Something failed to load; offers [onRetry] when given. */
@Composable
fun ErrorState(
    modifier: Modifier = Modifier,
    title: String = stringResource(R.string.common_error_title),
    body: String? = stringResource(R.string.common_error_body),
    onRetry: (() -> Unit)? = null,
    compact: Boolean = false,
) {
    EmptyState(
        icon = Icons.Outlined.ErrorOutline,
        title = title,
        body = body,
        actionLabel = if (onRetry != null) stringResource(R.string.common_retry) else null,
        onAction = onRetry,
        compact = compact,
        modifier = modifier,
    )
}

/** One-line muted message inside a card, e.g. "No alerts in the last 24 hours". */
@Composable
fun InlineEmpty(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = Spacing.md),
    )
}

// ── Skeletons ────────────────────────────────────────────────────────────────

private const val ShimmerDurationMs = 1_300

/** Soft highlight sweeping across a skeleton placeholder. */
fun Modifier.shimmer(): Modifier = composed {
    val colors = NetFlowTheme.colors
    val transition = rememberInfiniteTransition(label = "shimmer")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = ShimmerDurationMs, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmerProgress",
    )
    drawWithContent {
        val width = size.width
        val start = -width + progress * width * 2
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(colors.skeleton, colors.skeletonHighlight, colors.skeleton),
                start = Offset(start, 0f),
                end = Offset(start + width, size.height),
            ),
        )
    }
}

/** Rounded placeholder block. */
@Composable
fun SkeletonBlock(
    modifier: Modifier = Modifier,
    height: Dp = 14.dp,
    shapeRadius: Dp = 6.dp,
) {
    Box(
        modifier = modifier
            .height(height)
            .clip(RoundedCornerShape(shapeRadius))
            .shimmer(),
    )
}

/** Placeholder for a list row: icon square and two text lines. */
@Composable
fun SkeletonListRow(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.card, vertical = Spacing.md),
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SkeletonBlock(modifier = Modifier.size(IconSize.appRow), height = IconSize.appRow, shapeRadius = 12.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            SkeletonBlock(Modifier.fillMaxWidth(0.6f), height = 14.dp)
            SkeletonBlock(Modifier.fillMaxWidth(0.35f), height = 12.dp)
        }
        SkeletonBlock(Modifier.width(48.dp), height = 12.dp)
    }
}

/** Placeholder for a card with a title and a few lines. */
@Composable
fun SkeletonCard(modifier: Modifier = Modifier, height: Dp = 140.dp) {
    NetFlowCard(modifier = modifier.fillMaxWidth()) {
        SkeletonBlock(Modifier.fillMaxWidth(0.4f), height = 16.dp)
        Spacer(Modifier.height(Spacing.lg))
        SkeletonBlock(modifier = Modifier.fillMaxWidth(), height = height - 56.dp, shapeRadius = 10.dp)
    }
}

/**
 * Screen-level loading placeholder: [cards] skeleton cards. Announced once as "Loading".
 */
@Composable
fun SkeletonScreen(modifier: Modifier = Modifier, cards: Int = 3) {
    val loading = stringResource(R.string.common_loading)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.screen, vertical = Spacing.sm)
            .clearAndSetSemantics { contentDescription = loading },
        verticalArrangement = Arrangement.spacedBy(Spacing.section),
    ) {
        repeat(cards) { index -> SkeletonCard(height = if (index == 0) 180.dp else 140.dp) }
    }
}

/** Placeholder for a list: [rows] skeleton rows, announced once as "Loading". */
@Composable
fun SkeletonList(modifier: Modifier = Modifier, rows: Int = 8) {
    val loading = stringResource(R.string.common_loading)
    Column(modifier = modifier.clearAndSetSemantics { contentDescription = loading }) {
        repeat(rows) { SkeletonListRow() }
    }
}

/** Spinner row shown while the next page of a list loads. */
@Composable
fun LoadingMoreRow(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = Spacing.lg),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(IconSize.md), strokeWidth = 2.dp)
    }
}
