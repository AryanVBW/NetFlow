package com.netflow.predict.ui.screens.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.TrackChanges
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.netflow.predict.R
import com.netflow.predict.ui.components.*
import com.netflow.predict.ui.state.*
import com.netflow.predict.ui.theme.*
import com.netflow.predict.ui.viewmodel.HomeViewModel

// ═════════════════════════════════════════════════════════════════════════════
//  Home: monitoring status and live traffic, visibility issues, risk, today's
//  totals, the last 24 hours, top uploaders, top destinations, recent alerts.
// ═════════════════════════════════════════════════════════════════════════════

private const val TopListSize = 5
private const val RecentAlertsSize = 3
private const val HourLabelEvery = 6
private const val MaxBadgeCount = 99

// ── Route ────────────────────────────────────────────────────────────────────

/** Home destination: collects [viewModel] state and handles VPN consent and system settings. */
@Composable
fun HomeRoute(
    viewModel: HomeViewModel,
    onNavigateToActivity: (ActivityFilter?) -> Unit,
    onNavigateToInsights: () -> Unit,
    onNavigateToApps: () -> Unit,
    onNavigateToApp: (packageName: String) -> Unit,
    onNavigateToConnection: (connectionId: Long) -> Unit,
    onNavigateToDomain: (domain: String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var consentDenied by remember { mutableStateOf(false) }
    val requestStart = rememberVpnConsentRequest(
        onGranted = {
            consentDenied = false
            viewModel.startMonitoring()
        },
        onDenied = { consentDenied = true },
    )
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshVisibility() }

    HomeScreen(
        state = state,
        consentDenied = consentDenied,
        onStartMonitoring = requestStart,
        onStopMonitoring = viewModel::stopMonitoring,
        onFixIssue = { type ->
            when (type) {
                VisibilityIssueType.PRIVATE_DNS_STRICT -> context.openNetworkSettings()
                VisibilityIssueType.NOTIFICATIONS_DISABLED -> context.openNotificationSettings()
                VisibilityIssueType.BATTERY_OPTIMIZED -> context.openBatterySettings()
                VisibilityIssueType.VPN_PERMISSION_MISSING -> requestStart()
            }
        },
        onNavigateToActivity = onNavigateToActivity,
        onNavigateToInsights = onNavigateToInsights,
        onNavigateToApps = onNavigateToApps,
        onNavigateToApp = onNavigateToApp,
        onNavigateToConnection = onNavigateToConnection,
        onNavigateToDomain = onNavigateToDomain,
    )
}

// ── Screen ───────────────────────────────────────────────────────────────────

