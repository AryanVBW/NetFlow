package com.netflow.predict.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.netflow.predict.R
import com.netflow.predict.engine.intel.DomainCategory
import com.netflow.predict.ui.state.*
import com.netflow.predict.ui.theme.*

// ═════════════════════════════════════════════════════════════════════════════
//  List rows shared by several screens: connections, DNS queries, alerts,
//  destinations and apps.
// ═════════════════════════════════════════════════════════════════════════════

private const val Separator = " · "

// ── Byte counters ────────────────────────────────────────────────────────────

/** Right-aligned "↑ sent / ↓ received" pair, read as "Sent …, received …". */
@Composable
fun BytesPair(
    sent: Long,
    received: Long,
    modifier: Modifier = Modifier,
) {
    val sentText = formatBytes(sent)
    val receivedText = formatBytes(received)
    val description = stringResource(R.string.common_bytes_description, sentText, receivedText)
    Column(
        modifier = modifier.clearAndSetSemantics { contentDescription = description },
        horizontalAlignment = Alignment.End,
    ) {
        Text(
            text = stringResource(R.string.common_up_value, sentText),
            style = NetFlowTheme.type.numberSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        Text(
            text = stringResource(R.string.common_down_value, receivedText),
            style = NetFlowTheme.type.numberSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

// ── Connections ──────────────────────────────────────────────────────────────

/**
 * One connection: app icon, destination (host or IP:port), app · protocol · time,
 * category and flag icons, bytes both ways. Open connections are marked live.
 */
@Composable
fun ConnectionRow(
    item: ConnectionItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showApp: Boolean = true,
) {
    val destination = item.host ?: formatEndpoint(item.dstIp, item.dstPort)
    val appLabel = item.app?.label ?: stringResource(R.string.common_unknown_app)
    val details = buildList {
        if (showApp) add(appLabel)
        add(item.protocolLabel)
        add(formatListTime(item.startTime))
    }.joinToString(Separator)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickableRow(onClick = onClick, onClickLabel = stringResource(R.string.common_open_details))
            .padding(horizontal = Spacing.card, vertical = Spacing.md),
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        AppIcon(app = item.app, modifier = Modifier.padding(top = 2.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = destination,
                style = NetFlowTheme.type.mono,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                Text(
                    text = details,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (item.isActive) LiveIndicator()
            }
            if (item.category != DomainCategory.UNKNOWN || item.flags.isNotEmpty() || item.organization != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    modifier = Modifier.padding(top = 2.dp),
                ) {
                    if (item.category != DomainCategory.UNKNOWN) CategoryChip(item.category)
                    if (item.organization != null) {
                        Text(
                            text = item.organization,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    FlagIconRow(flags = item.flags)
                }
            }
        }
        BytesPair(sent = item.bytesSent, received = item.bytesReceived)
    }
}

// ── DNS ──────────────────────────────────────────────────────────────────────

/** One DNS query. Tapping expands the answers. Blocked and failed lookups are badged. */
@Composable
fun DnsRow(item: DnsItem, modifier: Modifier = Modifier) {
    var expanded by rememberSaveable(item.id) { mutableStateOf(false) }
    val rotation by animateFloatAsState(targetValue = if (expanded) 180f else 0f, label = "dnsExpand")
    val appLabel = item.app?.label ?: stringResource(R.string.common_unknown_app)
    val details = buildList {
        add(appLabel)
        add(item.queryType)
        item.latencyMs?.let { add(stringResource(R.string.format_duration_ms, it)) }
        add(formatListTime(item.timestamp))
    }.joinToString(Separator)
    val failed = item.responseCode != null && item.responseCode != "NOERROR"
    val stateText = stringResource(if (expanded) R.string.common_expanded else R.string.common_collapsed)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickableRow(
                onClick = { expanded = !expanded },
                onClickLabel = stringResource(if (expanded) R.string.dns_hide_answers else R.string.dns_show_answers),
            )
            .semantics { stateDescription = stateText }
            .padding(horizontal = Spacing.card, vertical = Spacing.md),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            AppIcon(app = item.app, modifier = Modifier.padding(top = 2.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = item.domain,
                    style = NetFlowTheme.type.mono,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = details,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val showBadges = item.blocked || failed || item.category != DomainCategory.UNKNOWN
                if (showBadges) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                        modifier = Modifier.padding(top = 2.dp),
                    ) {
                        if (item.blocked) {
                            ToneBadge(
                                text = stringResource(R.string.dns_blocked),
                                tone = NetFlowTheme.colors.danger,
                                icon = ConnectionFlag.BLOCKED.icon,
                            )
                        } else if (failed) {
                            ToneBadge(text = item.responseCode.orEmpty(), tone = NetFlowTheme.colors.warning)
                        }
                        if (item.category != DomainCategory.UNKNOWN) CategoryChip(item.category)
                    }
                }
            }
            Icon(
                imageVector = Icons.Outlined.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .rotate(rotation),
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = IconSize.appRow + Spacing.md, top = Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.xxs),
            ) {
                OverlineLabel(text = stringResource(R.string.dns_answers))
                if (item.answers.isEmpty()) {
                    Text(
                        text = stringResource(R.string.dns_no_answers),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    item.answers.forEach { answer ->
                        Text(
                            text = answer,
                            style = NetFlowTheme.type.monoSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

// ── Alerts ───────────────────────────────────────────────────────────────────

/**
 * One alert: severity-tinted type icon, title (bold while unread), description, app and time.
 */
@Composable
fun AlertRow(
    alert: AlertItem,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    descriptionLines: Int = 2,
) {
    val now = LocalNow.current
    val tone = severityTone(alert.severity)
    val severityLabel = stringResource(alert.severity.labelRes)
    val unreadLabel = stringResource(R.string.common_unread)
    val context = listOfNotNull(alert.app?.label, alert.domain).joinToString(Separator)
    val clickModifier = if (onClick != null) {
        Modifier.clickableRow(onClick = onClick, onClickLabel = stringResource(R.string.common_open_details))
    } else {
        Modifier
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(clickModifier)
            .semantics(mergeDescendants = true) {
                stateDescription = if (alert.isRead) severityLabel else "$unreadLabel, $severityLabel"
            }
            .padding(horizontal = Spacing.card, vertical = Spacing.md),
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        ToneIcon(icon = alert.type.icon, tone = tone)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = alert.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (alert.isRead) FontWeight.Medium else FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(Spacing.sm))
                Text(
                    text = formatRelativeTime(alert.timestamp, now),
                    style = NetFlowTheme.type.numberCaption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                if (!alert.isRead) {
                    Spacer(Modifier.width(Spacing.sm))
                    Box(
                        Modifier
                            .size(8.dp)
                            .background(color = MaterialTheme.colorScheme.primary, shape = PillShape),
                    )
                }
            }
            Text(
                text = alert.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = descriptionLines,
                overflow = TextOverflow.Ellipsis,
            )
            if (context.isNotEmpty()) {
                Text(
                    text = context,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

// ── Destinations ─────────────────────────────────────────────────────────────

/** One destination domain with its category, organisation, reach and bytes both ways. */
@Composable
fun DomainRow(
    domain: DomainUsage,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    showApps: Boolean = true,
) {
    val tone = NetFlowTheme.colors.categoryTone(domain.category)
    val details = buildList {
        domain.organization?.let { add(it) }
        if (showApps) add(pluralString(R.plurals.common_apps_count, domain.apps))
        add(pluralString(R.plurals.common_connections_count, domain.connections))
    }.joinToString(Separator)
    val clickModifier = if (onClick != null) {
        Modifier.clickableRow(onClick = onClick, onClickLabel = stringResource(R.string.common_show_activity))
    } else {
        Modifier
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(clickModifier)
            .padding(horizontal = Spacing.card, vertical = Spacing.md),
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(10.dp)
                .background(color = tone.content, shape = PillShape),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = domain.domain,
                style = NetFlowTheme.type.mono,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                if (domain.category != DomainCategory.UNKNOWN) CategoryChip(domain.category)
                Text(
                    text = details,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        BytesPair(sent = domain.bytesSent, received = domain.bytesReceived)
    }
}

// ── Apps ─────────────────────────────────────────────────────────────────────

/**
 * One app with its upload volume and a bar showing its share relative to [maxBytesSent].
 */
@Composable
fun AppUsageRow(
    usage: AppUsage,
    maxBytesSent: Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val share = if (maxBytesSent > 0) usage.bytesSent.toFloat() / maxBytesSent else 0f
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickableRow(onClick = onClick, onClickLabel = stringResource(R.string.common_open_details))
            .padding(horizontal = Spacing.card, vertical = Spacing.md),
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(app = usage.app)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs + 2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = usage.app.label,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(Spacing.sm))
                Text(
                    text = stringResource(R.string.common_up_value, formatBytes(usage.bytesSent)),
                    style = NetFlowTheme.type.numberSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.End,
                )
            }
            LinearProgressIndicator(
                progress = { share.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clearAndSetSemantics {},
                color = NetFlowTheme.colors.upload,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
            Text(
                text = buildList {
                    add(stringResource(R.string.common_received_value, formatBytes(usage.bytesReceived)))
                    add(pluralString(R.plurals.common_connections_count, usage.connections))
                }.joinToString(Separator),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
