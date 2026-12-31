package com.netflow.predict.data.device

import android.app.NotificationManager
import android.content.Context
import android.net.VpnService
import android.os.PowerManager
import com.netflow.predict.data.model.PrivateDnsMode
import com.netflow.predict.data.repository.SettingsRepository
import com.netflow.predict.service.AlertNotifier
import com.netflow.predict.ui.state.MonitorStatus
import com.netflow.predict.ui.state.VisibilityIssueType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** Finds device settings that limit what NetFlow can see or keep running. */
@Singleton
class VisibilityChecker @Inject constructor(
    @ApplicationContext private val context: Context,
    private val device: AndroidDeviceContext,
    private val settings: SettingsRepository,
    private val notifier: AlertNotifier,
) {
    suspend fun check(status: MonitorStatus): List<VisibilityIssueType> = withContext(Dispatchers.IO) {
        buildList {
            if (device.refreshNow().privateDns == PrivateDnsMode.STRICT) add(VisibilityIssueType.PRIVATE_DNS_STRICT)
            if (settings.current().notificationsEnabled && !alertsCanNotify()) add(VisibilityIssueType.NOTIFICATIONS_DISABLED)
            val active = status == MonitorStatus.ON || status == MonitorStatus.STARTING
            if (active && !ignoresBatteryOptimizations()) add(VisibilityIssueType.BATTERY_OPTIMIZED)
            // Before the first start, the Start monitoring action already covers consent.
            if (!active && settings.current().monitoringEverStarted && VpnService.prepare(context) != null) {
                add(VisibilityIssueType.VPN_PERMISSION_MISSING)
            }
        }
    }

    private fun alertsCanNotify(): Boolean {
        if (!notifier.canPost()) return false
        val channel = context.getSystemService(NotificationManager::class.java)
            ?.getNotificationChannel(AlertNotifier.CHANNEL_ALERTS)
        return channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun ignoresBatteryOptimizations(): Boolean =
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) ?: true
}
