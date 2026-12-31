package com.netflow.predict.ui.viewmodel

import android.net.Uri
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.map
import com.netflow.predict.BuildConfig
import com.netflow.predict.data.capture.TimeBuckets
import com.netflow.predict.data.capture.TrafficRecorder
import com.netflow.predict.data.device.VisibilityChecker
import com.netflow.predict.data.export.DataExporter
import com.netflow.predict.data.local.entity.AppDomainCountsRow
import com.netflow.predict.data.local.entity.AppTrafficRow
import com.netflow.predict.data.repository.ActivityRepository
import com.netflow.predict.data.repository.AlertRepository
import com.netflow.predict.data.repository.ConnectionQuery
import com.netflow.predict.data.repository.DataMaintenance
import com.netflow.predict.data.repository.DnsQuery
import com.netflow.predict.data.repository.RulesRepository
import com.netflow.predict.data.repository.SettingsRepository
import com.netflow.predict.data.repository.TrafficRepository
import com.netflow.predict.di.ApplicationScope
import com.netflow.predict.engine.intel.DomainCategory
import com.netflow.predict.service.MonitoringController
import com.netflow.predict.ui.state.*
import com.netflow.predict.worker.RiskAnalyzer
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.time.ZoneId
import javax.inject.Inject

// ═════════════════════════════════════════════════════════════════════════════
//  ViewModels. Public members (state flows + functions) are the contract screens use;
//  everything else is private. Flows are shared with WhileSubscribed(5 s) so a rotation
//  does not restart the queries.
// ═════════════════════════════════════════════════════════════════════════════

private const val STOP_TIMEOUT_MS = 5_000L
private const val SEARCH_DEBOUNCE_MS = 300L
private const val HOME_TOP_COUNT = 5
private const val HOME_RECENT_ALERTS = 3
private const val APPS_MAX_PERIOD_DAYS = 30
private const val DETAIL_DAYS = 7
private const val DETAIL_DOMAIN_LIMIT = 50
private const val DETAIL_RECENT_LIMIT = 20
private const val DETAIL_ALERT_LIMIT = 20
private const val INSIGHTS_REPORT_DAYS = 7
private const val INSIGHTS_LIST_LIMIT = 20
private const val INSIGHTS_TOP_UPLOADERS = 5
private const val INSIGHTS_ALERT_LIMIT = 200

// ── Main ─────────────────────────────────────────────────────────────────────

@HiltViewModel
class MainViewModel @Inject constructor(
    private val settings: SettingsRepository,
) : ViewModel() {

    val state: StateFlow<MainUiState> = settings.settings
        .map {
            MainUiState(
                ready = true,
                theme = it.theme,
                onboardingComplete = it.onboardingComplete,
                appLockEnabled = it.appLockEnabled,
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), MainUiState())

    fun completeOnboarding() {
        viewModelScope.launch { settings.setOnboardingComplete(true) }
    }
}

