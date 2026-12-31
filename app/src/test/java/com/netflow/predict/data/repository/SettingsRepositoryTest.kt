package com.netflow.predict.data.repository

import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.netflow.predict.data.model.UserSettings
import com.netflow.predict.ui.state.DnsUpstream
import com.netflow.predict.ui.state.ThemePreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsRepositoryTest {

    @Test
    fun `missing preferences map to defaults`() {
        val settings = SettingsRepository.toSettings(mutablePreferencesOf())
        assertEquals(UserSettings(), settings)
        assertEquals(ThemePreference.DARK, settings.theme)
        assertTrue(settings.capture.ipv6Enabled)
        assertFalse(settings.capture.blockQuic)
        assertTrue(settings.capture.blockPrivateDnsProbe)
        assertEquals(DnsUpstream.NETWORK, settings.capture.dnsUpstream)
        assertEquals(5, settings.uploadAlertThresholdMb)
        assertEquals(30, settings.retentionDays)
    }

    @Test
    fun `stored values are read back`() {
        val prefs = mutablePreferencesOf(
            SettingsKeys.THEME to "LIGHT",
            SettingsKeys.ONBOARDING_COMPLETE to true,
            SettingsKeys.APP_LOCK to true,
            SettingsKeys.NOTIFICATIONS to false,
            SettingsKeys.UPLOAD_THRESHOLD_MB to 25,
            SettingsKeys.RETENTION_DAYS to 7,
            SettingsKeys.IPV6 to false,
            SettingsKeys.BLOCK_QUIC to true,
            SettingsKeys.BLOCK_PRIVATE_DNS_PROBE to false,
            SettingsKeys.DNS_UPSTREAM to "QUAD9",
            SettingsKeys.START_ON_BOOT to true,
        )
        val settings = SettingsRepository.toSettings(prefs)
        assertEquals(ThemePreference.LIGHT, settings.theme)
        assertTrue(settings.onboardingComplete)
        assertTrue(settings.appLockEnabled)
        assertFalse(settings.notificationsEnabled)
        assertEquals(25, settings.uploadAlertThresholdMb)
        assertEquals(7, settings.retentionDays)
        assertFalse(settings.capture.ipv6Enabled)
        assertTrue(settings.capture.blockQuic)
        assertFalse(settings.capture.blockPrivateDnsProbe)
        assertEquals(DnsUpstream.QUAD9, settings.capture.dnsUpstream)
        assertTrue(settings.startOnBoot)
    }

    @Test
    fun `invalid values fall back to safe defaults`() {
        val prefs = mutablePreferencesOf(
            SettingsKeys.THEME to "NEON",
            SettingsKeys.DNS_UPSTREAM to "",
            SettingsKeys.UPLOAD_THRESHOLD_MB to 0,
            SettingsKeys.RETENTION_DAYS to 10_000,
            stringPreferencesKey("settings_pin_hash") to "legacy",
        )
        val settings = SettingsRepository.toSettings(prefs)
        assertEquals(ThemePreference.DARK, settings.theme)
        assertEquals(DnsUpstream.NETWORK, settings.capture.dnsUpstream)
        assertEquals(UserSettings.MIN_UPLOAD_THRESHOLD_MB, settings.uploadAlertThresholdMb)
        assertEquals(UserSettings.MAX_RETENTION_DAYS, settings.retentionDays)
    }
}
