package com.netflow.predict.ui.components

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.EnhancedEncryption
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Report
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material.icons.outlined.TrackChanges
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.ui.graphics.vector.ImageVector
import com.netflow.predict.R
import com.netflow.predict.engine.intel.DomainCategory
import com.netflow.predict.ui.state.*

// ═════════════════════════════════════════════════════════════════════════════
//  Labels and icons for the enums in ui/state. One place, so every screen
//  names things the same way.
// ═════════════════════════════════════════════════════════════════════════════

// ── Domain categories ────────────────────────────────────────────────────────

/** Display name of a destination category, e.g. "Advertising". */
@get:StringRes
val DomainCategory.labelRes: Int
    get() = when (this) {
        DomainCategory.ADVERTISING -> R.string.chip_category_advertising
        DomainCategory.ANALYTICS -> R.string.chip_category_analytics
        DomainCategory.AI -> R.string.chip_category_ai
        DomainCategory.PLATFORM -> R.string.chip_category_platform
        DomainCategory.SOCIAL -> R.string.chip_category_social
        DomainCategory.CDN -> R.string.chip_category_cdn
        DomainCategory.CLOUD -> R.string.chip_category_cloud
        DomainCategory.DNS -> R.string.chip_category_dns
        DomainCategory.UNKNOWN -> R.string.chip_category_unknown
    }

// ── Connection flags ─────────────────────────────────────────────────────────

/** Short name of a connection flag, e.g. "Tracker". */
@get:StringRes
val ConnectionFlag.labelRes: Int
    get() = when (this) {
        ConnectionFlag.TRACKER -> R.string.chip_flag_tracker
        ConnectionFlag.AI_SERVICE -> R.string.chip_flag_ai_service
        ConnectionFlag.CLEARTEXT -> R.string.chip_flag_cleartext
        ConnectionFlag.PII -> R.string.chip_flag_pii
        ConnectionFlag.LARGE_UPLOAD -> R.string.chip_flag_large_upload
        ConnectionFlag.BACKGROUND -> R.string.chip_flag_background
        ConnectionFlag.DNS_BYPASS -> R.string.chip_flag_dns_bypass
        ConnectionFlag.ECH -> R.string.chip_flag_ech
        ConnectionFlag.DIRECT_IP -> R.string.chip_flag_direct_ip
        ConnectionFlag.BLOCKED -> R.string.chip_flag_blocked
    }

/** Icon for a connection flag. */
val ConnectionFlag.icon: ImageVector
    get() = when (this) {
        ConnectionFlag.TRACKER -> Icons.Outlined.TrackChanges
        ConnectionFlag.AI_SERVICE -> Icons.Outlined.AutoAwesome
        ConnectionFlag.CLEARTEXT -> Icons.Outlined.LockOpen
        ConnectionFlag.PII -> Icons.Outlined.Badge
        ConnectionFlag.LARGE_UPLOAD -> Icons.Outlined.CloudUpload
        ConnectionFlag.BACKGROUND -> Icons.Outlined.Bedtime
        ConnectionFlag.DNS_BYPASS -> Icons.Outlined.Dns
        ConnectionFlag.ECH -> Icons.Outlined.EnhancedEncryption
        ConnectionFlag.DIRECT_IP -> Icons.Outlined.Tag
        ConnectionFlag.BLOCKED -> Icons.Outlined.Block
    }

/** How much attention a flag deserves on its own; drives its colour and ordering. */
val ConnectionFlag.weight: Severity
    get() = when (this) {
        ConnectionFlag.PII, ConnectionFlag.BLOCKED -> Severity.HIGH
        ConnectionFlag.LARGE_UPLOAD, ConnectionFlag.CLEARTEXT, ConnectionFlag.AI_SERVICE -> Severity.MEDIUM
        ConnectionFlag.TRACKER, ConnectionFlag.BACKGROUND, ConnectionFlag.DNS_BYPASS -> Severity.LOW
        ConnectionFlag.ECH, ConnectionFlag.DIRECT_IP -> Severity.INFO
    }

/** Flags ordered from most to least important, for compact displays. */
fun Set<ConnectionFlag>.byImportance(): List<ConnectionFlag> =
    sortedWith(compareByDescending<ConnectionFlag> { it.weight.ordinal }.thenBy { it.ordinal })

// ── Severity & risk ──────────────────────────────────────────────────────────

/** Display name of a severity, e.g. "Medium". */
@get:StringRes
val Severity.labelRes: Int
    get() = when (this) {
        Severity.INFO -> R.string.chip_severity_info
        Severity.LOW -> R.string.chip_severity_low
        Severity.MEDIUM -> R.string.chip_severity_medium
        Severity.HIGH -> R.string.chip_severity_high
    }

/** Icon of a severity: info for INFO and LOW, warning for MEDIUM, report for HIGH. */
val Severity.icon: ImageVector
    get() = when (this) {
        Severity.INFO, Severity.LOW -> Icons.Outlined.Info
        Severity.MEDIUM -> Icons.Outlined.WarningAmber
        Severity.HIGH -> Icons.Outlined.Report
    }

/** Display name of a risk level, e.g. "High risk". */
@get:StringRes
val RiskLevel.labelRes: Int
    get() = when (this) {
        RiskLevel.UNKNOWN -> R.string.chip_risk_unknown
        RiskLevel.LOW -> R.string.chip_risk_low
        RiskLevel.MEDIUM -> R.string.chip_risk_medium
        RiskLevel.HIGH -> R.string.chip_risk_high
    }

// ── Alerts ───────────────────────────────────────────────────────────────────