// ── Home ─────────────────────────────────────────────────────────────────────

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val controller: MonitoringController,
    recorder: TrafficRecorder,
    traffic: TrafficRepository,
    alerts: AlertRepository,
    private val visibility: VisibilityChecker,
) : ViewModel() {

    private val visibilityIssues = MutableStateFlow<List<VisibilityIssue>>(emptyList())

    private class Live(
        val status: MonitorStatus,
        val uptimeSeconds: Long,
        val rateUp: Long,
        val rateDown: Long,
        val active: Int,
        val throughput: List<ThroughputPoint>,
    )

    private class Dashboard(
        val today: DailyTotals,
        val hourly: List<UsageBucket>,
        val uploaders: List<AppUsage>,
        val domains: List<DomainUsage>,
    )

    private class Attention(
        val alerts: List<AlertItem>,
        val unread: Int,
        val risk: RiskSummary?,
        val issues: List<VisibilityIssue>,
    )

    private val live: Flow<Live> = combine(
        controller.state,
        recorder.stats,
        recorder.throughput,
        recorder.activeConnections,
    ) { monitor, stats, throughput, active ->
        val on = monitor.status == MonitorStatus.ON
        val uptime = when {
            !on -> 0L
            stats.uptimeMs > 0 -> stats.uptimeMs / 1_000
            else -> ((System.currentTimeMillis() - monitor.startedAt) / 1_000).coerceAtLeast(0)
        }
        Live(
            status = monitor.status,
            uptimeSeconds = uptime,
            rateUp = if (on) stats.rateOutBps else 0,
            rateDown = if (on) stats.rateInBps else 0,
            active = if (on) active else 0,
            throughput = if (on) throughput else emptyList(),
        )
    }

    private val dashboard: Flow<Dashboard> = localDayStarts().flatMapLatest { today ->
        val totals = combine(traffic.totals(today), traffic.distinctDomains(today)) { totals, domains ->
            totals.toDailyTotals(domains)
        }
        val hourly = localHourTicks().flatMapLatest { now ->
            val zone = ZoneId.systemDefault()
            traffic.hourly(TimeBuckets.hourStart(nowMs = now, zone = zone, hoursAgo = 23))
                .map { rows -> hourlyBuckets(rows = rows, nowMs = System.currentTimeMillis(), zone = zone) }
        }
        val uploaders = traffic.appTraffic(today).map { rows ->
            rows.filter { it.bytesOut > 0 }.sortedByDescending { it.bytesOut }.take(HOME_TOP_COUNT).map { it.toUsage() }
        }
        val domains = traffic.topDomains(today, HOME_TOP_COUNT).map { rows -> rows.map { it.toUsage() } }
        combine(totals, hourly, uploaders, domains, ::Dashboard)
    }

    private val attention: Flow<Attention> = combine(
        alerts.active(HOME_RECENT_ALERTS),
        alerts.unreadCount(),
        traffic.latestRisk(),
        visibilityIssues,
    ) { recent, unread, risk, issues ->
        Attention(recent.map { it.toItem() }, unread, risk?.toSummary(), issues)
    }

    val state: StateFlow<HomeUiState> = combine(live, dashboard, attention) { live, dashboard, attention ->
        HomeUiState(
            loading = false,
            status = live.status,
            uptimeSeconds = live.uptimeSeconds,
            rateUpBps = live.rateUp,
            rateDownBps = live.rateDown,
            activeConnections = live.active,
            throughput = live.throughput,
            today = dashboard.today,
            hourly = dashboard.hourly,
            topUploaders = dashboard.uploaders,
            topDomains = dashboard.domains,
            recentAlerts = attention.alerts,
            unreadAlerts = attention.unread,
            risk = attention.risk,
            visibilityIssues = attention.issues,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), HomeUiState())

    init {
        viewModelScope.launch {
            controller.state.map { it.status }.distinctUntilChanged().collect { checkVisibility(it) }
        }
    }

    /** Call only after VpnService.prepare() returned null or the consent activity returned RESULT_OK. */
    fun startMonitoring() = controller.start()

    fun stopMonitoring() = controller.stop()

    /** Re-evaluates visibility issues (e.g. after returning from system settings). */
    fun refreshVisibility() {
        viewModelScope.launch { checkVisibility(controller.state.value.status) }
    }

    private suspend fun checkVisibility(status: MonitorStatus) {
        visibilityIssues.value = try {
            visibility.check(status).map(Labels::visibility)
        } catch (e: Exception) {
            Log.w(TAG, "Visibility check failed", e)
            emptyList()
        }
    }

    private companion object {
        const val TAG = "HomeViewModel"
    }
}

// ── Activity ─────────────────────────────────────────────────────────────────

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class ActivityViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val activity: ActivityRepository,
    private val traffic: TrafficRepository,
    private val controller: MonitoringController,
    recorder: TrafficRecorder,
) : ViewModel() {

    private class AppSelection(val ref: AppRef, val appId: Long)

    private val filter = MutableStateFlow(ActivityFilter.ALL)
    private val query = MutableStateFlow("")
    private val app = MutableStateFlow<AppSelection?>(null)

    private val search: Flow<String> = query
        .debounce { if (it.isBlank()) 0L else SEARCH_DEBOUNCE_MS }
        .map { it.trim() }
        .distinctUntilChanged()

    private val appId: Flow<Long?> = app.map { it?.appId }.distinctUntilChanged()

    val state: StateFlow<ActivityUiState> = combine(
        filter,
        query,
        app,
        controller.state,
        recorder.activeConnections,
    ) { filter, query, app, monitor, active ->
        val on = monitor.status == MonitorStatus.ON
        ActivityUiState(
            filter = filter,
            query = query,
            appFilter = app?.ref,
            isMonitoring = on,
            activeConnections = if (on) active else 0,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), ActivityUiState())

    /** Newest first; honours filter, query and app filter. */
    val connections: Flow<PagingData<ConnectionItem>> = combine(filter, search, appId) { filter, search, appId ->
        ConnectionQuery(filter = filter, appId = appId, search = search)
    }
        .distinctUntilChanged()
        .flatMapLatest { query ->
            activity.connections(query).map { page ->
                val monitoring = controller.isRunning
                page.map { it.toItem(monitoring) }
            }
        }
        .cachedIn(viewModelScope)

    /** Newest first; honours query and app filter. */
    val dnsQueries: Flow<PagingData<DnsItem>> = combine(search, appId) { search, appId ->
        DnsQuery(appId = appId, search = search)
    }
        .distinctUntilChanged()
        .flatMapLatest { query -> activity.dnsQueries(query).map { page -> page.map { it.toItem() } } }
        .cachedIn(viewModelScope)

    init {
        savedStateHandle.get<String>(NavArgs.PACKAGE_NAME)?.takeIf { it.isNotBlank() }?.let(::setAppFilter)
    }

    fun setFilter(filter: ActivityFilter) {
        this.filter.value = filter
    }

    fun setQuery(query: String) {
        this.query.value = query
    }

    /** null clears the app filter. */
    fun setAppFilter(packageName: String?) {
        if (packageName == null) {
            app.value = null
            return
        }
        viewModelScope.launch {
            app.value = traffic.findApp(packageName)?.let { AppSelection(it.toRef(), it.id) }
        }
    }
}