/** Stateless Home screen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: HomeUiState,
    consentDenied: Boolean,
    onStartMonitoring: () -> Unit,
    onStopMonitoring: () -> Unit,
    onFixIssue: (VisibilityIssueType) -> Unit,
    onNavigateToActivity: (ActivityFilter?) -> Unit,
    onNavigateToInsights: () -> Unit,
    onNavigateToApps: () -> Unit,
    onNavigateToApp: (packageName: String) -> Unit,
    onNavigateToConnection: (connectionId: Long) -> Unit,
    onNavigateToDomain: (domain: String) -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            NetFlowTopBar(
                title = stringResource(R.string.app_name),
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    BrandMark(
                        size = 28.dp,
                        modifier = Modifier.padding(start = Spacing.md, end = Spacing.xs),
                    )
                },
                actions = { AlertsAction(unread = state.unreadAlerts, onClick = onNavigateToInsights) },
            )
        },
    ) { padding ->
        if (state.loading) {
            SkeletonScreen(modifier = Modifier.padding(padding), cards = 4)
        } else {
            HomeContent(
                state = state,
                padding = padding,
                consentDenied = consentDenied,
                onStartMonitoring = onStartMonitoring,
                onStopMonitoring = onStopMonitoring,
                onFixIssue = onFixIssue,
                onNavigateToActivity = onNavigateToActivity,
                onNavigateToInsights = onNavigateToInsights,
                onNavigateToApps = onNavigateToApps,
                onNavigateToApp = onNavigateToApp,
                onNavigateToConnection = onNavigateToConnection,
                onNavigateToDomain = onNavigateToDomain,
            )
        }
    }
}

@Composable
private fun HomeContent(
    state: HomeUiState,
    padding: PaddingValues,
    consentDenied: Boolean,
    onStartMonitoring: () -> Unit,
    onStopMonitoring: () -> Unit,
    onFixIssue: (VisibilityIssueType) -> Unit,
    onNavigateToActivity: (ActivityFilter?) -> Unit,
    onNavigateToInsights: () -> Unit,
    onNavigateToApps: () -> Unit,
    onNavigateToApp: (packageName: String) -> Unit,
    onNavigateToConnection: (connectionId: Long) -> Unit,
    onNavigateToDomain: (domain: String) -> Unit,
) {
    val hasActivity = state.hasAnyActivity()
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
        item(key = "hero") {
            MonitoringHero(
                state = state,
                consentDenied = consentDenied,
                onStart = onStartMonitoring,
                onStop = onStopMonitoring,
            )
        }
        itemsIndexed(state.visibilityIssues, key = { index, issue -> "issue-$index-${issue.type}" }) { _, issue ->
            VisibilityIssueCard(issue = issue, onFix = { onFixIssue(issue.type) })
        }
        if (hasActivity) {
            activitySections(
                state = state,
                onNavigateToActivity = onNavigateToActivity,
                onNavigateToInsights = onNavigateToInsights,
                onNavigateToApps = onNavigateToApps,
                onNavigateToApp = onNavigateToApp,
                onNavigateToConnection = onNavigateToConnection,
                onNavigateToDomain = onNavigateToDomain,
            )
        } else {
            item(key = "empty") {
                NetFlowCard(contentPadding = PaddingValues(0.dp)) {
                    EmptyState(
                        icon = Icons.Outlined.Radar,
                        title = stringResource(R.string.home_empty_title),
                        body = stringResource(
                            if (state.status == MonitorStatus.ON) R.string.home_empty_body_on else R.string.home_empty_body_off,
                        ),
                        compact = true,
                    )
                }
            }
        }
    }
}

private fun HomeUiState.hasAnyActivity(): Boolean =
    today.connections > 0 ||
        today.dnsQueries > 0 ||
        topUploaders.isNotEmpty() ||
        topDomains.isNotEmpty() ||
        recentAlerts.isNotEmpty() ||
        risk != null ||
        hourly.any { it.bytesSent + it.bytesReceived > 0 }

private fun LazyListScope.activitySections(
    state: HomeUiState,
    onNavigateToActivity: (ActivityFilter?) -> Unit,
    onNavigateToInsights: () -> Unit,
    onNavigateToApps: () -> Unit,
    onNavigateToApp: (String) -> Unit,
    onNavigateToConnection: (Long) -> Unit,
    onNavigateToDomain: (String) -> Unit,
) {
    item(key = "risk") { RiskSummaryCard(risk = state.risk, onClick = onNavigateToInsights) }
    item(key = "today") { TodayCard(state = state, onNavigateToActivity = onNavigateToActivity) }
    item(key = "hourly") { HourlyCard(hourly = state.hourly) }
    item(key = "uploaders") {
        TopUploadersCard(
            uploaders = state.topUploaders,
            onNavigateToApps = onNavigateToApps,
            onNavigateToApp = onNavigateToApp,
        )
    }
    item(key = "domains") {
        TopDomainsCard(
            domains = state.topDomains,
            onNavigateToActivity = { onNavigateToActivity(null) },
            onNavigateToDomain = onNavigateToDomain,
        )
    }
    item(key = "alerts") {
        RecentAlertsCard(
            alerts = state.recentAlerts,
            unread = state.unreadAlerts,
            onNavigateToInsights = onNavigateToInsights,
            onOpenAlert = { alert ->
                val connectionId = alert.connectionId
                val app = alert.app
                when {
                    connectionId != null -> onNavigateToConnection(connectionId)
                    app != null -> onNavigateToApp(app.packageName)
                    else -> onNavigateToInsights()
                }
            },
        )
    }
}

@Composable
private fun AlertsAction(unread: Int, onClick: () -> Unit) {
    val description = if (unread > 0) {
        pluralString(R.plurals.home_unread_alerts_description, unread)
    } else {
        stringResource(R.string.home_alerts_description)
    }
    IconButton(onClick = onClick, modifier = Modifier.semantics { contentDescription = description }) {
        BadgedBox(
            badge = {
                if (unread > 0) {
                    Badge(containerColor = MaterialTheme.colorScheme.primary) {
                        Text(
                            text = if (unread > MaxBadgeCount) {
                                stringResource(R.string.common_badge_overflow, MaxBadgeCount)
                            } else {
                                formatCount(unread)
                            },
                        )
                    }
                }
            },
        ) {
            Icon(imageVector = Icons.Outlined.Notifications, contentDescription = null)
        }
    }
}

// ── Monitoring hero ──────────────────────────────────────────────────────────

@Composable
private fun MonitoringHero(
    state: HomeUiState,
    consentDenied: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val colors = NetFlowTheme.colors
    val status = state.status
    val statusTone = when (status) {
        MonitorStatus.ON -> colors.safe
        MonitorStatus.STARTING -> colors.warning
        MonitorStatus.OFF -> colors.neutral
        MonitorStatus.ERROR -> colors.danger
    }
    val running = status == MonitorStatus.ON
    val switchLabel = stringResource(R.string.home_monitoring_switch)
    NetFlowCard(
        modifier = Modifier.animateContentSize(),
        contentPadding = PaddingValues(0.dp),
    ) {
        Column(
            modifier = Modifier
                .background(
                    brush = Brush.verticalGradient(
                        colors = listOf(statusTone.container, colors.card.copy(alpha = 0f)),
                    ),
                )
                .padding(Spacing.card),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(color = statusTone.content, pulsing = running, dotSize = 10.dp)
                Spacer(Modifier.width(Spacing.sm))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(status.labelRes),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = when (status) {
                            MonitorStatus.ON -> stringResource(R.string.home_status_on_detail, formatElapsed(state.uptimeSeconds))
                            MonitorStatus.STARTING -> stringResource(R.string.home_status_starting_detail)
                            MonitorStatus.OFF -> stringResource(R.string.home_status_off_detail)
                            MonitorStatus.ERROR -> stringResource(R.string.home_status_error_detail)
                        },
                        style = NetFlowTheme.type.numberBodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // When monitoring is off the full-width button below is the single call to action;
                // the switch appears only once there is something to turn off.
                if (running || status == MonitorStatus.STARTING) {
                    Switch(
                        checked = true,
                        onCheckedChange = { checked -> if (checked) onStart() else onStop() },
                        enabled = status != MonitorStatus.STARTING,
                        modifier = Modifier.semantics { contentDescription = switchLabel },
                    )
                }
            }
            if (status == MonitorStatus.STARTING) {
                Spacer(Modifier.height(Spacing.md))
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = statusTone.content,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
            }
            AnimatedVisibility(visible = running) {
                LiveTraffic(state = state)
            }
            if (status == MonitorStatus.OFF || status == MonitorStatus.ERROR) {
                Spacer(Modifier.height(Spacing.lg))
                if (consentDenied) {
                    Text(
                        text = stringResource(R.string.home_consent_denied),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.danger.content,
                        modifier = Modifier.padding(bottom = Spacing.sm),
                    )
                }
                Button(
                    onClick = onStart,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp),
                ) {
                    Text(
                        text = stringResource(
                            if (status == MonitorStatus.ERROR) R.string.home_restart_monitoring else R.string.home_start_monitoring,
                        ),
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveTraffic(state: HomeUiState) {
    val colors = NetFlowTheme.colors
    Column {
        Spacer(Modifier.height(Spacing.lg))
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.lg)) {
            RateFigure(
                label = stringResource(R.string.home_rate_up),
                value = formatRate(state.rateUpBps),
                dotColor = colors.upload,
                modifier = Modifier.weight(1f),
            )
            RateFigure(
                label = stringResource(R.string.home_rate_down),
                value = formatRate(state.rateDownBps),
                dotColor = colors.download,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(Spacing.md))
        ThroughputChart(points = state.throughput, height = 96.dp)
        Spacer(Modifier.height(Spacing.sm))
        Row(verticalAlignment = Alignment.CenterVertically) {
            ChartLegend(modifier = Modifier.weight(1f))
            Text(
                text = pluralString(R.plurals.home_active_connections, state.activeConnections),
                style = NetFlowTheme.type.numberBodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RateFigure(
    label: String,
    value: String,
    dotColor: Color,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.semantics(mergeDescendants = true) {}) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(8.dp)
                    .background(color = dotColor, shape = PillShape),
            )
            Spacer(Modifier.width(Spacing.xs + Spacing.xxs))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = value,
            style = NetFlowTheme.type.numberLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

// ── Visibility issues ────────────────────────────────────────────────────────

@Composable
private fun VisibilityIssueCard(issue: VisibilityIssue, onFix: () -> Unit) {
    val colors = NetFlowTheme.colors
    val tone = when (issue.type) {
        VisibilityIssueType.VPN_PERMISSION_MISSING -> colors.danger
        VisibilityIssueType.PRIVATE_DNS_STRICT -> colors.info
        VisibilityIssueType.NOTIFICATIONS_DISABLED, VisibilityIssueType.BATTERY_OPTIMIZED -> colors.warning
    }
    NetFlowCard(contentPadding = PaddingValues(start = Spacing.card, end = Spacing.card, top = Spacing.card, bottom = Spacing.sm)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            ToneIcon(icon = issue.type.icon, tone = tone)
            Column(Modifier.weight(1f)) {
                Text(
                    text = issue.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(Spacing.xxs))
                Text(
                    text = issue.body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(
                    onClick = onFix,
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = Spacing.sm),
                ) {
                    Text(stringResource(issue.type.actionRes))
                }
            }
        }
    }
}

// ── Risk ─────────────────────────────────────────────────────────────────────

@Composable
private fun RiskSummaryCard(risk: RiskSummary?, onClick: () -> Unit) {
    val now = LocalNow.current
    NetFlowCard(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RiskGauge(
                score = risk?.score,
                level = risk?.level ?: RiskLevel.UNKNOWN,
                diameter = 84.dp,
                strokeWidth = 8.dp,
            )
            Spacer(Modifier.width(Spacing.lg))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                OverlineLabel(text = stringResource(R.string.home_risk_title))
                if (risk != null) {
                    RiskBadge(level = risk.level)
                    Text(
                        text = risk.headline,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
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
                        text = stringResource(R.string.home_risk_pending_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ── Today ────────────────────────────────────────────────────────────────────

@Composable
private fun TodayCard(state: HomeUiState, onNavigateToActivity: (ActivityFilter?) -> Unit) {
    val colors = NetFlowTheme.colors
    val today = state.today
    val sentSeries = remember(state.hourly) { state.hourly.map { it.bytesSent } }
    val receivedSeries = remember(state.hourly) { state.hourly.map { it.bytesReceived } }
    SectionCard(title = stringResource(R.string.home_today_title)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.lg)) {
            VolumeFigure(
                label = stringResource(R.string.home_today_sent),
                value = formatBytes(today.bytesSent),
                series = sentSeries,
                color = colors.upload,
                modifier = Modifier.weight(1f),
            )
            VolumeFigure(
                label = stringResource(R.string.home_today_received),
                value = formatBytes(today.bytesReceived),
                series = receivedSeries,
                color = colors.download,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(Spacing.lg))
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.lg)) {
            MiniStat(
                label = stringResource(R.string.home_today_connections),
                value = formatCount(today.connections),
                modifier = Modifier.weight(1f),
            )
            MiniStat(
                label = stringResource(R.string.home_today_domains),
                value = formatCount(today.domains),
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(Spacing.md))
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.lg)) {
            MiniStat(
                label = stringResource(R.string.home_today_apps),
                value = formatCount(today.apps),
                modifier = Modifier.weight(1f),
            )
            MiniStat(
                label = stringResource(R.string.home_today_dns),
                value = formatCount(today.dnsQueries),
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(Spacing.lg))
        OverlineLabel(text = stringResource(R.string.home_today_signals))
        Spacer(Modifier.height(Spacing.sm))
        Row(
            modifier = Modifier.height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            SignalTile(
                label = stringResource(R.string.home_signal_trackers),
                count = today.trackerConnections,
                icon = Icons.Outlined.TrackChanges,
                tone = colors.categoryAdvertising,
                onClick = { onNavigateToActivity(ActivityFilter.TRACKERS) },
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            SignalTile(
                label = stringResource(R.string.home_signal_ai),
                count = today.aiConnections,
                icon = Icons.Outlined.AutoAwesome,
                tone = colors.categoryAi,
                onClick = { onNavigateToActivity(ActivityFilter.AI) },
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
        }
        Spacer(Modifier.height(Spacing.sm))
        Row(
            modifier = Modifier.height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            SignalTile(
                label = stringResource(R.string.home_signal_cleartext),
                count = today.cleartextConnections,
                icon = Icons.Outlined.LockOpen,
                tone = colors.warning,
                onClick = { onNavigateToActivity(ActivityFilter.CLEARTEXT) },
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            SignalTile(
                label = stringResource(R.string.home_signal_blocked),
                count = today.blockedConnections,
                icon = Icons.Outlined.Block,
                tone = colors.danger,
                onClick = { onNavigateToActivity(ActivityFilter.BLOCKED) },
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun VolumeFigure(
    label: String,
    value: String,
    series: List<Long>,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.semantics(mergeDescendants = true) {}) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = NetFlowTheme.type.numberLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        Spacer(Modifier.height(Spacing.xs))
        Sparkline(
            values = series,
            color = color,
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp),
        )
    }
}

@Composable
private fun MiniStat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier.semantics(mergeDescendants = true) {}) {
        Text(
            text = value,
            style = NetFlowTheme.type.numberMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SignalTile(
    label: String,
    count: Int,
    icon: ImageVector,
    tone: ColorTone,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val active = count > 0
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = if (active) tone.container else MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (active) tone.content else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(IconSize.sm),
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = formatCount(count),
                    style = NetFlowTheme.type.numberMedium,
                    color = if (active) tone.content else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ── Last 24 hours ────────────────────────────────────────────────────────────

@Composable
private fun HourlyCard(hourly: List<UsageBucket>) {
    val total = remember(hourly) { hourly.sumOf { it.bytesSent + it.bytesReceived } }
    val busiest = remember(hourly) { hourly.maxByOrNull { it.bytesSent + it.bytesReceived } }
    SectionCard(
        title = stringResource(R.string.home_hourly_title),
        subtitle = stringResource(R.string.home_hourly_total, formatBytes(total)),
    ) {
        if (total <= 0L || busiest == null) {
            InlineEmpty(text = stringResource(R.string.home_hourly_empty))
        } else {
            UsageBarChart(
                buckets = hourly,
                label = { formatHour(it.start) },
                labelEvery = HourLabelEvery,
                description = stringResource(
                    R.string.home_hourly_description,
                    formatBytes(total),
                    formatHour(busiest.start),
                    formatBytes(busiest.bytesSent + busiest.bytesReceived),
                ),
            )
            Spacer(Modifier.height(Spacing.md))
            ChartLegend()
        }
    }
}

// ── Top uploaders & destinations ─────────────────────────────────────────────

@Composable
private fun TopUploadersCard(
    uploaders: List<AppUsage>,
    onNavigateToApps: () -> Unit,
    onNavigateToApp: (String) -> Unit,
) {
    SectionCard(
        title = stringResource(R.string.home_uploaders_title),
        subtitle = stringResource(R.string.home_uploaders_subtitle),
        action = { SectionAction(text = stringResource(R.string.home_see_all_apps), onClick = onNavigateToApps) },
        contentPadding = PaddingValues(bottom = Spacing.sm),
    ) {
        if (uploaders.isEmpty()) {
            InlineEmpty(
                text = stringResource(R.string.home_uploaders_empty),
                modifier = Modifier.padding(horizontal = Spacing.card),
            )
        } else {
            val top = uploaders.take(TopListSize)
            val max = top.maxOf { it.bytesSent }
            top.forEachIndexed { index, usage ->
                if (index > 0) RowDivider(startIndent = Spacing.card + IconSize.appRow + Spacing.md)
                AppUsageRow(
                    usage = usage,
                    maxBytesSent = max,
                    onClick = { onNavigateToApp(usage.app.packageName) },
                )
            }
        }
    }
}

@Composable
private fun TopDomainsCard(
    domains: List<DomainUsage>,
    onNavigateToActivity: () -> Unit,
    onNavigateToDomain: (String) -> Unit,
) {
    SectionCard(
        title = stringResource(R.string.home_domains_title),
        subtitle = stringResource(R.string.home_domains_subtitle),
        action = { SectionAction(text = stringResource(R.string.home_see_activity), onClick = onNavigateToActivity) },
        contentPadding = PaddingValues(bottom = Spacing.sm),
    ) {
        if (domains.isEmpty()) {
            InlineEmpty(
                text = stringResource(R.string.home_domains_empty),
                modifier = Modifier.padding(horizontal = Spacing.card),
            )
        } else {
            domains.take(TopListSize).forEachIndexed { index, domain ->
                if (index > 0) RowDivider(startIndent = Spacing.card + 10.dp + Spacing.md)
                DomainRow(domain = domain, onClick = { onNavigateToDomain(domain.domain) })
            }
        }
    }
}

// ── Alerts ───────────────────────────────────────────────────────────────────

@Composable
private fun RecentAlertsCard(
    alerts: List<AlertItem>,
    unread: Int,
    onNavigateToInsights: () -> Unit,
    onOpenAlert: (AlertItem) -> Unit,
) {
    SectionCard(
        title = stringResource(R.string.home_alerts_title),
        subtitle = if (unread > 0) pluralString(R.plurals.home_unread_count, unread) else null,
        action = { SectionAction(text = stringResource(R.string.home_see_all), onClick = onNavigateToInsights) },
        contentPadding = PaddingValues(bottom = Spacing.sm),
    ) {
        if (alerts.isEmpty()) {
            InlineEmpty(
                text = stringResource(R.string.home_alerts_empty),
                modifier = Modifier.padding(horizontal = Spacing.card),
            )
        } else {
            alerts.take(RecentAlertsSize).forEachIndexed { index, alert ->
                if (index > 0) RowDivider(startIndent = Spacing.card + IconSize.appRow + Spacing.md)
                AlertRow(alert = alert, onClick = { onOpenAlert(alert) })
            }
        }
    }
}
