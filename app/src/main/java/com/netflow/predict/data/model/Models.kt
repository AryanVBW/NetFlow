package com.netflow.predict.data.model

import com.netflow.predict.ui.state.DnsUpstream
import com.netflow.predict.ui.state.ThemePreference

// ═════════════════════════════════════════════════════════════════════════════
//  Data-layer models shared by repositories, the VPN service and workers.
// ═════════════════════════════════════════════════════════════════════════════

// ── Legacy enums (still referenced by pre-v2 UI components) ─────────────────

/** Theme choice used by the legacy theme entry point. Prefer [ThemePreference] in new code. */
enum class ThemeMode { SYSTEM, DARK, LIGHT }

/** Risk level used by legacy UI components. Prefer `ui.state.RiskLevel` in new code. */
enum class RiskLevel { LOW, MEDIUM, HIGH, UNKNOWN }

// ── Settings ─────────────────────────────────────────────────────────────────

/** Every persisted user preference. Stored in DataStore; contains no personal data. */
data class UserSettings(
    val theme: ThemePreference = ThemePreference.DARK,
    val onboardingComplete: Boolean = false,
    val appLockEnabled: Boolean = false,
    val notificationsEnabled: Boolean = true,
    val uploadAlertThresholdMb: Int = DEFAULT_UPLOAD_THRESHOLD_MB,
    val retentionDays: Int = DEFAULT_RETENTION_DAYS,
    val capture: CaptureSettings = CaptureSettings(),
    val startOnBoot: Boolean = false,
    /** Monitoring has run at least once, so missing VPN consent means it was revoked or taken over. */
    val monitoringEverStarted: Boolean = false,
) {
    companion object {
        const val DEFAULT_UPLOAD_THRESHOLD_MB = 5
        const val DEFAULT_RETENTION_DAYS = 30
        const val MIN_RETENTION_DAYS = 1
        const val MAX_RETENTION_DAYS = 365
        const val MIN_UPLOAD_THRESHOLD_MB = 1
        const val MAX_UPLOAD_THRESHOLD_MB = 1_024
    }
}

/** Options that change how the capture engine runs. Changing them restarts a running engine. */
data class CaptureSettings(
    val ipv6Enabled: Boolean = true,
    val blockQuic: Boolean = false,
    val blockPrivateDnsProbe: Boolean = true,
    val dnsUpstream: DnsUpstream = DnsUpstream.NETWORK,
)

// ── Device / network state ───────────────────────────────────────────────────

/** Android "Private DNS" mode of the current default network. */
enum class PrivateDnsMode {
    OFF,
    /** "Automatic": DNS-over-TLS when the network's resolver supports it, plain DNS otherwise. */
    OPPORTUNISTIC,
    /** A fixed DNS-over-TLS hostname: queries are always encrypted and never fall back. */
    STRICT,
}