// ── Connection detail ────────────────────────────────────────────────────────

/** Reads [NavArgs.CONNECTION_ID] (Long) from [savedStateHandle]. */
@HiltViewModel
class ConnectionDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    traffic: TrafficRepository,
    private val rules: RulesRepository,
    private val controller: MonitoringController,
) : ViewModel() {

    private val connectionId: Long? = when (val raw = savedStateHandle.get<Any?>(NavArgs.CONNECTION_ID)) {
        is Long -> raw
        is Int -> raw.toLong()
        is String -> raw.toLongOrNull()
        else -> null
    }

    val state: StateFlow<ConnectionDetailUiState> = (
        connectionId?.let { id ->
            combine(traffic.connection(id), traffic.httpRequests(id), controller.state) { row, requests, monitor ->
                if (row == null) return@combine ConnectionDetailUiState(loading = false, notFound = true)
                val c = row.connection
                val item = row.toItem(monitoring = monitor.status == MonitorStatus.ON)
                ConnectionDetailUiState(
                    loading = false,
                    connection = item,
                    sni = c.sni,
                    dnsName = c.dnsName,
                    httpHost = c.httpHost,
                    alpn = c.alpn,
                    tlsVersion = c.tlsVersion,
                    ipVersion = c.ipVersion,
                    srcPort = c.srcPort,
                    packetsSent = c.packetsOut,
                    packetsReceived = c.packetsIn,
                    networkLabel = Labels.network(c.networkType),
                    screenOnAtStart = c.screenOnAtStart,
                    closeReason = Labels.closeReason(c.closeReason),
                    serviceDescription = Labels.serviceDescription(row.service, row.organization),
                    httpRequests = requests.map { it.toItem() },
                    explanations = item.flags
                        .map { flag ->
                            Labels.explain(
                                flag = flag,
                                host = c.host ?: c.dstIp,
                                category = c.category,
                                service = row.service,
                                organization = row.organization,
                            )
                        }
                        .sortedByDescending { it.severity },
                    domainBlocked = row.domainBlocked ?: false,
                    domainTrusted = row.domainTrusted ?: false,
                )
            }
        } ?: flowOf(ConnectionDetailUiState(loading = false, notFound = true))
        ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), ConnectionDetailUiState())

    fun setDomainBlocked(blocked: Boolean) {
        val target = domainKey() ?: return
        viewModelScope.launch { rules.setDomainBlocked(target, blocked) }
    }

    fun setDomainTrusted(trusted: Boolean) {
        val target = domainKey() ?: return
        viewModelScope.launch { rules.setDomainTrusted(target, trusted) }
    }

    /** The hostname, or the IP address for connections without one. */
    private fun domainKey(): String? = state.value.connection?.let { it.host ?: it.dstIp }
}

