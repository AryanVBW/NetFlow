package com.netflow.predict.ui.screens.insights

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.TrackChanges
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.netflow.predict.R
import com.netflow.predict.ui.components.*
import com.netflow.predict.ui.state.*
import com.netflow.predict.ui.theme.*
import com.netflow.predict.ui.viewmodel.InsightsViewModel

// ═════════════════════════════════════════════════════════════════════════════
//  Insights: overall risk, alerts (swipe to dismiss), apps at risk and the
//  7-day privacy report.
// ═════════════════════════════════════════════════════════════════════════════

private const val ReportListSize = 5
private const val VisibleReasons = 2

// ── Route ────────────────────────────────────────────────────────────────────

/** Insights destination. */
@Composable
fun InsightsRoute(
    viewModel: InsightsViewModel,
    onNavigateToConnection: (connectionId: Long) -> Unit,
    onNavigateToApp: (packageName: String) -> Unit,
    onNavigateToDomain: (domain: String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    InsightsScreen(
        state = state,
        onRunAnalysis = viewModel::refreshAnalysis,
        onMarkAllRead = viewModel::markAllRead,
        onMarkRead = viewModel::markRead,
        onDismiss = viewModel::dismiss,
        onOpenAlert = { alert ->
            if (!alert.isRead) viewModel.markRead(alert.id)
            val connectionId = alert.connectionId
            val app = alert.app
            when {
                connectionId != null -> onNavigateToConnection(connectionId)
                app != null -> onNavigateToApp(app.packageName)
                else -> Unit
            }
        },
        onNavigateToApp = onNavigateToApp,
        onNavigateToDomain = onNavigateToDomain,
    )
}

// ── Screen ───────────────────────────────────────────────────────────────────

/** Stateless Insights screen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InsightsScreen(
    state: InsightsUiState,
    onRunAnalysis: () -> Unit,
    onMarkAllRead: () -> Unit,
    onMarkRead: (alertId: Long) -> Unit,
    onDismiss: (alertId: Long) -> Unit,
    onOpenAlert: (AlertItem) -> Unit,
    onNavigateToApp: (packageName: String) -> Unit,
    onNavigateToDomain: (domain: String) -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            NetFlowTopBar(
                title = stringResource(R.string.insights_title),
                scrollBehavior = scrollBehavior,
                actions = {
                    if (state.analysisRunning) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier
                                .padding(horizontal = Spacing.md)
                                .size(IconSize.md),
                        )
                    } else {
                        IconButton(onClick = onRunAnalysis, enabled = !state.loading) {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = stringResource(R.string.insights_run_analysis),
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        if (state.loading) {
            SkeletonScreen(modifier = Modifier.padding(padding), cards = 3)
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = Spacing.screen,
                    end = Spacing.screen,
                    top = padding.calculateTopPadding() + Spacing.xs,
                    bottom = padding.calculateBottomPadding() + Spacing.xxl,
                ),
                verticalArrangement = Arrangement.spacedBy(Spacing.section),
            ) {
                item(key = "risk") {
                    RiskCard(risk = state.risk, running = state.analysisRunning, onRunAnalysis = onRunAnalysis)
                }
                alertsSection(
                    alerts = state.alerts,
                    onMarkAllRead = onMarkAllRead,
                    onMarkRead = onMarkRead,
                    onDismiss = onDismiss,
                    onOpenAlert = onOpenAlert,
                )
                item(key = "apps-at-risk") { AppsAtRiskCard(apps = state.appsAtRisk, onNavigateToApp = onNavigateToApp) }
                item(key = "report") {
                    ReportCard(
                        report = state.report,
                        onNavigateToApp = onNavigateToApp,
                        onNavigateToDomain = onNavigateToDomain,
                    )
                }
            }
        }
    }
}

// ── Risk ─────────────────────────────────────────────────────────────────────

@Composable
private fun RiskCard(risk: RiskSummary?, running: Boolean, onRunAnalysis: () -> Unit) {
    val now = LocalNow.current
    NetFlowCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RiskGauge(score = risk?.score, level = risk?.level ?: RiskLevel.UNKNOWN, diameter = 120.dp)
            Spacer(Modifier.width(Spacing.lg))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                OverlineLabel(text = stringResource(R.string.insights_risk_title))
                if (risk != null) {
                    RiskBadge(level = risk.level)
                    Text(
                        text = risk.headline,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.common_updated, formatRelativeTime(risk.updatedAt, now)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.home_risk_pending_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.insights_risk_pending_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Spacer(Modifier.height(Spacing.lg))
        FilledTonalButton(
            onClick = onRunAnalysis,
            enabled = !running,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (running) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(IconSize.sm))
                Spacer(Modifier.width(Spacing.sm))
                Text(stringResource(R.string.insights_analysis_running))
            } else {
                Icon(imageVector = Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(IconSize.sm))
                Spacer(Modifier.width(Spacing.sm))
                Text(stringResource(R.string.insights_run_analysis))
            }
        }
    }
}

// ── Alerts ───────────────────────────────────────────────────────────────────

private fun LazyListScope.alertsSection(
    alerts: List<AlertItem>,
    onMarkAllRead: () -> Unit,
    onMarkRead: (Long) -> Unit,
    onDismiss: (Long) -> Unit,
    onOpenAlert: (AlertItem) -> Unit,
) {
    item(key = "alerts-header") {
        val unread = alerts.count { !it.isRead }
        SectionHeader(
            title = stringResource(R.string.insights_alerts_title),
            subtitle = when {
                alerts.isEmpty() -> null
                unread > 0 -> pluralString(R.plurals.home_unread_count, unread)
                else -> stringResource(R.string.insights_alerts_all_read)
            },
            action = if (unread > 0) {
                {
                    TextButton(onClick = onMarkAllRead) {
                        Icon(imageVector = Icons.Outlined.DoneAll, contentDescription = null, modifier = Modifier.size(IconSize.sm))
                        Spacer(Modifier.width(Spacing.xs))
                        Text(stringResource(R.string.insights_mark_all_read))
                    }
                }
            } else {
                null
            },
            modifier = Modifier.padding(start = Spacing.xs),
        )
    }
    if (alerts.isEmpty()) {
        item(key = "alerts-empty") {
            NetFlowCard(contentPadding = PaddingValues(0.dp)) {
                EmptyState(
                    icon = Icons.Outlined.NotificationsNone,
                    title = stringResource(R.string.insights_alerts_empty_title),
                    body = stringResource(R.string.insights_alerts_empty_body),
                    compact = true,
                )
            }
        }
    } else {
        item(key = "alerts-hint") {
            Text(
                text = stringResource(R.string.insights_alerts_swipe_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.xs),
            )
        }
        items(alerts, key = { "alert-${it.id}" }) { alert ->
            DismissibleAlert(
                alert = alert,
                onOpen = { onOpenAlert(alert) },
                onMarkRead = { onMarkRead(alert.id) },
                onDismiss = { onDismiss(alert.id) },
                modifier = Modifier.animateItem(),
            )
        }
    }
}

@Composable
private fun DismissibleAlert(
    alert: AlertItem,
    onOpen: () -> Unit,
    onMarkRead: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value != SwipeToDismissBoxValue.Settled) {
                currentOnDismiss()
                true
            } else {
                false
            }
        },
    )
    val dismissLabel = stringResource(R.string.insights_dismiss_alert)
    val markReadLabel = stringResource(R.string.insights_mark_read)
    SwipeToDismissBox(
        state = dismissState,
        modifier = modifier.semantics {
            customActions = buildList {
                add(CustomAccessibilityAction(dismissLabel) { onDismiss(); true })
                if (!alert.isRead) add(CustomAccessibilityAction(markReadLabel) { onMarkRead(); true })
            }
        },
        backgroundContent = { DismissBackground(direction = dismissState.dismissDirection) },
    ) {
        NetFlowCard(
            contentPadding = PaddingValues(0.dp),
            borderColor = if (alert.isRead) NetFlowTheme.colors.cardBorder else MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
        ) {
            AlertRow(alert = alert, onClick = onOpen, descriptionLines = 4)
        }
    }
}

@Composable
private fun DismissBackground(direction: SwipeToDismissBoxValue) {
    val tone = NetFlowTheme.colors.neutral
    val alignment = when (direction) {
        SwipeToDismissBoxValue.StartToEnd -> Alignment.CenterStart
        SwipeToDismissBoxValue.EndToStart, SwipeToDismissBoxValue.Settled -> Alignment.CenterEnd
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(color = tone.container, shape = MaterialTheme.shapes.large)
            .padding(horizontal = Spacing.xl),
        contentAlignment = alignment,
    ) {
        Icon(
            imageVector = Icons.Outlined.Delete,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ── Apps at risk ─────────────────────────────────────────────────────────────

@Composable
private fun AppsAtRiskCard(apps: List<AppRisk>, onNavigateToApp: (String) -> Unit) {
    SectionCard(
        title = stringResource(R.string.insights_apps_at_risk_title),
        subtitle = stringResource(R.string.insights_apps_at_risk_subtitle),
        contentPadding = PaddingValues(bottom = Spacing.sm),
    ) {
        if (apps.isEmpty()) {
            InlineEmpty(
                text = stringResource(R.string.insights_apps_at_risk_empty),
                modifier = Modifier.padding(horizontal = Spacing.card),
            )
        } else {
            apps.forEachIndexed { index, risk ->
                if (index > 0) RowDivider(startIndent = Spacing.card + IconSize.appRow + Spacing.md)
                AppRiskRow(risk = risk, onClick = { onNavigateToApp(risk.app.packageName) })
            }
        }
    }
}

@Composable
private fun AppRiskRow(risk: AppRisk, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickableRow(onClick = onClick, onClickLabel = stringResource(R.string.common_open_details))
            .padding(horizontal = Spacing.card, vertical = Spacing.md),
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        AppIcon(app = risk.app, modifier = Modifier.padding(top = 2.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = risk.app.label,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(Spacing.sm))
                Text(
                    text = stringResource(R.string.insights_score_value, risk.score),
                    style = NetFlowTheme.type.numberSmall,
                    color = riskColor(risk.level),
                )
            }
            RiskBadge(level = risk.level)
            risk.reasons.take(VisibleReasons).forEach { reason ->
                Text(
                    text = stringResource(R.string.insights_reason_line, reason),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val more = risk.reasons.size - VisibleReasons
            if (more > 0) {
                Text(
                    text = pluralString(R.plurals.insights_more_reasons, more),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
    }
}

// ── Privacy report ───────────────────────────────────────────────────────────

@Composable
private fun ReportCard(
    report: PrivacyReport,
    onNavigateToApp: (String) -> Unit,
    onNavigateToDomain: (String) -> Unit,
) {
    val empty = report.trackers.isEmpty() && report.aiServices.isEmpty() && report.cleartextHosts.isEmpty() &&
        report.topUploaders.isEmpty() && report.piiFindings == 0 && report.blockedConnections == 0
    SectionCard(
        title = pluralString(R.plurals.insights_report_title, report.periodDays),
        subtitle = stringResource(R.string.insights_report_subtitle),
        contentPadding = PaddingValues(bottom = Spacing.sm),
    ) {
        if (empty) {
            InlineEmpty(
                text = stringResource(R.string.insights_report_empty),
                modifier = Modifier.padding(horizontal = Spacing.card),
            )
        } else {
            ReportContent(report = report, onNavigateToApp = onNavigateToApp, onNavigateToDomain = onNavigateToDomain)
        }
    }
}

@Composable
private fun ReportContent(
    report: PrivacyReport,
    onNavigateToApp: (String) -> Unit,
    onNavigateToDomain: (String) -> Unit,
) {
    val colors = NetFlowTheme.colors
    Column(
        modifier = Modifier.padding(horizontal = Spacing.card),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            ReportStat(
                label = stringResource(R.string.insights_report_trackers),
                value = report.trackers.size,
                icon = Icons.Outlined.TrackChanges,
                tone = colors.categoryAdvertising,
                modifier = Modifier.weight(1f),
            )
            ReportStat(
                label = stringResource(R.string.insights_report_ai),
                value = report.aiServices.size,
                icon = Icons.Outlined.AutoAwesome,
                tone = colors.categoryAi,
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            ReportStat(
                label = stringResource(R.string.insights_report_cleartext),
                value = report.cleartextHosts.size,
                icon = Icons.Outlined.LockOpen,
                tone = colors.warning,
                modifier = Modifier.weight(1f),
            )
            ReportStat(
                label = stringResource(R.string.insights_report_pii),
                value = report.piiFindings,
                icon = Icons.Outlined.Badge,
                tone = colors.danger,
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            ReportStat(
                label = stringResource(R.string.insights_report_blocked),
                value = report.blockedConnections,
                icon = Icons.Outlined.Block,
                tone = colors.neutral,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.weight(1f))
        }
    }
    ReportDomains(
        title = stringResource(R.string.insights_report_trackers_list),
        domains = report.trackers,
        onNavigateToDomain = onNavigateToDomain,
    )
    ReportDomains(
        title = stringResource(R.string.insights_report_ai_list),
        domains = report.aiServices,
        onNavigateToDomain = onNavigateToDomain,
    )
    ReportDomains(
        title = stringResource(R.string.insights_report_cleartext_list),
        domains = report.cleartextHosts,
        onNavigateToDomain = onNavigateToDomain,
    )
    if (report.topUploaders.isNotEmpty()) {
        ReportSubheader(text = stringResource(R.string.insights_report_uploaders_list))
        val top = report.topUploaders.take(ReportListSize)
        val max = top.maxOf { it.bytesSent }
        top.forEachIndexed { index, usage ->
            if (index > 0) RowDivider(startIndent = Spacing.card + IconSize.appRow + Spacing.md)
            AppUsageRow(usage = usage, maxBytesSent = max, onClick = { onNavigateToApp(usage.app.packageName) })
        }
    }
}

@Composable
private fun ReportStat(
    label: String,
    value: Int,
    icon: ImageVector,
    tone: ColorTone,
    modifier: Modifier = Modifier,
) {
    StatTile(
        label = label,
        value = formatCount(value),
        icon = icon,
        tone = tone,
        contained = true,
        modifier = modifier,
    )
}

@Composable
private fun ReportSubheader(text: String) {
    OverlineLabel(
        text = text,
        modifier = Modifier.padding(start = Spacing.card, end = Spacing.card, top = Spacing.xl, bottom = Spacing.xs),
    )
}

@Composable
private fun ReportDomains(
    title: String,
    domains: List<DomainUsage>,
    onNavigateToDomain: (String) -> Unit,
) {
    if (domains.isEmpty()) return
    ReportSubheader(text = title)
    domains.take(ReportListSize).forEachIndexed { index, domain ->
        if (index > 0) RowDivider(startIndent = Spacing.card + 10.dp + Spacing.md)
        DomainRow(domain = domain, onClick = { onNavigateToDomain(domain.domain) })
    }
}
