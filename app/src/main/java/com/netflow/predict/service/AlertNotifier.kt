package com.netflow.predict.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.netflow.predict.MainActivity
import com.netflow.predict.R
import com.netflow.predict.data.capture.AlertPublisher
import com.netflow.predict.data.capture.NotifiableAlert
import com.netflow.predict.data.repository.SettingsRepository
import com.netflow.predict.ui.state.NavArgs
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Posts privacy-alert notifications: grouped under one summary, hidden on the lock screen,
 * and rate-limited so that only a few per hour make a sound (the rest arrive silently).
 */
@Singleton
class AlertNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
) : AlertPublisher {
    private val lock = Any()
    private val audibleTimes = ArrayDeque<Long>()
    private val recentTitles = ArrayDeque<String>()

    /** Creates the notification channels (idempotent). */
    fun ensureChannels() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_MONITORING,
                context.getString(R.string.channel_monitoring_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.channel_monitoring_description)
                setShowBadge(false)
            }
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ALERTS,
                context.getString(R.string.channel_alerts_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.channel_alerts_description)
                lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
            }
        )
    }

    /** True when NetFlow may post notifications (permission granted and not blocked by the user). */
    fun canPost(): Boolean {
        val permitted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        return permitted && NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    override suspend fun publish(alerts: List<NotifiableAlert>) {
        if (alerts.isEmpty() || !settings.current().notificationsEnabled || !canPost()) return
        ensureChannels()
        val manager = NotificationManagerCompat.from(context)
        val now = System.currentTimeMillis()
        synchronized(lock) {
            for (alert in alerts) {
                while (audibleTimes.isNotEmpty() && now - audibleTimes.first() > HOUR_MS) audibleTimes.removeFirst()
                val audible = audibleTimes.size < MAX_AUDIBLE_PER_HOUR &&
                    (audibleTimes.isEmpty() || now - audibleTimes.last() >= MIN_AUDIBLE_INTERVAL_MS)
                if (audible) audibleTimes.addLast(now)
                recentTitles.addFirst(alert.title)
                while (recentTitles.size > SUMMARY_LINES) recentTitles.removeLast()
                post(manager, ALERT_ID_BASE + (alert.alertId % ALERT_ID_RANGE).toInt(), buildAlert(alert, silent = !audible))
            }
            post(manager, SUMMARY_ID, buildSummary(visibleAlertCount().coerceAtLeast(alerts.size)))
        }
    }

    private fun post(manager: NotificationManagerCompat, id: Int, notification: Notification) {
        try {
            manager.notify(id, notification)
        } catch (_: SecurityException) {
            // Permission revoked between the check and the post.
        }
    }

    private fun buildAlert(alert: NotifiableAlert, silent: Boolean): Notification {
        val destination = alert.connectionId?.let { NavArgs.DESTINATION_CONNECTION_PREFIX + it }
            ?: NavArgs.DESTINATION_INSIGHTS
        val publicVersion = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(context.getString(R.string.notification_alert_public_title))
            .setContentText(context.getString(R.string.notification_alert_public_text))
            .build()
        return NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(alert.title)
            .setContentText(alert.description)
            .setStyle(NotificationCompat.BigTextStyle().bigText(alert.description))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setGroup(GROUP)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setSilent(silent)
            .setAutoCancel(true)
            .setContentIntent(openIntent(destination, requestCode = (alert.alertId % ALERT_ID_RANGE).toInt()))
            .build()
    }

    /** Alert notifications currently shown (the summary excluded). */
    private fun visibleAlertCount(): Int =
        context.getSystemService(NotificationManager::class.java)?.activeNotifications
            ?.count { it.notification.group == GROUP && it.id != SUMMARY_ID } ?: 0

    private fun buildSummary(count: Int): Notification {
        val title = context.resources.getQuantityString(R.plurals.notification_alerts_summary, count, count)
        val style = NotificationCompat.InboxStyle().setBigContentTitle(title)
        recentTitles.forEach(style::addLine)
        return NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(title)
            .setStyle(style)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setGroup(GROUP)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(openIntent(NavArgs.DESTINATION_INSIGHTS, requestCode = SUMMARY_ID))
            .build()
    }

    private fun openIntent(destination: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(NavArgs.EXTRA_DESTINATION, destination)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    companion object {
        const val CHANNEL_MONITORING = "netflow_vpn"
        const val CHANNEL_ALERTS = "privacy_alerts"
        private const val GROUP = "com.netflow.predict.PRIVACY_ALERTS"
        private const val SUMMARY_ID = 2_000
        private const val ALERT_ID_BASE = 10_000
        private const val ALERT_ID_RANGE = 1_000_000L
        private const val SUMMARY_LINES = 5
        private const val MAX_AUDIBLE_PER_HOUR = 4
        private const val MIN_AUDIBLE_INTERVAL_MS = 2 * 60_000L
        private const val HOUR_MS = 60 * 60_000L
    }
}