// ── Apps ─────────────────────────────────────────────────────────────────────

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AppsViewModel @Inject constructor(
    traffic: TrafficRepository,
) : ViewModel() {

    private val sort = MutableStateFlow(AppSort.DATA_SENT)
    private val query = MutableStateFlow("")
    private val showSystem = MutableStateFlow(true)
    private val periodDays = MutableStateFlow(1)

    private val items: Flow<List<AppListItem>> = periodDays.flatMapLatest { days ->
        localDayStarts(daysBack = days - 1).flatMapLatest { since ->
            combine(traffic.appTraffic(since), traffic.appDomainCounts(since), traffic.apps()) { rows, counts, apps ->
                val countsByApp = counts.associateBy { it.appId }
                val appsById = apps.associateBy { it.id }
                rows.mapNotNull { row ->
                    val app = appsById[row.appId] ?: return@mapNotNull null
                    val domainCounts = countsByApp[row.appId]
                    AppListItem(
                        app = app.toRef(),
                        bytesSent = row.bytesOut,
                        bytesReceived = row.bytesIn,
                        connections = row.connections,
                        domains = domainCounts?.domains ?: 0,
                        trackerDomains = domainCounts?.trackerDomains ?: 0,
                        aiDomains = domainCounts?.aiDomains ?: 0,
                        lastActive = app.lastSeen,
                        risk = app.riskLevel,
                        blocked = app.blockAll,
                    )
                }
            }
        }
    }

    val state: StateFlow<AppsUiState> = combine(items, sort, query, showSystem, periodDays) { items, sort, query, system, days ->
        val needle = query.trim()
        AppsUiState(
            loading = false,
            items = items
                .filter { system || !it.app.isSystem }
                .filter {
                    needle.isEmpty() || it.app.label.contains(needle, ignoreCase = true) ||
                        it.app.packageName.contains(needle, ignoreCase = true)
                }
                .sortedWith(comparatorFor(sort)),
            sort = sort,
            query = query,
            showSystem = system,
            periodDays = days,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), AppsUiState())

    fun setSort(sort: AppSort) {
        this.sort.value = sort
    }

    fun setQuery(query: String) {
        this.query.value = query
    }

    fun setShowSystem(show: Boolean) {
        showSystem.value = show
    }

    /** 1, 7 or 30. */
    fun setPeriod(days: Int) {
        periodDays.value = days.coerceIn(1, APPS_MAX_PERIOD_DAYS)
    }

    private fun comparatorFor(sort: AppSort): Comparator<AppListItem> {
        val primary: Comparator<AppListItem> = when (sort) {
            AppSort.DATA_SENT -> compareByDescending { it.bytesSent }
            AppSort.TOTAL_DATA -> compareByDescending { it.bytesSent + it.bytesReceived }
            AppSort.CONNECTIONS -> compareByDescending { it.connections }
            AppSort.TRACKERS -> compareByDescending<AppListItem> { it.trackerDomains }.thenByDescending { it.connections }
            AppSort.RISK -> compareByDescending<AppListItem> { riskRank(it.risk) }.thenByDescending { it.bytesSent }
            AppSort.RECENT -> compareByDescending { it.lastActive }
        }
        return primary.thenBy(String.CASE_INSENSITIVE_ORDER) { it.app.label }
    }

    private fun riskRank(level: RiskLevel): Int = when (level) {
        RiskLevel.HIGH -> 3
        RiskLevel.MEDIUM -> 2
        RiskLevel.LOW -> 1
        RiskLevel.UNKNOWN -> 0
    }
}

// ── App detail ───────────────────────────────────────────────────────────────

