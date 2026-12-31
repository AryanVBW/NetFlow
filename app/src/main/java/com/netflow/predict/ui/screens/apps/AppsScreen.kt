package com.netflow.predict.ui.screens.apps

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.TrackChanges
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.netflow.predict.R
import com.netflow.predict.ui.components.*
import com.netflow.predict.ui.state.*
import com.netflow.predict.ui.theme.*
import com.netflow.predict.ui.viewmodel.AppsViewModel

// ═════════════════════════════════════════════════════════════════════════════
//  Apps: every app that used the network in the selected period, sortable and
//  searchable, with tracker / AI counts and risk.
// ═════════════════════════════════════════════════════════════════════════════

private val PeriodOptions = listOf(1, 7, 30)
private const val Separator = " · "

// ── Route ────────────────────────────────────────────────────────────────────

/** Apps destination. */
@Composable
fun AppsRoute(
    viewModel: AppsViewModel,
    onNavigateToApp: (packageName: String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf(state.query) }
    // After process death the field keeps its text while the ViewModel starts empty.
    OncePerScreenSession { if (query.isNotEmpty()) viewModel.setQuery(query) }
    AppsScreen(
        state = state,
        query = query,
        onQueryChange = {
            query = it
            viewModel.setQuery(it)
        },
        onSortChange = viewModel::setSort,
        onShowSystemChange = viewModel::setShowSystem,
        onPeriodChange = viewModel::setPeriod,
        onNavigateToApp = onNavigateToApp,
    )
}

// ── Screen ───────────────────────────────────────────────────────────────────

