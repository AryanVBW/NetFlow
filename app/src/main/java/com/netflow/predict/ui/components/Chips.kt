package com.netflow.predict.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.netflow.predict.R
import com.netflow.predict.engine.intel.DomainCategory
import com.netflow.predict.ui.state.ConnectionFlag
import com.netflow.predict.ui.theme.*

// ═════════════════════════════════════════════════════════════════════════════
//  Chips and indicators: category, protocol, flags, live status.
// ═════════════════════════════════════════════════════════════════════════════

// ── Category & protocol ──────────────────────────────────────────────────────

/** Destination category in its category colour, e.g. "Advertising". */
@Composable
fun CategoryChip(category: DomainCategory, modifier: Modifier = Modifier) {
    ToneBadge(
        text = stringResource(category.labelRes),
        tone = NetFlowTheme.colors.categoryTone(category),
        modifier = modifier,
    )
}

/** Neutral outlined label for a protocol, e.g. "TLS 1.3", "QUIC", "HTTP". */
@Composable
fun ProtocolChip(label: String, modifier: Modifier = Modifier) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = modifier
            .border(
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = PillShape,
            )
            .padding(horizontal = Spacing.sm, vertical = 2.dp),
    )
}

// ── Flags ────────────────────────────────────────────────────────────────────

/** A flag as a labelled pill: icon and short name in the flag's tone. */
@Composable
fun FlagChip(flag: ConnectionFlag, modifier: Modifier = Modifier) {
    ToneBadge(
        text = stringResource(flag.labelRes),
        tone = flagTone(flag),
        icon = flag.icon,
        modifier = modifier,
    )
}

/**
 * Compact row of flag icons, most important first, with "+n" when more than [maxIcons].
 * Read by accessibility services as one comma-separated list of flag names.
 */
@Composable
fun FlagIconRow(
    flags: Set<ConnectionFlag>,
    modifier: Modifier = Modifier,
    maxIcons: Int = 4,
    iconSize: Dp = IconSize.xs + 2.dp,
) {
    if (flags.isEmpty()) return
    val ordered = remember(flags) { flags.byImportance() }
    val names = ordered.map { stringResource(it.labelRes) }
    val description = stringResource(R.string.common_flags_description, names.joinToString())
    Row(
        modifier = modifier.clearAndSetSemantics { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ordered.take(maxIcons).forEach { flag ->
            Icon(
                imageVector = flag.icon,
                contentDescription = null,
                tint = flagTone(flag).content,
                modifier = Modifier.size(iconSize),
            )
        }
        val hidden = ordered.size - maxIcons
        if (hidden > 0) {
            Text(
                text = stringResource(R.string.common_more_count, hidden),
                style = NetFlowTheme.type.numberCaption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ── Live status ──────────────────────────────────────────────────────────────

/** Dot in [color]; with [pulsing] a soft halo breathes around it to show live activity. */
@Composable
fun StatusDot(
    color: Color,
    modifier: Modifier = Modifier,
    pulsing: Boolean = false,
    dotSize: Dp = 8.dp,
) {
    val haloAlpha = if (pulsing) {
        val transition = rememberInfiniteTransition(label = "statusDot")
        transition.animateFloat(
            initialValue = HaloStartAlpha,
            targetValue = 0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1_600, easing = LinearOutSlowInEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "statusDotHalo",
        )
    } else {
        null
    }
    Box(
        modifier = modifier
            .size(dotSize * 2)
            .drawBehind {
                val alpha = haloAlpha?.value ?: 0f
                if (alpha > 0f) {
                    val progress = 1f - alpha / HaloStartAlpha
                    drawCircle(
                        color = color.copy(alpha = alpha),
                        radius = (dotSize.toPx() / 2) * (1f + progress),
                    )
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(dotSize)
                .background(color = color, shape = PillShape),
        )
    }
}

private const val HaloStartAlpha = 0.45f

/** "Live" marker for connections that are still open. Static, so long lists don't animate. */
@Composable
fun LiveIndicator(modifier: Modifier = Modifier) {
    val tone = NetFlowTheme.colors.safe
    val label = stringResource(R.string.common_live)
    Row(
        modifier = modifier.semantics(mergeDescendants = true) { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        StatusDot(color = tone.content, dotSize = 6.dp)
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tone.content,
        )
    }
}
