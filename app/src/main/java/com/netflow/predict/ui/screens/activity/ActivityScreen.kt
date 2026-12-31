package com.netflow.predict.ui.screens.activity

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.FilterAltOff
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import com.netflow.predict.R
import com.netflow.predict.ui.components.*
import com.netflow.predict.ui.state.*
import com.netflow.predict.ui.theme.*
import com.netflow.predict.ui.viewmodel.ActivityViewModel

// ═════════════════════════════════════════════════════════════════════════════
//  Activity: every connection and DNS query, newest first, with filters,
//  search and an optional app filter.
// ═════════════════════════════════════════════════════════════════════════════

private enum class ActivityTab { CONNECTIONS, DNS }

/** Leading inset of row dividers: past the app icon. */
private val RowDividerInset = Spacing.card + IconSize.appRow + Spacing.md

// ── Route ────────────────────────────────────────────────────────────────────

/**
 * Activity destination. The initial arguments (from links in other screens) seed the filters;
 * afterwards the user's own choices win, also across recreation and process death.
 * [onBack] is set when Activity was opened from another screen rather than the bottom bar.
 */
@Composable
fun ActivityRoute(
    viewModel: ActivityViewModel,
    initialPackageName: String?,
    initialQuery: String?,
    initialFilter: ActivityFilter?,
    onBack: (() -> Unit)?,
    onNavigateToConnection: (connectionId: Long) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val connections = viewModel.connections.collectAsLazyPagingItems()
    val dnsQueries = viewModel.dnsQueries.collectAsLazyPagingItems()
    // The user's latest choices, saved with the screen. They start from the opening
    // arguments and are pushed into every new ViewModel: on first display and again
    // after process death, so the list always matches the visible search and chips.
    var query by rememberSaveable { mutableStateOf(initialQuery.orEmpty()) }
    var appFilterPackage by rememberSaveable { mutableStateOf(initialPackageName) }
    var filter by rememberSaveable { mutableStateOf(initialFilter) }
    OncePerScreenSession {
        appFilterPackage?.let(viewModel::setAppFilter)
        filter?.let(viewModel::setFilter)
        if (query.isNotEmpty()) viewModel.setQuery(query)
    }
    ActivityScreen(
        state = state,
        query = query,
        connections = connections,
        dnsQueries = dnsQueries,
        onQueryChange = {
            query = it
            viewModel.setQuery(it)
        },
        onFilterChange = {
            filter = it
            viewModel.setFilter(it)
        },
        onClearAppFilter = {
            appFilterPackage = null
            viewModel.setAppFilter(null)
        },
        onBack = onBack,
        onNavigateToConnection = onNavigateToConnection,
    )
}

// ── Screen ───────────────────────────────────────────────────────────────────