/** Stateless Apps screen. [query] is the text in the search field. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppsScreen(
    state: AppsUiState,
    query: String,
    onQueryChange: (String) -> Unit,
    onSortChange: (AppSort) -> Unit,
    onShowSystemChange: (Boolean) -> Unit,
    onPeriodChange: (Int) -> Unit,
    onNavigateToApp: (packageName: String) -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            NetFlowTopBar(
                title = stringResource(R.string.apps_title),
                subtitle = if (state.loading) null else pluralString(R.plurals.apps_subtitle, state.items.size),
                actions = { SortMenu(selected = state.sort, onSelect = onSortChange) },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding())
                .imePadding(),
        ) {
            SearchField(
                query = query,
                onQueryChange = onQueryChange,
                placeholder = stringResource(R.string.apps_search),
                modifier = Modifier.padding(horizontal = Spacing.screen, vertical = Spacing.sm),
            )
            SegmentedChoice(
                options = PeriodOptions,
                selected = state.periodDays,
                onSelect = onPeriodChange,
                label = { periodLabel(it) },
                modifier = Modifier.padding(horizontal = Spacing.screen, vertical = Spacing.xs),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.screen),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.apps_sorted_by, stringResource(state.sort.labelRes)),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = state.showSystem,
                    onClick = { onShowSystemChange(!state.showSystem) },
                    label = { Text(stringResource(R.string.apps_show_system)) },
                    leadingIcon = if (state.showSystem) {
                        {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                            )
                        }
                    } else {
                        null
                    },
                    shape = PillShape,
                )
            }
            HorizontalDivider(
                modifier = Modifier.padding(top = Spacing.xs),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
            )
            val listPadding = PaddingValues(bottom = padding.calculateBottomPadding() + Spacing.lg)
            when {
                state.loading -> SkeletonList(Modifier.padding(listPadding))
                state.items.isEmpty() -> AppsEmpty(
                    state = state,
                    query = query,
                    onShowSystem = { onShowSystemChange(true) },
                )
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = listPadding,
                ) {
                    itemsIndexed(state.items, key = { _, item -> "${item.app.uid}:${item.app.packageName}" }) { index, item ->
                        if (index > 0) RowDivider(startIndent = Spacing.card + IconSize.appRow + Spacing.md)
                        AppListRow(item = item, onClick = { onNavigateToApp(item.app.packageName) })
                    }
                }
            }
        }
    }
}

@Composable
private fun periodLabel(days: Int): String = when (days) {
    1 -> stringResource(R.string.apps_period_today)
    else -> pluralString(R.plurals.apps_period_days, days)
}

@Composable
private fun SortMenu(selected: AppSort, onSelect: (AppSort) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Sort,
                contentDescription = stringResource(R.string.apps_sort),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            AppSort.entries.forEach { sort ->
                DropdownMenuItem(
                    text = { Text(stringResource(sort.labelRes)) },
                    leadingIcon = { RadioButton(selected = sort == selected, onClick = null) },
                    onClick = {
                        expanded = false
                        onSelect(sort)
                    },
                )
            }
        }
    }
}

@Composable
private fun AppsEmpty(state: AppsUiState, query: String, onShowSystem: () -> Unit) {
    when {
        query.isNotBlank() -> EmptyState(
            icon = Icons.Outlined.SearchOff,
            title = stringResource(R.string.apps_empty_search_title, query.trim()),
            body = stringResource(R.string.apps_empty_search_body),
        )
        !state.showSystem -> EmptyState(
            icon = Icons.Outlined.Apps,
            title = stringResource(R.string.apps_empty_title),
            body = stringResource(R.string.apps_empty_system_hidden_body),
            actionLabel = stringResource(R.string.apps_show_system_action),
            onAction = onShowSystem,
        )
        else -> EmptyState(
            icon = Icons.Outlined.Apps,
            title = stringResource(R.string.apps_empty_title),
            body = if (state.periodDays == 1) {
                stringResource(R.string.apps_empty_body_today)
            } else {
                pluralString(R.plurals.apps_empty_body_days, state.periodDays)
            },
        )
    }
}

// ── Row ──────────────────────────────────────────────────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppListRow(item: AppListItem, onClick: () -> Unit) {
    val colors = NetFlowTheme.colors
    val now = LocalNow.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickableRow(onClick = onClick, onClickLabel = stringResource(R.string.common_open_details))
            .padding(horizontal = Spacing.card, vertical = Spacing.md),
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        AppIcon(app = item.app, modifier = Modifier.padding(top = 2.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = item.app.label,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOf(
                    pluralString(R.plurals.common_connections_count, item.connections),
                    pluralString(R.plurals.common_domains_count, item.domains),
                    formatRelativeTime(item.lastActive, now),
                ).joinToString(Separator),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val showBadges = item.trackerDomains > 0 || item.aiDomains > 0 || item.blocked ||
                item.risk == RiskLevel.MEDIUM || item.risk == RiskLevel.HIGH || item.app.isSystem
            if (showBadges) {
                FlowRow(
                    modifier = Modifier.padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs + 2.dp),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    if (item.risk == RiskLevel.MEDIUM || item.risk == RiskLevel.HIGH) RiskBadge(level = item.risk)
                    if (item.blocked) {
                        ToneBadge(
                            text = stringResource(R.string.apps_blocked),
                            tone = colors.danger,
                            icon = Icons.Outlined.Block,
                        )
                    }
                    if (item.trackerDomains > 0) {
                        ToneBadge(
                            text = pluralString(R.plurals.apps_trackers_count, item.trackerDomains),
                            tone = colors.categoryAdvertising,
                            icon = Icons.Outlined.TrackChanges,
                        )
                    }
                    if (item.aiDomains > 0) {
                        ToneBadge(
                            text = pluralString(R.plurals.apps_ai_count, item.aiDomains),
                            tone = colors.categoryAi,
                            icon = Icons.Outlined.AutoAwesome,
                        )
                    }
                    if (item.app.isSystem) {
                        ToneBadge(text = stringResource(R.string.common_system_app), tone = colors.neutral)
                    }
                }
            }
        }
        BytesPair(sent = item.bytesSent, received = item.bytesReceived)
    }
}
