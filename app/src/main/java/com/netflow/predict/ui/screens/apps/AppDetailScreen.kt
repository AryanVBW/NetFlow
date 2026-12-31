package com.netflow.predict.ui.screens.apps

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.TrackChanges
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.netflow.predict.R
import com.netflow.predict.ui.components.*
import com.netflow.predict.ui.state.*
import com.netflow.predict.ui.theme.*
import com.netflow.predict.ui.viewmodel.AppDetailViewModel

// ═════════════════════════════════════════════════════════════════════════════
//  App detail: who the app talks to, how much it sends, its risk, and the
//  per-app rules.
// ═════════════════════════════════════════════════════════════════════════════

private const val CollapsedDomainCount = 8
private const val RecentConnectionCount = 10

// ── Route ────────────────────────────────────────────────────────────────────

/** App detail destination. */
@Composable
fun AppDetailRoute(
    viewModel: AppDetailViewModel,
    onBack: () -> Unit,
    onNavigateToConnection: (connectionId: Long) -> Unit,
    onNavigateToActivity: (packageName: String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    AppDetailScreen(
        state = state,
        onBack = onBack,
        onRulesChange = viewModel::updateRules,
        onNavigateToConnection = onNavigateToConnection,
        onNavigateToActivity = onNavigateToActivity,
    )
}

// ── Screen ───────────────────────────────────────────────────────────────────

/** Stateless app detail screen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppDetailScreen(
    state: AppDetailUiState,
    onBack: () -> Unit,
    onRulesChange: (AppRulesState) -> Unit,
    onNavigateToConnection: (connectionId: Long) -> Unit,
    onNavigateToActivity: (packageName: String) -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val item = state.item
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            NetFlowTopBar(
                title = item?.app?.label ?: stringResource(R.string.app_detail_title),
                scrollBehavior = scrollBehavior,
                navigationIcon = { BackButton(onClick = onBack) },
            )
        },
    ) { padding ->
        when {
            state.loading -> SkeletonScreen(modifier = Modifier.padding(padding), cards = 4)
            state.notFound || item == null -> EmptyState(
                icon = Icons.Outlined.SearchOff,
                title = stringResource(R.string.app_detail_not_found_title),
                body = stringResource(R.string.app_detail_not_found_body),
                actionLabel = stringResource(R.string.common_go_back),
                onAction = onBack,
                modifier = Modifier.padding(padding),
            )
            else -> AppDetailContent(
                state = state,
                item = item,
                padding = padding,
                onRulesChange = onRulesChange,
                onNavigateToConnection = onNavigateToConnection,
                onNavigateToActivity = onNavigateToActivity,
            )
        }
    }
}

@Composable
private fun AppDetailContent(
    state: AppDetailUiState,
    item: AppListItem,
    padding: PaddingValues,
    onRulesChange: (AppRulesState) -> Unit,
    onNavigateToConnection: (Long) -> Unit,
    onNavigateToActivity: (String) -> Unit,
) {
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
        item(key = "header") { HeaderCard(state = state, item = item) }
        item(key = "summary") { SummaryCard(item = item) }
        item(key = "daily") { DailyCard(daily = state.daily) }
        item(key = "risk") { RiskCard(risk = state.risk) }
        item(key = "rules") { RulesCard(rules = state.rules, appLabel = item.app.label, onRulesChange = onRulesChange) }
        item(key = "domains") { DomainsCard(domains = state.domains) }
        item(key = "recent") {
            RecentCard(
                connections = state.recent,
                onOpen = onNavigateToConnection,
                onViewAll = { onNavigateToActivity(item.app.packageName) },
            )
        }
        if (state.alerts.isNotEmpty()) {
            item(key = "alerts") { AlertsCard(alerts = state.alerts, onNavigateToConnection = onNavigateToConnection) }
        }
    }
}

// ── Header & summary ─────────────────────────────────────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeaderCard(state: AppDetailUiState, item: AppListItem) {
    val colors = NetFlowTheme.colors
    val now = LocalNow.current
    val app = item.app
    NetFlowCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppIcon(app = app, size = IconSize.appHeader)
            Spacer(Modifier.width(Spacing.lg))
            Column(Modifier.weight(1f)) {
                Text(
                    text = app.label,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = app.packageName,
                    style = NetFlowTheme.type.monoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(Spacing.md))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            RiskBadge(level = item.risk)
            if (state.rules.blockAll || item.blocked) {
                ToneBadge(
                    text = stringResource(R.string.apps_blocked),
                    tone = colors.danger,
                    icon = Icons.Outlined.Block,
                )
            }
            if (app.isSystem) ToneBadge(text = stringResource(R.string.common_system_app), tone = colors.neutral)
        }
        Spacer(Modifier.height(Spacing.sm))
        DetailRow(label = stringResource(R.string.app_detail_uid), value = app.uid.toString())
        val firstSeen = state.firstSeen
        if (firstSeen != null) {
            DetailRow(label = stringResource(R.string.app_detail_first_seen), value = formatDate(firstSeen))
        }
        DetailRow(
            label = stringResource(R.string.app_detail_last_active),
            value = formatRelativeTime(item.lastActive, now),
        )
    }
}

@Composable
private fun SummaryCard(item: AppListItem) {
    val colors = NetFlowTheme.colors
    SectionCard(title = stringResource(R.string.app_detail_summary_title)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.lg)) {
            StatTile(
                label = stringResource(R.string.connection_sent),
                value = formatBytes(item.bytesSent),
                modifier = Modifier.weight(1f),
            )
            StatTile(
                label = stringResource(R.string.connection_received),
                value = formatBytes(item.bytesReceived),
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(Spacing.lg))
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.lg)) {
            StatTile(
                label = stringResource(R.string.home_today_connections),
                value = formatCount(item.connections),
                modifier = Modifier.weight(1f),
            )
            StatTile(
                label = stringResource(R.string.home_today_domains),
                value = formatCount(item.domains),
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(Spacing.lg))
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.lg)) {
            StatTile(
                label = stringResource(R.string.app_detail_tracker_domains),
                value = formatCount(item.trackerDomains),
                icon = Icons.Outlined.TrackChanges,
                tone = colors.categoryAdvertising,
                modifier = Modifier.weight(1f),
            )
            StatTile(
                label = stringResource(R.string.app_detail_ai_domains),
                value = formatCount(item.aiDomains),
                icon = ConnectionFlag.AI_SERVICE.icon,
                tone = colors.categoryAi,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun DailyCard(daily: List<UsageBucket>) {
    val total = remember(daily) { daily.sumOf { it.bytesSent + it.bytesReceived } }
    val busiest = remember(daily) { daily.maxByOrNull { it.bytesSent + it.bytesReceived } }
    SectionCard(
        title = stringResource(R.string.app_detail_daily_title),
        subtitle = stringResource(R.string.app_detail_daily_total, formatBytes(total)),
    ) {
        if (total <= 0L || busiest == null) {
            InlineEmpty(text = stringResource(R.string.app_detail_daily_empty))
        } else {
            UsageBarChart(
                buckets = daily,
                label = { formatWeekday(it.start) },
                description = stringResource(
                    R.string.app_detail_daily_description,
                    formatBytes(total),
                    formatWeekday(busiest.start),
                    formatBytes(busiest.bytesSent + busiest.bytesReceived),
                ),
            )
            Spacer(Modifier.height(Spacing.md))
            ChartLegend()
        }
    }
}

// ── Risk ─────────────────────────────────────────────────────────────────────

@Composable
private fun RiskCard(risk: AppRisk?) {
    SectionCard(title = stringResource(R.string.app_detail_risk_title)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RiskGauge(
                score = risk?.score,
                level = risk?.level ?: RiskLevel.UNKNOWN,
                diameter = 84.dp,
                strokeWidth = 8.dp,
            )
            Spacer(Modifier.width(Spacing.lg))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                if (risk == null) {
                    Text(
                        text = stringResource(R.string.app_detail_risk_pending),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    RiskBadge(level = risk.level)
                    if (risk.reasons.isEmpty()) {
                        Text(
                            text = stringResource(R.string.app_detail_risk_no_reasons),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (risk != null && risk.reasons.isNotEmpty()) {
            Spacer(Modifier.height(Spacing.md))
            risk.reasons.forEach { reason -> ReasonLine(text = reason) }
        }
    }
}

@Composable
private fun ReasonLine(text: String) {
    Row(
        modifier = Modifier.padding(vertical = Spacing.xs),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = stringResource(R.string.common_bullet),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(Spacing.lg),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

// ── Rules ────────────────────────────────────────────────────────────────────

@Composable
private fun RulesCard(rules: AppRulesState, appLabel: String, onRulesChange: (AppRulesState) -> Unit) {
    var confirmBlockAll by rememberSaveable { mutableStateOf(false) }
    val conditional = rules.blockTrackers || rules.blockWhenScreenOff
    SectionCard(
        title = stringResource(R.string.app_detail_rules_title),
        subtitle = stringResource(R.string.app_detail_rules_subtitle),
        contentPadding = PaddingValues(bottom = Spacing.xs),
    ) {
        SettingsSwitchRow(
            title = stringResource(R.string.app_detail_rule_block_all),
            summary = stringResource(R.string.app_detail_rule_block_all_summary),
            checked = rules.blockAll,
            onCheckedChange = { checked ->
                if (checked) confirmBlockAll = true else onRulesChange(rules.copy(blockAll = false))
            },
            icon = Icons.Outlined.Block,
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = stringResource(R.string.app_detail_rule_block_trackers),
            summary = stringResource(R.string.app_detail_rule_block_trackers_summary),
            checked = rules.blockTrackers,
            onCheckedChange = { onRulesChange(rules.copy(blockTrackers = it)) },
            icon = Icons.Outlined.TrackChanges,
            enabled = !rules.blockAll,
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = stringResource(R.string.app_detail_rule_screen_off),
            summary = stringResource(R.string.app_detail_rule_screen_off_summary),
            checked = rules.blockWhenScreenOff,
            onCheckedChange = { onRulesChange(rules.copy(blockWhenScreenOff = it)) },
            icon = Icons.Outlined.Bedtime,
            enabled = !rules.blockAll,
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = stringResource(R.string.app_detail_rule_allow_wifi),
            summary = stringResource(R.string.app_detail_rule_allow_wifi_summary),
            checked = rules.allowOnWifi,
            onCheckedChange = { onRulesChange(rules.copy(allowOnWifi = it)) },
            icon = Icons.Outlined.Wifi,
            enabled = conditional && !rules.blockAll,
        )
    }
    if (confirmBlockAll) {
        ConfirmDialog(
            title = stringResource(R.string.app_detail_block_all_confirm_title, appLabel),
            body = stringResource(R.string.app_detail_block_all_confirm_body),
            confirmLabel = stringResource(R.string.app_detail_block_all_confirm),
            icon = Icons.Outlined.Block,
            destructive = true,
            onConfirm = {
                confirmBlockAll = false
                onRulesChange(rules.copy(blockAll = true))
            },
            onDismiss = { confirmBlockAll = false },
        )
    }
}

// ── Domains, connections, alerts ─────────────────────────────────────────────

@Composable
private fun DomainsCard(domains: List<DomainUsage>) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    SectionCard(
        title = stringResource(R.string.app_detail_domains_title),
        subtitle = if (domains.isEmpty()) null else pluralString(R.plurals.common_domains_count, domains.size),
        contentPadding = PaddingValues(bottom = Spacing.sm),
    ) {
        if (domains.isEmpty()) {
            InlineEmpty(
                text = stringResource(R.string.app_detail_domains_empty),
                modifier = Modifier.padding(horizontal = Spacing.card),
            )
        } else {
            val visible = if (expanded) domains else domains.take(CollapsedDomainCount)
            visible.forEachIndexed { index, domain ->
                if (index > 0) RowDivider(startIndent = Spacing.card + 10.dp + Spacing.md)
                DomainRow(domain = domain, showApps = false)
            }
            if (domains.size > CollapsedDomainCount) {
                TextButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.padding(horizontal = Spacing.sm),
                ) {
                    Text(
                        if (expanded) {
                            stringResource(R.string.app_detail_domains_show_less)
                        } else {
                            stringResource(R.string.app_detail_domains_show_all, domains.size)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun RecentCard(
    connections: List<ConnectionItem>,
    onOpen: (Long) -> Unit,
    onViewAll: () -> Unit,
) {
    SectionCard(
        title = stringResource(R.string.app_detail_recent_title),
        contentPadding = PaddingValues(bottom = Spacing.sm),
    ) {
        if (connections.isEmpty()) {
            InlineEmpty(
                text = stringResource(R.string.app_detail_recent_empty),
                modifier = Modifier.padding(horizontal = Spacing.card),
            )
        } else {
            connections.take(RecentConnectionCount).forEachIndexed { index, connection ->
                if (index > 0) RowDivider(startIndent = Spacing.card + IconSize.appRow + Spacing.md)
                ConnectionRow(item = connection, onClick = { onOpen(connection.id) }, showApp = false)
            }
        }
        OutlinedButton(
            onClick = onViewAll,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.card, vertical = Spacing.sm),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.List,
                contentDescription = null,
                modifier = Modifier.size(IconSize.sm),
            )
            Spacer(Modifier.width(Spacing.sm))
            Text(stringResource(R.string.app_detail_view_activity))
        }
    }
}

@Composable
private fun AlertsCard(alerts: List<AlertItem>, onNavigateToConnection: (Long) -> Unit) {
    SectionCard(
        title = stringResource(R.string.app_detail_alerts_title),
        subtitle = pluralString(R.plurals.app_detail_alerts_count, alerts.size),
        contentPadding = PaddingValues(bottom = Spacing.sm),
    ) {
        alerts.forEachIndexed { index, alert ->
            if (index > 0) RowDivider(startIndent = Spacing.card + IconSize.appRow + Spacing.md)
            val connectionId = alert.connectionId
            AlertRow(
                alert = alert,
                onClick = connectionId?.let { id -> { onNavigateToConnection(id) } },
                descriptionLines = 3,
            )
        }
    }
}