/** Stateless Activity screen. [query] is the text in the search field. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityScreen(
    state: ActivityUiState,
    query: String,
    connections: LazyPagingItems<ConnectionItem>,
    dnsQueries: LazyPagingItems<DnsItem>,
    onQueryChange: (String) -> Unit,
    onFilterChange: (ActivityFilter) -> Unit,
    onClearAppFilter: () -> Unit,
    onBack: (() -> Unit)?,
    onNavigateToConnection: (connectionId: Long) -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf(ActivityTab.CONNECTIONS) }
    // Hoisted so each tab keeps its scroll position while the other one is shown.
    val connectionsListState = rememberLazyListState()
    val dnsListState = rememberLazyListState()
    val subtitle = if (state.isMonitoring) {
        pluralString(R.plurals.activity_subtitle_live, state.activeConnections)
    } else {
        stringResource(R.string.activity_subtitle_off)
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            NetFlowTopBar(
                title = stringResource(R.string.activity_title),
                subtitle = subtitle,
                navigationIcon = { if (onBack != null) BackButton(onClick = onBack) },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding())
                .imePadding(),
        ) {
            PrimaryTabRow(
                selectedTabIndex = tab.ordinal,
                containerColor = MaterialTheme.colorScheme.background,
            ) {
                ActivityTab.entries.forEach { entry ->
                    Tab(
                        selected = tab == entry,
                        onClick = { tab = entry },
                        text = {
                            Text(
                                text = stringResource(
                                    when (entry) {
                                        ActivityTab.CONNECTIONS -> R.string.activity_tab_connections
                                        ActivityTab.DNS -> R.string.activity_tab_dns
                                    },
                                ),
                                style = MaterialTheme.typography.titleSmall,
                            )
                        },
                    )
                }
            }
            SearchField(
                query = query,
                onQueryChange = onQueryChange,
                placeholder = stringResource(
                    when (tab) {
                        ActivityTab.CONNECTIONS -> R.string.activity_search_connections
                        ActivityTab.DNS -> R.string.activity_search_dns
                    },
                ),
                modifier = Modifier.padding(horizontal = Spacing.screen, vertical = Spacing.md),
            )
            FilterBar(
                tab = tab,
                state = state,
                onFilterChange = onFilterChange,
                onClearAppFilter = onClearAppFilter,
            )
            val listPadding = PaddingValues(bottom = padding.calculateBottomPadding() + Spacing.lg)
            Crossfade(targetState = tab, label = "activityTab") { current ->
                when (current) {
                    ActivityTab.CONNECTIONS -> ConnectionsList(
                        items = connections,
                        listState = connectionsListState,
                        state = state,
                        query = query,
                        contentPadding = listPadding,
                        onShowAll = {
                            onFilterChange(ActivityFilter.ALL)
                            onClearAppFilter()
                        },
                        onOpen = onNavigateToConnection,
                    )
                    ActivityTab.DNS -> DnsList(
                        items = dnsQueries,
                        listState = dnsListState,
                        state = state,
                        query = query,
                        contentPadding = listPadding,
                        onClearAppFilter = onClearAppFilter,
                    )
                }
            }
        }
    }
}

// ── Filters ──────────────────────────────────────────────────────────────────

@Composable
private fun FilterBar(
    tab: ActivityTab,
    state: ActivityUiState,
    onFilterChange: (ActivityFilter) -> Unit,
    onClearAppFilter: () -> Unit,
) {
    val appChip: (@Composable () -> Unit)? = state.appFilter?.let { app ->
        { AppFilterChip(app = app, onClear = onClearAppFilter) }
    }
    when (tab) {
        ActivityTab.CONNECTIONS -> FilterChipRow(
            options = ActivityFilter.entries,
            selected = state.filter,
            onSelect = onFilterChange,
            label = { stringResource(it.labelRes) },
            leading = appChip,
            modifier = Modifier.padding(bottom = Spacing.sm),
        )
        ActivityTab.DNS -> if (appChip != null) {
            Row(Modifier.padding(start = Spacing.screen, end = Spacing.screen, bottom = Spacing.sm)) { appChip() }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
}

@Composable
private fun AppFilterChip(app: AppRef, onClear: () -> Unit) {
    InputChip(
        selected = true,
        onClick = onClear,
        label = { Text(app.label, maxLines = 1) },
        avatar = { AppIcon(app = app, size = InputChipDefaults.AvatarSize) },
        trailingIcon = {
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = stringResource(R.string.activity_clear_app_filter, app.label),
                modifier = Modifier.size(InputChipDefaults.IconSize),
            )
        },
        shape = PillShape,
    )
}

// ── Connections ──────────────────────────────────────────────────────────────

@Composable
private fun ConnectionsList(
    items: LazyPagingItems<ConnectionItem>,
    listState: LazyListState,
    state: ActivityUiState,
    query: String,
    contentPadding: PaddingValues,
    onShowAll: () -> Unit,
    onOpen: (Long) -> Unit,
) {
    val refresh = items.loadState.refresh
    when {
        items.itemCount == 0 && refresh is LoadState.Loading -> SkeletonList(Modifier.padding(contentPadding))
        items.itemCount == 0 && refresh is LoadState.Error -> ErrorState(
            onRetry = items::retry,
            modifier = Modifier.padding(contentPadding),
        )
        items.itemCount == 0 -> ConnectionsEmpty(state = state, query = query, onShowAll = onShowAll)
        else -> LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
        ) {
            items(
                count = items.itemCount,
                key = items.itemKey { it.id },
                contentType = items.itemContentType { "connection" },
            ) { index ->
                val item = items[index]
                if (index > 0) RowDivider(startIndent = RowDividerInset)
                if (item != null) {
                    ConnectionRow(item = item, onClick = { onOpen(item.id) })
                } else {
                    SkeletonListRow()
                }
            }
            appendFooter(items.loadState.append, onRetry = items::retry)
        }
    }
}

@Composable
private fun ConnectionsEmpty(state: ActivityUiState, query: String, onShowAll: () -> Unit) {
    val filtered = state.filter != ActivityFilter.ALL || state.appFilter != null
    when {
        query.isNotBlank() -> EmptyState(
            icon = Icons.Outlined.SearchOff,
            title = stringResource(R.string.activity_empty_search_title, query.trim()),
            body = stringResource(R.string.activity_empty_search_body),
        )
        filtered -> EmptyState(
            icon = Icons.Outlined.FilterAltOff,
            title = stringResource(R.string.activity_empty_filter_title),
            body = stringResource(R.string.activity_empty_filter_body),
            actionLabel = stringResource(R.string.activity_show_all),
            onAction = onShowAll,
        )
        state.isMonitoring -> EmptyState(
            icon = Icons.Outlined.SwapVert,
            title = stringResource(R.string.activity_empty_waiting_title),
            body = stringResource(R.string.activity_empty_waiting_body),
        )
        else -> EmptyState(
            icon = Icons.Outlined.SwapVert,
            title = stringResource(R.string.activity_empty_off_title),
            body = stringResource(R.string.activity_empty_off_body),
        )
    }
}

// ── DNS ──────────────────────────────────────────────────────────────────────

@Composable
private fun DnsList(
    items: LazyPagingItems<DnsItem>,
    listState: LazyListState,
    state: ActivityUiState,
    query: String,
    contentPadding: PaddingValues,
    onClearAppFilter: () -> Unit,
) {
    val refresh = items.loadState.refresh
    when {
        items.itemCount == 0 && refresh is LoadState.Loading -> SkeletonList(Modifier.padding(contentPadding))
        items.itemCount == 0 && refresh is LoadState.Error -> ErrorState(
            onRetry = items::retry,
            modifier = Modifier.padding(contentPadding),
        )
        items.itemCount == 0 -> when {
            query.isNotBlank() -> EmptyState(
                icon = Icons.Outlined.SearchOff,
                title = stringResource(R.string.activity_empty_search_title, query.trim()),
                body = stringResource(R.string.activity_empty_dns_search_body),
            )
            state.appFilter != null -> EmptyState(
                icon = Icons.Outlined.FilterAltOff,
                title = stringResource(R.string.activity_empty_dns_app_title),
                body = stringResource(R.string.activity_empty_dns_app_body),
                actionLabel = stringResource(R.string.activity_show_all),
                onAction = onClearAppFilter,
            )
            else -> EmptyState(
                icon = Icons.Outlined.Dns,
                title = stringResource(R.string.activity_empty_dns_title),
                body = stringResource(
                    if (state.isMonitoring) R.string.activity_empty_dns_body_on else R.string.activity_empty_off_body,
                ),
            )
        }
        else -> LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
        ) {
            items(
                count = items.itemCount,
                key = items.itemKey { it.id },
                contentType = items.itemContentType { "dns" },
            ) { index ->
                val item = items[index]
                if (index > 0) RowDivider(startIndent = RowDividerInset)
                if (item != null) DnsRow(item = item) else SkeletonListRow()
            }
            appendFooter(items.loadState.append, onRetry = items::retry)
        }
    }
}

// ── Paging footer ────────────────────────────────────────────────────────────

private fun LazyListScope.appendFooter(append: LoadState, onRetry: () -> Unit) {
    when (append) {
        is LoadState.Loading -> item(key = "append-loading") { LoadingMoreRow() }
        is LoadState.Error -> item(key = "append-error") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = Spacing.md),
                contentAlignment = Alignment.Center,
            ) {
                TextButton(onClick = onRetry) { Text(stringResource(R.string.activity_load_more_failed)) }
            }
        }
        is LoadState.NotLoading -> Unit
    }
}
