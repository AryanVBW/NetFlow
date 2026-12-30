package com.netflow.predict.ui.state

import com.netflow.predict.engine.intel.DomainCategory

// ═════════════════════════════════════════════════════════════════════════════
//  UI state contract between ViewModels (ui/viewmodel) and screens (ui/screens).
//  Screens render these immutable models; ViewModels produce them.
//  Keep stable: additive changes only. All byte counts are application payload bytes,
//  all timestamps are epoch milliseconds.
// ═════════════════════════════════════════════════════════════════════════════

/** Navigation argument keys shared by NavHost routes and SavedStateHandle readers. */
object NavArgs {
    /** Long: database id of a connection. */
    const val CONNECTION_ID = "connectionId"

    /** String: Android package name (or a pseudo-package such as "android.uid.1000" for system UIDs). */
    const val PACKAGE_NAME = "packageName"

    /**
     * Intent extra on launches of MainActivity (e.g. from notifications) naming where to open:
     * [DESTINATION_INSIGHTS], [DESTINATION_ACTIVITY], or "connection:<id>".
     */
    const val EXTRA_DESTINATION = "com.netflow.predict.extra.DESTINATION"
    const val DESTINATION_INSIGHTS = "insights"
    const val DESTINATION_ACTIVITY = "activity"
    const val DESTINATION_CONNECTION_PREFIX = "connection:"
}

// ── Common ───────────────────────────────────────────────────────────────────

data class AppRef(
    val uid: Int,
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
)

enum class Severity { INFO, LOW, MEDIUM, HIGH }

enum class RiskLevel { UNKNOWN, LOW, MEDIUM, HIGH }

enum class MonitorStatus { OFF, STARTING, ON, ERROR }

enum class ThemePreference { SYSTEM, DARK, LIGHT }

/** Why a connection deserves attention. A connection can carry several flags. */
enum class ConnectionFlag {
    /** Destination is an advertising or analytics tracker. */
    TRACKER,
    /** Destination is a generative-AI / LLM service. */
    AI_SERVICE,
    /** Unencrypted (HTTP, or DNS sent to a hardcoded server). */
    CLEARTEXT,
    /** Personal data was seen in cleartext. */
    PII,
    /** Part of an upload burst above the user's alert threshold. */
    LARGE_UPLOAD,
    /** Started while the screen was off. */
    BACKGROUND,
    /** The app resolves names with its own DoH/DoT resolver instead of the system's. */
    DNS_BYPASS,
    /** TLS Encrypted Client Hello hides the real server name. */
    ECH,
    /** No DNS lookup preceded the connection (hardcoded IP). */
    DIRECT_IP,
    /** NetFlow blocked the connection. */
    BLOCKED,
}

data class UsageBucket(val start: Long, val bytesSent: Long, val bytesReceived: Long)

data class ThroughputPoint(val timestamp: Long, val upBps: Long, val downBps: Long)

data class AppUsage(
    val app: AppRef,
    val bytesSent: Long,
    val bytesReceived: Long,
    val connections: Int,
)

data class DomainUsage(
    val domain: String,
    val category: DomainCategory,
    val organization: String?,
    val bytesSent: Long,
    val bytesReceived: Long,
    val connections: Int,
    val apps: Int,
    val lastSeen: Long,
)

data class RiskSummary(
    val level: RiskLevel,
    /** 0 (no concerns) … 100 (severe). */
    val score: Int,
    val headline: String,
    val updatedAt: Long,
)

// ── Connections & DNS ────────────────────────────────────────────────────────

data class ConnectionItem(
    val id: Long,
    val app: AppRef?,
    /** Best known destination name, or null if only the IP is known. */
    val host: String?,
    val dstIp: String,
    val dstPort: Int,
    /** "TCP" or "UDP". */
    val transport: String,
    /** Human label: "TLS 1.3", "QUIC", "HTTP", "DNS", "DoT", "TCP", "UDP". */
    val protocolLabel: String,
    val category: DomainCategory,
    val organization: String?,
    val startTime: Long,
    val endTime: Long?,
    val bytesSent: Long,
    val bytesReceived: Long,
    val flags: Set<ConnectionFlag>,
    val isActive: Boolean,
)

data class DnsItem(
    val id: Long,
    val app: AppRef?,
    val domain: String,
    val queryType: String,
    val responseCode: String?,
    val answers: List<String>,
    val timestamp: Long,
    val latencyMs: Long?,
    val blocked: Boolean,
    val category: DomainCategory,
)