/** Reads [NavArgs.PACKAGE_NAME] (String) from [savedStateHandle]. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AppDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    traffic: TrafficRepository,
    alerts: AlertRepository,
    private val rules: RulesRepository,
    private val controller: MonitoringController,
) : ViewModel() {

    private val packageName: String? = savedStateHandle.get<String>(NavArgs.PACKAGE_NAME)

    private class Stats(
        val traffic: AppTrafficRow?,
        val counts: AppDomainCountsRow?,
        val daily: List<UsageBucket>,
        val domains: List<DomainUsage>,
    )

    val state: StateFlow<AppDetailUiState> = (
        packageName?.let { pkg ->
            val app = traffic.app(pkg)
            app.map { it?.id }.distinctUntilChanged().flatMapLatest { appId ->
                if (appId == null) return@flatMapLatest flowOf(AppDetailUiState(loading = false, notFound = true))
                val stats = localDayStarts(daysBack = DETAIL_DAYS - 1).flatMapLatest { since ->
                    combine(
                        traffic.appTraffic(appId, since),
                        traffic.appDomainCounts(appId, since),
                        traffic.appHourly(appId, since),
                        traffic.appDomains(appId, since, DETAIL_DOMAIN_LIMIT),
                    ) { row, counts, hourly, domains ->
                        Stats(
                            traffic = row,
                            counts = counts,
                            daily = dailyBuckets(
                                rows = hourly,
                                nowMs = System.currentTimeMillis(),
                                zone = ZoneId.systemDefault(),
                                count = DETAIL_DAYS,
                            ),
                            domains = domains.map { it.toUsage() },
                        )
                    }
                }
                combine(
                    app.filterNotNull(),
                    stats,
                    traffic.recentConnections(appId, DETAIL_RECENT_LIMIT),
                    alerts.forApp(appId, DETAIL_ALERT_LIMIT),
                    controller.state,
                ) { entity, stats, recent, appAlerts, monitor ->
                    val monitoring = monitor.status == MonitorStatus.ON
                    AppDetailUiState(
                        loading = false,
                        item = AppListItem(
                            app = entity.toRef(),
                            bytesSent = stats.traffic?.bytesOut ?: 0,
                            bytesReceived = stats.traffic?.bytesIn ?: 0,
                            connections = stats.traffic?.connections ?: 0,
                            domains = stats.counts?.domains ?: 0,
                            trackerDomains = stats.counts?.trackerDomains ?: 0,
                            aiDomains = stats.counts?.aiDomains ?: 0,
                            lastActive = entity.lastSeen,
                            risk = entity.riskLevel,
                            blocked = entity.blockAll,
                        ),
                        firstSeen = entity.firstSeen,
                        daily = stats.daily,
                        domains = stats.domains,
                        recent = recent.map { it.toItem(monitoring) },
                        alerts = appAlerts.map { it.toItem() },
                        rules = entity.toRules(),
                        risk = entity.toRisk(),
                    )
                }
            }
        } ?: flowOf(AppDetailUiState(loading = false, notFound = true))
        ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), AppDetailUiState())

    fun updateRules(rules: AppRulesState) {
        val pkg = packageName ?: return
        viewModelScope.launch { this@AppDetailViewModel.rules.updateAppRules(pkg, rules) }
    }

}

// ── Insights ─────────────────────────────────────────────────────────────────

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class InsightsViewModel @Inject constructor(
    traffic: TrafficRepository,
    private val alerts: AlertRepository,
    private val analyzer: RiskAnalyzer,
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {

    private val report: Flow<PrivacyReport> = localDayStarts(daysBack = INSIGHTS_REPORT_DAYS - 1).flatMapLatest { since ->
        val domains = combine(
            traffic.domainsByCategory(since, listOf(DomainCategory.ADVERTISING, DomainCategory.ANALYTICS), INSIGHTS_LIST_LIMIT),
            traffic.domainsByCategory(since, listOf(DomainCategory.AI), INSIGHTS_LIST_LIMIT),
            traffic.cleartextDomains(since, INSIGHTS_LIST_LIMIT),
        ) { trackers, ai, cleartext -> Triple(trackers, ai, cleartext) }
        combine(domains, traffic.appTraffic(since), traffic.piiFindings(since), traffic.totals(since)) { lists, apps, pii, totals ->
            PrivacyReport(
                periodDays = INSIGHTS_REPORT_DAYS,
                trackers = lists.first.map { it.toUsage() },
                aiServices = lists.second.map { it.toUsage() },
                cleartextHosts = lists.third.map { it.toUsage() },
                topUploaders = apps.filter { it.bytesOut > 0 }.sortedByDescending { it.bytesOut }.take(INSIGHTS_TOP_UPLOADERS)
                    .map { it.toUsage() },
                piiFindings = pii,
                blockedConnections = totals.blockedConnections,
            )
        }
    }

    val state: StateFlow<InsightsUiState> = combine(
        traffic.latestRisk(),
        alerts.active(INSIGHTS_ALERT_LIMIT),
        traffic.appsAtRisk(),
        report,
        analyzer.running,
    ) { risk, active, atRisk, report, running ->
        InsightsUiState(
            loading = false,
            risk = risk?.toSummary(),
            alerts = active.map { it.toItem() },
            appsAtRisk = atRisk.mapNotNull { it.toRisk() },
            report = report,
            analysisRunning = running,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), InsightsUiState())

    fun markRead(alertId: Long) {
        viewModelScope.launch { alerts.markRead(alertId) }
    }

    fun markAllRead() {
        viewModelScope.launch { alerts.markAllRead() }
    }

    /** Removes the alert from the list. */
    fun dismiss(alertId: Long) {
        viewModelScope.launch { alerts.dismiss(alertId) }
    }

    /** Runs the risk analysis now instead of waiting for the periodic job. */
    fun refreshAnalysis() {
        appScope.launch {
            try {
                analyzer.analyze()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Risk analysis failed", e)
            }
        }
    }

    private companion object {
        const val TAG = "InsightsViewModel"
    }
}

