package com.netflow.predict.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.netflow.predict.ui.state.ConnectionFlag
import com.netflow.predict.ui.state.RiskLevel
import com.netflow.predict.ui.state.Severity
import com.netflow.predict.ui.theme.*

// ═════════════════════════════════════════════════════════════════════════════
//  Tone lookups for risk, severity and flags, and the badges that use them.
// ═════════════════════════════════════════════════════════════════════════════

// ── Tones ────────────────────────────────────────────────────────────────────

/** Tone of a risk level: green, amber, red; neutral when not rated. */
@Composable
@ReadOnlyComposable
fun riskTone(level: RiskLevel): ColorTone {
    val colors = NetFlowTheme.colors
    return when (level) {
        RiskLevel.UNKNOWN -> colors.neutral
        RiskLevel.LOW -> colors.safe
        RiskLevel.MEDIUM -> colors.warning
        RiskLevel.HIGH -> colors.danger
    }
}

/** Foreground colour of a risk level, for charts, gauges and borders. */
@Composable
@ReadOnlyComposable
fun riskColor(level: RiskLevel): Color = riskTone(level).content

/** Tone of an alert or explanation severity: grey → blue → amber → red. */
@Composable
@ReadOnlyComposable
fun severityTone(severity: Severity): ColorTone {
    val colors = NetFlowTheme.colors
    return when (severity) {
        Severity.INFO -> colors.neutral
        Severity.LOW -> colors.info
        Severity.MEDIUM -> colors.warning
        Severity.HIGH -> colors.danger
    }
}

/** Tone of a connection flag. Tracker and AI flags reuse their category colours. */
@Composable
@ReadOnlyComposable
fun flagTone(flag: ConnectionFlag): ColorTone {
    val colors = NetFlowTheme.colors
    return when (flag) {
        ConnectionFlag.TRACKER -> colors.categoryAdvertising
        ConnectionFlag.AI_SERVICE -> colors.categoryAi
        ConnectionFlag.CLEARTEXT, ConnectionFlag.LARGE_UPLOAD -> colors.warning
        ConnectionFlag.PII, ConnectionFlag.BLOCKED -> colors.danger
        ConnectionFlag.BACKGROUND, ConnectionFlag.DNS_BYPASS -> colors.info
        ConnectionFlag.ECH, ConnectionFlag.DIRECT_IP -> colors.neutral
    }
}

// ── Badges ───────────────────────────────────────────────────────────────────

/** Small pill: optional icon and a short label on a tinted container. */
@Composable
fun ToneBadge(
    text: String,
    tone: ColorTone,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    Row(
        modifier = modifier
            .background(color = tone.container, shape = PillShape)
            .padding(start = if (icon != null) 6.dp else Spacing.sm, end = Spacing.sm, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tone.content,
                modifier = Modifier.size(IconSize.xs),
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = tone.content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Risk level as a coloured pill: "Low risk", "High risk", "Not rated". */
@Composable
fun RiskBadge(level: RiskLevel, modifier: Modifier = Modifier) {
    ToneBadge(text = stringResource(level.labelRes), tone = riskTone(level), modifier = modifier)
}

/** Severity as a coloured pill with its icon. */
@Composable
fun SeverityBadge(severity: Severity, modifier: Modifier = Modifier) {
    ToneBadge(
        text = stringResource(severity.labelRes),
        tone = severityTone(severity),
        icon = severity.icon,
        modifier = modifier,
    )
}

/** Round tinted container holding an icon, used as the leading element of alert and issue rows. */
@Composable
fun ToneIcon(
    icon: ImageVector,
    tone: ColorTone,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    Box(
        modifier = modifier
            .size(IconSize.appRow)
            .background(color = tone.container, shape = MaterialTheme.shapes.medium),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tone.content,
            modifier = Modifier.size(IconSize.md - 2.dp),
        )
    }
}