data class PiiItem(
    /** Human label, e.g. "Email address". */
    val type: String,
    val location: String,
    val sample: String,
)

data class HttpRequestItem(
    val timestamp: Long,
    val method: String,
    val host: String?,
    val path: String,
    val userAgent: String?,
    val contentType: String?,
    val contentLength: Long?,
    val findings: List<PiiItem>,
)

data class FlagExplanation(
    val flag: ConnectionFlag,
    val title: String,
    val body: String,
    val severity: Severity,
)

// ── Alerts ───────────────────────────────────────────────────────────────────

enum class AlertType {
    LARGE_UPLOAD,
    BACKGROUND_UPLOAD,
    AI_UPLOAD,
    PII_LEAK,
    CLEARTEXT_TRAFFIC,
    TRACKER_ACTIVITY,
    DNS_BYPASS,
    NEW_DOMAIN_BURST,
    DATA_SPIKE,
    BLOCKED,
}

data class AlertItem(
    val id: Long,
    val type: AlertType,
    val severity: Severity,
    val title: String,
    val description: String,
    val app: AppRef?,
    val domain: String?,
    val connectionId: Long?,
    val timestamp: Long,
    val isRead: Boolean,
)

// ── Screen states ────────────────────────────────────────────────────────────

data class MainUiState(
    /** False until persisted preferences are loaded; show nothing (or the splash) meanwhile. */
    val ready: Boolean = false,
    val theme: ThemePreference = ThemePreference.DARK,
    val onboardingComplete: Boolean = false,
    val appLockEnabled: Boolean = false,
)

data class DailyTotals(
    val bytesSent: Long = 0,
    val bytesReceived: Long = 0,
    val connections: Int = 0,
    val domains: Int = 0,
    val apps: Int = 0,
    val trackerConnections: Int = 0,
    val aiConnections: Int = 0,
    val cleartextConnections: Int = 0,
    val blockedConnections: Int = 0,
    val dnsQueries: Int = 0,
)

enum class VisibilityIssueType {
    /** Private DNS uses a fixed hostname: DNS queries are encrypted, names come from SNI only. */
    PRIVATE_DNS_STRICT,
    NOTIFICATIONS_DISABLED,
    /** Battery optimisation may stop monitoring in the background. */
    BATTERY_OPTIMIZED,
    /** Another VPN app is active, or NetFlow's VPN permission was revoked. */
    VPN_PERMISSION_MISSING,
}

data class VisibilityIssue(
    val type: VisibilityIssueType,
    val title: String,
    val body: String,
)

data class HomeUiState(
    val loading: Boolean = true,
    val status: MonitorStatus = MonitorStatus.OFF,
    val uptimeSeconds: Long = 0,
    val rateUpBps: Long = 0,
    val rateDownBps: Long = 0,
    val activeConnections: Int = 0,
    /** Last ~60 one-second samples, oldest first. */
    val throughput: List<ThroughputPoint> = emptyList(),
    val today: DailyTotals = DailyTotals(),
    /** 24 hourly buckets for the last 24 hours, oldest first. */
    val hourly: List<UsageBucket> = emptyList(),
    /** Apps that sent the most data today (upload = data leaving the device). */
    val topUploaders: List<AppUsage> = emptyList(),
    val topDomains: List<DomainUsage> = emptyList(),
    val recentAlerts: List<AlertItem> = emptyList(),
    val unreadAlerts: Int = 0,
    val risk: RiskSummary? = null,
    val visibilityIssues: List<VisibilityIssue> = emptyList(),
)

enum class ActivityFilter { ALL, FLAGGED, TRACKERS, AI, CLEARTEXT, SYSTEM, BLOCKED }

data class ActivityUiState(
    val filter: ActivityFilter = ActivityFilter.ALL,
    val query: String = "",
    /** When set, only this app's connections and DNS queries are listed. */
    val appFilter: AppRef? = null,
    val isMonitoring: Boolean = false,
    val activeConnections: Int = 0,
)