/** Icon of an alert type; alerts reuse the icons of the matching connection flags. */
val AlertType.icon: ImageVector
    get() = when (this) {
        AlertType.LARGE_UPLOAD -> Icons.Outlined.CloudUpload
        AlertType.BACKGROUND_UPLOAD -> Icons.Outlined.Bedtime
        AlertType.AI_UPLOAD -> Icons.Outlined.AutoAwesome
        AlertType.PII_LEAK -> Icons.Outlined.Badge
        AlertType.CLEARTEXT_TRAFFIC -> Icons.Outlined.LockOpen
        AlertType.TRACKER_ACTIVITY -> Icons.Outlined.TrackChanges
        AlertType.DNS_BYPASS -> Icons.Outlined.Dns
        AlertType.NEW_DOMAIN_BURST -> Icons.Outlined.Language
        AlertType.DATA_SPIKE -> Icons.AutoMirrored.Outlined.TrendingUp
        AlertType.BLOCKED -> Icons.Outlined.Block
    }

// ── Visibility issues ────────────────────────────────────────────────────────

/** Icon of a visibility issue. */
val VisibilityIssueType.icon: ImageVector
    get() = when (this) {
        VisibilityIssueType.PRIVATE_DNS_STRICT -> Icons.Outlined.Dns
        VisibilityIssueType.NOTIFICATIONS_DISABLED -> Icons.Outlined.NotificationsOff
        VisibilityIssueType.BATTERY_OPTIMIZED -> Icons.Outlined.BatteryAlert
        VisibilityIssueType.VPN_PERMISSION_MISSING -> Icons.Outlined.VpnKey
    }

/** Label of the button that fixes the issue. */
@get:StringRes
val VisibilityIssueType.actionRes: Int
    get() = when (this) {
        VisibilityIssueType.PRIVATE_DNS_STRICT -> R.string.home_issue_action_private_dns
        VisibilityIssueType.NOTIFICATIONS_DISABLED -> R.string.home_issue_action_notifications
        VisibilityIssueType.BATTERY_OPTIMIZED -> R.string.home_issue_action_battery
        VisibilityIssueType.VPN_PERMISSION_MISSING -> R.string.home_issue_action_vpn
    }

// ── Lists, sorting & settings ────────────────────────────────────────────────

/** Chip label of an Activity filter. */
@get:StringRes
val ActivityFilter.labelRes: Int
    get() = when (this) {
        ActivityFilter.ALL -> R.string.activity_filter_all
        ActivityFilter.FLAGGED -> R.string.activity_filter_flagged
        ActivityFilter.TRACKERS -> R.string.activity_filter_trackers
        ActivityFilter.AI -> R.string.activity_filter_ai
        ActivityFilter.CLEARTEXT -> R.string.activity_filter_cleartext
        ActivityFilter.SYSTEM -> R.string.activity_filter_system
        ActivityFilter.BLOCKED -> R.string.activity_filter_blocked
    }

/** Menu label of an Apps sort order. */
@get:StringRes
val AppSort.labelRes: Int
    get() = when (this) {
        AppSort.DATA_SENT -> R.string.apps_sort_data_sent
        AppSort.TOTAL_DATA -> R.string.apps_sort_total_data
        AppSort.CONNECTIONS -> R.string.apps_sort_connections
        AppSort.TRACKERS -> R.string.apps_sort_trackers
        AppSort.RISK -> R.string.apps_sort_risk
        AppSort.RECENT -> R.string.apps_sort_recent
    }

/** Display name of a theme preference. */
@get:StringRes
val ThemePreference.labelRes: Int
    get() = when (this) {
        ThemePreference.SYSTEM -> R.string.settings_theme_system
        ThemePreference.DARK -> R.string.settings_theme_dark
        ThemePreference.LIGHT -> R.string.settings_theme_light
    }

/** Display name of a DNS upstream choice. */
@get:StringRes
val DnsUpstream.labelRes: Int
    get() = when (this) {
        DnsUpstream.NETWORK -> R.string.settings_dns_network
        DnsUpstream.CLOUDFLARE -> R.string.settings_dns_cloudflare
        DnsUpstream.GOOGLE -> R.string.settings_dns_google
        DnsUpstream.QUAD9 -> R.string.settings_dns_quad9
    }

/** One-line description of a DNS upstream choice (its addresses). */
@get:StringRes
val DnsUpstream.descriptionRes: Int
    get() = when (this) {
        DnsUpstream.NETWORK -> R.string.settings_dns_network_desc
        DnsUpstream.CLOUDFLARE -> R.string.settings_dns_cloudflare_desc
        DnsUpstream.GOOGLE -> R.string.settings_dns_google_desc
        DnsUpstream.QUAD9 -> R.string.settings_dns_quad9_desc
    }

// ── Monitoring status ────────────────────────────────────────────────────────

/** Headline of a monitoring status, e.g. "Monitoring is off". */
@get:StringRes
val MonitorStatus.labelRes: Int
    get() = when (this) {
        MonitorStatus.OFF -> R.string.status_off
        MonitorStatus.STARTING -> R.string.status_starting
        MonitorStatus.ON -> R.string.status_on
        MonitorStatus.ERROR -> R.string.status_error
    }

// ── Connection close reasons ─────────────────────────────────────────────────

/** Human label for the engine's machine close reasons; unknown reasons are shown as given. */
@StringRes
fun closeReasonRes(reason: String): Int? = when (reason) {
    "fin" -> R.string.close_reason_fin
    "rst_app" -> R.string.close_reason_rst_app
    "rst_remote" -> R.string.close_reason_rst_remote
    "timeout" -> R.string.close_reason_timeout
    "policy" -> R.string.close_reason_policy
    "connect_failed" -> R.string.close_reason_connect_failed
    else -> null
}
