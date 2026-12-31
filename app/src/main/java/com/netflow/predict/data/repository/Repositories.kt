package com.netflow.predict.data.repository

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.netflow.predict.data.local.Converters.Companion.enumOrDefault
import com.netflow.predict.data.model.CaptureSettings
import com.netflow.predict.data.model.UserSettings
import com.netflow.predict.ui.state.DnsUpstream
import com.netflow.predict.ui.state.ThemePreference
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.*
import javax.inject.Inject
import javax.inject.Singleton

// ── DataStore ────────────────────────────────────────────────────────────────

/** Preferences file shared by [SettingsRepository] and the boot receiver. Holds no personal data. */
internal val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "netflow_settings",
    produceMigrations = { listOf(LegacyPreferenceCleanup) },
)

/** Preference keys. */
internal object SettingsKeys {
    val THEME = stringPreferencesKey("theme_mode")
    val ONBOARDING_COMPLETE = booleanPreferencesKey("onboarding_complete")
    val APP_LOCK = booleanPreferencesKey("app_lock_enabled")
    val NOTIFICATIONS = booleanPreferencesKey("notifications_enabled")
    val UPLOAD_THRESHOLD_MB = intPreferencesKey("upload_alert_threshold_mb")
    val RETENTION_DAYS = intPreferencesKey("retention_days")
    val IPV6 = booleanPreferencesKey("ipv6_enabled")
    val BLOCK_QUIC = booleanPreferencesKey("block_quic")
    val BLOCK_PRIVATE_DNS_PROBE = booleanPreferencesKey("block_private_dns_probe")
    val DNS_UPSTREAM = stringPreferencesKey("dns_upstream")
    val START_ON_BOOT = booleanPreferencesKey("auto_start_vpn")
    val MONITORING_EVER_STARTED = booleanPreferencesKey("monitoring_ever_started")
}

/** Removes NetFlow 1.x preferences (including the old settings PIN hash) that no longer have a meaning. */
private object LegacyPreferenceCleanup : DataMigration<Preferences> {
    private val legacyNames = setOf(
        "language", "dns_only_mode", "ai_enabled", "developer_mode",
        "vpn_permission_granted", "settings_pin_hash", "first_run",
    )

    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        currentData.asMap().keys.any { it.name in legacyNames }

    override suspend fun migrate(currentData: Preferences): Preferences {
        val prefs = currentData.toMutablePreferences()
        currentData.asMap().keys.filter { it.name in legacyNames }.forEach { prefs.remove(it) }
        return prefs.toPreferences()
    }

    override suspend fun cleanUp() = Unit
}

// ── Settings ─────────────────────────────────────────────────────────────────

/** Persisted user preferences. Setters clamp values to their valid ranges. */
@Singleton
class SettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    val settings: Flow<UserSettings> = context.dataStore.data
        .map(::toSettings)
        .distinctUntilChanged()

    val capture: Flow<CaptureSettings> = settings.map { it.capture }.distinctUntilChanged()

    suspend fun current(): UserSettings = settings.first()

    suspend fun setTheme(theme: ThemePreference) = edit { it[SettingsKeys.THEME] = theme.name }

    suspend fun setOnboardingComplete(complete: Boolean) = edit { it[SettingsKeys.ONBOARDING_COMPLETE] = complete }

    suspend fun setAppLockEnabled(enabled: Boolean) = edit { it[SettingsKeys.APP_LOCK] = enabled }

    suspend fun setNotificationsEnabled(enabled: Boolean) = edit { it[SettingsKeys.NOTIFICATIONS] = enabled }

    suspend fun setUploadAlertThresholdMb(mb: Int) = edit {
        it[SettingsKeys.UPLOAD_THRESHOLD_MB] =
            mb.coerceIn(UserSettings.MIN_UPLOAD_THRESHOLD_MB, UserSettings.MAX_UPLOAD_THRESHOLD_MB)
    }

    suspend fun setRetentionDays(days: Int) = edit {
        it[SettingsKeys.RETENTION_DAYS] = days.coerceIn(UserSettings.MIN_RETENTION_DAYS, UserSettings.MAX_RETENTION_DAYS)
    }

    suspend fun setIpv6Enabled(enabled: Boolean) = edit { it[SettingsKeys.IPV6] = enabled }

    suspend fun setBlockQuic(enabled: Boolean) = edit { it[SettingsKeys.BLOCK_QUIC] = enabled }

    suspend fun setBlockPrivateDnsProbe(enabled: Boolean) = edit { it[SettingsKeys.BLOCK_PRIVATE_DNS_PROBE] = enabled }

    suspend fun setDnsUpstream(upstream: DnsUpstream) = edit { it[SettingsKeys.DNS_UPSTREAM] = upstream.name }

    suspend fun setStartOnBoot(enabled: Boolean) = edit { it[SettingsKeys.START_ON_BOOT] = enabled }

    suspend fun markMonitoringStarted() = edit { it[SettingsKeys.MONITORING_EVER_STARTED] = true }

    private suspend fun edit(block: (MutablePreferences) -> Unit) {
        context.dataStore.edit(block)
    }

    companion object {
        /** Maps raw preferences to [UserSettings], falling back to defaults for missing or invalid values. */
        internal fun toSettings(prefs: Preferences): UserSettings {
            val defaults = UserSettings()
            val captureDefaults = CaptureSettings()
            return UserSettings(
                theme = enumOrDefault(prefs[SettingsKeys.THEME], defaults.theme),
                onboardingComplete = prefs[SettingsKeys.ONBOARDING_COMPLETE] ?: defaults.onboardingComplete,
                appLockEnabled = prefs[SettingsKeys.APP_LOCK] ?: defaults.appLockEnabled,
                notificationsEnabled = prefs[SettingsKeys.NOTIFICATIONS] ?: defaults.notificationsEnabled,
                uploadAlertThresholdMb = (prefs[SettingsKeys.UPLOAD_THRESHOLD_MB] ?: defaults.uploadAlertThresholdMb)
                    .coerceIn(UserSettings.MIN_UPLOAD_THRESHOLD_MB, UserSettings.MAX_UPLOAD_THRESHOLD_MB),
                retentionDays = (prefs[SettingsKeys.RETENTION_DAYS] ?: defaults.retentionDays)
                    .coerceIn(UserSettings.MIN_RETENTION_DAYS, UserSettings.MAX_RETENTION_DAYS),
                capture = CaptureSettings(
                    ipv6Enabled = prefs[SettingsKeys.IPV6] ?: captureDefaults.ipv6Enabled,
                    blockQuic = prefs[SettingsKeys.BLOCK_QUIC] ?: captureDefaults.blockQuic,
                    blockPrivateDnsProbe = prefs[SettingsKeys.BLOCK_PRIVATE_DNS_PROBE]
                        ?: captureDefaults.blockPrivateDnsProbe,
                    dnsUpstream = enumOrDefault(prefs[SettingsKeys.DNS_UPSTREAM], captureDefaults.dnsUpstream),
                ),
                startOnBoot = prefs[SettingsKeys.START_ON_BOOT] ?: defaults.startOnBoot,
                monitoringEverStarted = prefs[SettingsKeys.MONITORING_EVER_STARTED] ?: defaults.monitoringEverStarted,
            )
        }
    }
}