data class ConnectionDetailUiState(
    val loading: Boolean = true,
    val notFound: Boolean = false,
    val connection: ConnectionItem? = null,
    val sni: String? = null,
    val dnsName: String? = null,
    val httpHost: String? = null,
    val alpn: List<String> = emptyList(),
    val tlsVersion: String? = null,
    val ipVersion: Int = 4,
    val srcPort: Int = 0,
    val packetsSent: Long = 0,
    val packetsReceived: Long = 0,
    /** "Wi-Fi", "Mobile data", … */
    val networkLabel: String? = null,
    val screenOnAtStart: Boolean = true,
    val closeReason: String? = null,
    /** e.g. "Firebase Analytics · Google". */
    val serviceDescription: String? = null,
    val httpRequests: List<HttpRequestItem> = emptyList(),
    val explanations: List<FlagExplanation> = emptyList(),
    val domainBlocked: Boolean = false,
    val domainTrusted: Boolean = false,
)

enum class AppSort { DATA_SENT, TOTAL_DATA, CONNECTIONS, TRACKERS, RISK, RECENT }

data class AppListItem(
    val app: AppRef,
    val bytesSent: Long,
    val bytesReceived: Long,
    val connections: Int,
    val domains: Int,
    val trackerDomains: Int,
    val aiDomains: Int,
    val lastActive: Long,
    val risk: RiskLevel,
    val blocked: Boolean,
)

data class AppsUiState(
    val loading: Boolean = true,
    val items: List<AppListItem> = emptyList(),
    val sort: AppSort = AppSort.DATA_SENT,
    val query: String = "",
    val showSystem: Boolean = true,
    /** 1 = today, 7 = last 7 days, 30 = last 30 days. */
    val periodDays: Int = 1,
)

data class AppRulesState(
    /** Block all network access for this app. */
    val blockAll: Boolean = false,
    /** Block ad and analytics trackers for this app. */
    val blockTrackers: Boolean = false,
    /** Block network access while the screen is off. */
    val blockWhenScreenOff: Boolean = false,
    /** Ignore blockTrackers / blockWhenScreenOff while on Wi-Fi. */
    val allowOnWifi: Boolean = false,
)

data class AppRisk(
    val app: AppRef,
    val level: RiskLevel,
    val score: Int,
    val reasons: List<String>,
)

data class AppDetailUiState(
    val loading: Boolean = true,
    val notFound: Boolean = false,
    val item: AppListItem? = null,
    val firstSeen: Long? = null,
    /** Last 7 days, oldest first. */
    val daily: List<UsageBucket> = emptyList(),
    val domains: List<DomainUsage> = emptyList(),
    val recent: List<ConnectionItem> = emptyList(),
    val alerts: List<AlertItem> = emptyList(),
    val rules: AppRulesState = AppRulesState(),
    val risk: AppRisk? = null,
)

data class PrivacyReport(
    val periodDays: Int = 7,
    val trackers: List<DomainUsage> = emptyList(),
    val aiServices: List<DomainUsage> = emptyList(),
    val cleartextHosts: List<DomainUsage> = emptyList(),
    val topUploaders: List<AppUsage> = emptyList(),
    val piiFindings: Int = 0,
    val blockedConnections: Int = 0,
)

data class InsightsUiState(
    val loading: Boolean = true,
    val risk: RiskSummary? = null,
    val alerts: List<AlertItem> = emptyList(),
    val appsAtRisk: List<AppRisk> = emptyList(),
    val report: PrivacyReport = PrivacyReport(),
    val analysisRunning: Boolean = false,
)

enum class DnsUpstream { NETWORK, CLOUDFLARE, GOOGLE, QUAD9 }

enum class ExportFormat { CSV, JSON }

data class SettingsUiState(
    val loading: Boolean = true,
    val theme: ThemePreference = ThemePreference.DARK,
    val notificationsEnabled: Boolean = true,
    /** Alert when one app uploads more than this many MB within 5 minutes. */
    val uploadAlertThresholdMb: Int = 5,
    val retentionDays: Int = 30,
    val ipv6Enabled: Boolean = true,
    val blockQuic: Boolean = false,
    val blockPrivateDnsProbe: Boolean = true,
    val dnsUpstream: DnsUpstream = DnsUpstream.NETWORK,
    val startOnBoot: Boolean = false,
    val appLockEnabled: Boolean = false,
    val databaseEncrypted: Boolean = true,
    val storageBytes: Long = 0,
    val versionName: String = "",
    val busy: Boolean = false,
)

/** One-shot message for a snackbar. */
data class UiMessage(val text: String, val isError: Boolean = false)