// ── Settings ─────────────────────────────────────────────────────────────────

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settings: SettingsRepository,
    private val maintenance: DataMaintenance,
    private val exporter: DataExporter,
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {

    private class Storage(val bytes: Long, val encrypted: Boolean)

    private val storage = MutableStateFlow(Storage(bytes = 0, encrypted = true))
    private val busy = MutableStateFlow(false)
    private val _messages = MutableSharedFlow<UiMessage>(extraBufferCapacity = 8)

    val state: StateFlow<SettingsUiState> = combine(settings.settings, storage, busy) { prefs, storage, busy ->
        SettingsUiState(
            loading = false,
            theme = prefs.theme,
            notificationsEnabled = prefs.notificationsEnabled,
            uploadAlertThresholdMb = prefs.uploadAlertThresholdMb,
            retentionDays = prefs.retentionDays,
            ipv6Enabled = prefs.capture.ipv6Enabled,
            blockQuic = prefs.capture.blockQuic,
            blockPrivateDnsProbe = prefs.capture.blockPrivateDnsProbe,
            dnsUpstream = prefs.capture.dnsUpstream,
            startOnBoot = prefs.startOnBoot,
            appLockEnabled = prefs.appLockEnabled,
            databaseEncrypted = storage.encrypted,
            storageBytes = storage.bytes,
            versionName = BuildConfig.VERSION_NAME,
            busy = busy,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), SettingsUiState())

    val messages: SharedFlow<UiMessage> = _messages.asSharedFlow()

    init {
        refreshStorage()
    }

    fun setTheme(theme: ThemePreference) = update { settings.setTheme(theme) }
    fun setNotificationsEnabled(enabled: Boolean) = update { settings.setNotificationsEnabled(enabled) }
    fun setUploadAlertThresholdMb(mb: Int) = update { settings.setUploadAlertThresholdMb(mb) }

    fun setRetentionDays(days: Int) {
        appScope.launch {
            settings.setRetentionDays(days)
            try {
                maintenance.applyRetention()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Retention cleanup failed", e)
            }
            refreshStorageNow()
        }
    }

    fun setIpv6Enabled(enabled: Boolean) = update { settings.setIpv6Enabled(enabled) }
    fun setBlockQuic(enabled: Boolean) = update { settings.setBlockQuic(enabled) }
    fun setBlockPrivateDnsProbe(enabled: Boolean) = update { settings.setBlockPrivateDnsProbe(enabled) }
    fun setDnsUpstream(upstream: DnsUpstream) = update { settings.setDnsUpstream(upstream) }
    fun setStartOnBoot(enabled: Boolean) = update { settings.setStartOnBoot(enabled) }
    fun setAppLockEnabled(enabled: Boolean) = update { settings.setAppLockEnabled(enabled) }

    /** Deletes every log, alert and statistic. Rules and settings are kept. */
    fun clearAllData() = runBusy(
        success = { "All logs, alerts and statistics were deleted." },
        failure = "Could not delete the data. Please try again.",
    ) { maintenance.clearAll() }

    /** Writes connections, DNS queries and alerts to [uri] (from ACTION_CREATE_DOCUMENT). */
    fun export(uri: Uri, format: ExportFormat) = runBusy(
        success = { summary ->
            "Exported ${summary.connections} connections, ${summary.dnsQueries} DNS queries and " +
                "${summary.alerts} alerts as ${format.name}."
        },
        failure = "Export failed. Choose another location and try again.",
    ) { exporter.export(uri, format) }

    private fun update(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }

    /** Runs a long operation in the application scope, so leaving the screen does not cut it short. */
    private fun <T> runBusy(success: (T) -> String, failure: String, block: suspend () -> T) {
        if (!busy.compareAndSet(expect = false, update = true)) return
        appScope.launch {
            try {
                val result = block()
                _messages.emit(UiMessage(success(result)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Operation failed", e)
                _messages.emit(UiMessage(failure, isError = true))
            } finally {
                busy.value = false
                refreshStorageNow()
            }
        }
    }

    private fun refreshStorage() {
        viewModelScope.launch { refreshStorageNow() }
    }

    private suspend fun refreshStorageNow() {
        storage.value = Storage(bytes = maintenance.storageBytes(), encrypted = maintenance.isEncrypted())
    }

    private companion object {
        const val TAG = "SettingsViewModel"
    }
}
