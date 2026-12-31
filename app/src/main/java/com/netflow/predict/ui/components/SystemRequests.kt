package com.netflow.predict.ui.components

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

// ═════════════════════════════════════════════════════════════════════════════
//  System requests: VPN consent, notification permission and system settings.
// ═════════════════════════════════════════════════════════════════════════════

// ── VPN consent ──────────────────────────────────────────────────────────────

/**
 * Returns a function that asks Android for VPN consent when needed and calls [onGranted]
 * once NetFlow may run its local VPN (immediately when consent already exists).
 * [onDenied] runs when the user declines or the system cannot show the dialog.
 */
@Composable
fun rememberVpnConsentRequest(
    onGranted: () -> Unit,
    onDenied: () -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val currentOnGranted by rememberUpdatedState(onGranted)
    val currentOnDenied by rememberUpdatedState(onDenied)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) currentOnGranted() else currentOnDenied()
    }
    return remember(context, launcher) {
        request@{
            val consent = try {
                VpnService.prepare(context)
            } catch (_: RuntimeException) {
                currentOnDenied()
                return@request
            }
            if (consent == null) {
                currentOnGranted()
            } else {
                try {
                    launcher.launch(consent)
                } catch (_: ActivityNotFoundException) {
                    currentOnDenied()
                }
            }
        }
    }
}

// ── Notifications ────────────────────────────────────────────────────────────

/** True when NetFlow may post notifications (always true before Android 13). */
fun hasNotificationPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

/**
 * Returns a function that requests POST_NOTIFICATIONS on Android 13+ when it is missing and
 * then calls [onDone] with whether notifications are allowed. Earlier versions call it at once.
 */
@Composable
fun rememberNotificationPermissionRequest(onDone: (granted: Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    val currentOnDone by rememberUpdatedState(onDone)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        currentOnDone(granted)
    }
    return remember(context, launcher) {
        {
            // Only Android 13+ can lack the permission, so the request never runs earlier.
            if (hasNotificationPermission(context)) {
                currentOnDone(true)
            } else {
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

// ── System settings ──────────────────────────────────────────────────────────

/** Opens the first of [intents] that resolves. Returns false when none could be started. */
fun Context.startFirstAvailable(vararg intents: Intent): Boolean {
    for (intent in intents) {
        try {
            if (this !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            return true
        } catch (_: ActivityNotFoundException) {
            continue
        } catch (_: SecurityException) {
            continue
        }
    }
    return false
}

/** Network & internet settings, where Private DNS lives. */
fun Context.openNetworkSettings(): Boolean = startFirstAvailable(
    Intent(Settings.ACTION_WIRELESS_SETTINGS),
    Intent(Settings.ACTION_SETTINGS),
)

/** NetFlow's notification settings. */
fun Context.openNotificationSettings(): Boolean = startFirstAvailable(
    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
    appDetailsIntent(),
)

/** NetFlow's app-info page (battery usage lives there), else the battery-optimisation list. */
fun Context.openBatterySettings(): Boolean = startFirstAvailable(
    appDetailsIntent(),
    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
)

private fun Context.appDetailsIntent(): Intent =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
