package com.netflow.predict.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.paging.PagingData
import com.netflow.predict.ui.state.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import javax.inject.Inject

// ═════════════════════════════════════════════════════════════════════════════
//  ViewModel contract. Public members (state flows + functions) are what screens
//  use; constructors and internals belong to the data layer.
//  STUB: replaced by the data-layer implementation with the same public API.
// ═════════════════════════════════════════════════════════════════════════════

@HiltViewModel
class MainViewModel @Inject constructor() : ViewModel() {
    val state: StateFlow<MainUiState> = MutableStateFlow(MainUiState(ready = true))

    fun completeOnboarding() = Unit
}

@HiltViewModel
class HomeViewModel @Inject constructor() : ViewModel() {
    val state: StateFlow<HomeUiState> = MutableStateFlow(HomeUiState(loading = false))

    /** Call only after VpnService.prepare() returned null or the consent activity returned RESULT_OK. */
    fun startMonitoring() = Unit

    fun stopMonitoring() = Unit

    /** Re-evaluates visibility issues (e.g. after returning from system settings). */
    fun refreshVisibility() = Unit
}

@HiltViewModel
class ActivityViewModel @Inject constructor() : ViewModel() {
    val state: StateFlow<ActivityUiState> = MutableStateFlow(ActivityUiState())

    /** Newest first; honours filter, query and app filter. */
    val connections: Flow<PagingData<ConnectionItem>> = emptyFlow()

    /** Newest first; honours query and app filter. */
    val dnsQueries: Flow<PagingData<DnsItem>> = emptyFlow()

    fun setFilter(filter: ActivityFilter) = Unit

    fun setQuery(query: String) = Unit

    /** null clears the app filter. */
    fun setAppFilter(packageName: String?) = Unit
}

/** Reads [NavArgs.CONNECTION_ID] (Long) from [savedStateHandle]. */
@HiltViewModel
class ConnectionDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    val state: StateFlow<ConnectionDetailUiState> = MutableStateFlow(ConnectionDetailUiState(loading = false, notFound = true))

    fun setDomainBlocked(blocked: Boolean) = Unit

    fun setDomainTrusted(trusted: Boolean) = Unit
}

@HiltViewModel
class AppsViewModel @Inject constructor() : ViewModel() {
    val state: StateFlow<AppsUiState> = MutableStateFlow(AppsUiState(loading = false))

    fun setSort(sort: AppSort) = Unit

    fun setQuery(query: String) = Unit

    fun setShowSystem(show: Boolean) = Unit

    /** 1, 7 or 30. */
    fun setPeriod(days: Int) = Unit
}

/** Reads [NavArgs.PACKAGE_NAME] (String) from [savedStateHandle]. */
@HiltViewModel
class AppDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    val state: StateFlow<AppDetailUiState> = MutableStateFlow(AppDetailUiState(loading = false, notFound = true))

    fun updateRules(rules: AppRulesState) = Unit
}

@HiltViewModel
class InsightsViewModel @Inject constructor() : ViewModel() {
    val state: StateFlow<InsightsUiState> = MutableStateFlow(InsightsUiState(loading = false))

    fun markRead(alertId: Long) = Unit

    fun markAllRead() = Unit

    /** Removes the alert from the list. */
    fun dismiss(alertId: Long) = Unit

    /** Runs the risk analysis now instead of waiting for the periodic job. */
    fun refreshAnalysis() = Unit
}

@HiltViewModel
class SettingsViewModel @Inject constructor() : ViewModel() {
    val state: StateFlow<SettingsUiState> = MutableStateFlow(SettingsUiState(loading = false))

    val messages: SharedFlow<UiMessage> = MutableSharedFlow()

    fun setTheme(theme: ThemePreference) = Unit
    fun setNotificationsEnabled(enabled: Boolean) = Unit
    fun setUploadAlertThresholdMb(mb: Int) = Unit
    fun setRetentionDays(days: Int) = Unit
    fun setIpv6Enabled(enabled: Boolean) = Unit
    fun setBlockQuic(enabled: Boolean) = Unit
    fun setBlockPrivateDnsProbe(enabled: Boolean) = Unit
    fun setDnsUpstream(upstream: DnsUpstream) = Unit
    fun setStartOnBoot(enabled: Boolean) = Unit
    fun setAppLockEnabled(enabled: Boolean) = Unit

    /** Deletes every log, alert and statistic. Rules and settings are kept. */
    fun clearAllData() = Unit

    /** Writes connections, DNS queries and alerts to [uri] (from ACTION_CREATE_DOCUMENT). */
    fun export(uri: Uri, format: ExportFormat) = Unit
}
