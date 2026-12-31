package com.netflow.predict.data.capture

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.netflow.predict.engine.ConnectionOwnerResolver
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/** Who owns a UID, as shown to the user. */
data class AppIdentity(
    val uid: Int,
    /** Real package name, or a pseudo-package (`android.uid.<uid>`, [UNKNOWN_PACKAGE]). */
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
)

/** Resolves UIDs to apps. May block on PackageManager: call from a background thread. */
interface AppIdentityResolver {
    fun resolve(uid: Int): AppIdentity
}

const val UNKNOWN_PACKAGE = "android.uid.unknown"
const val PSEUDO_PACKAGE_PREFIX = "android.uid."

/** First UID of regular apps (Process.FIRST_APPLICATION_UID). */
private const val FIRST_APPLICATION_UID = 10_000

/** UIDs per Android user (UserHandle.PER_USER_RANGE). */
private const val PER_USER_RANGE = 100_000

/** App id part of a UID, i.e. the UID without the user offset. */
fun appIdOf(uid: Int): Int = if (uid < 0) uid else uid % PER_USER_RANGE

/** True for Android system UIDs (root, system server, netd, shell, …), which are not regular apps. */
fun isSystemUid(uid: Int): Boolean = uid >= 0 && appIdOf(uid) < FIRST_APPLICATION_UID

/**
 * UID → app catalog backed by PackageManager, with well-known Android system UIDs mapped to
 * readable pseudo-apps. Results are cached; package installs, updates and removals invalidate
 * the affected UID and bump [version].
 */
@Singleton
class AppCatalog @Inject constructor(
    @ApplicationContext private val context: Context,
) : AppIdentityResolver {

    private val packageManager: PackageManager = context.packageManager
    private val cache = ConcurrentHashMap<Int, AppIdentity>()
    private val receiverRegistered = AtomicBoolean(false)
    private val _version = MutableStateFlow(0)

    /** Incremented whenever installed packages change. */
    val version: StateFlow<Int> = _version.asStateFlow()

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val uid = intent.getIntExtra(Intent.EXTRA_UID, -1)
            if (uid >= 0) cache.remove(uid) else cache.clear()
            _version.update { it + 1 }
        }
    }

    override fun resolve(uid: Int): AppIdentity {
        ensureReceiver()
        if (uid == ConnectionOwnerResolver.UID_UNKNOWN) return UNKNOWN
        return cache[uid] ?: load(uid).also { cache[uid] = it }
    }

    /** Current UID of an installed package, or null when it is not installed. Pseudo-packages map to their UID. */
    fun installedUid(packageName: String): Int? {
        if (packageName.startsWith(PSEUDO_PACKAGE_PREFIX)) {
            return packageName.removePrefix(PSEUDO_PACKAGE_PREFIX).toIntOrNull()
        }
        return applicationInfo(packageName)?.uid
    }

    private fun ensureReceiver() {
        if (!receiverRegistered.compareAndSet(false, true)) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(context, packageReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun load(uid: Int): AppIdentity {
        wellKnownLabel(appIdOf(uid))?.let { label ->
            return AppIdentity(uid = uid, packageName = PSEUDO_PACKAGE_PREFIX + uid, label = label, isSystem = true)
        }
        val packages = try {
            packageManager.getPackagesForUid(uid)?.filterNotNull()?.sorted().orEmpty()
        } catch (e: SecurityException) {
            Log.d(TAG, "getPackagesForUid failed", e)
            emptyList()
        }
        if (packages.isEmpty()) {
            val system = isSystemUid(uid)
            return AppIdentity(
                uid = uid,
                packageName = PSEUDO_PACKAGE_PREFIX + uid,
                label = if (system) "Android system (UID $uid)" else "Unknown app (UID $uid)",
                isSystem = system,
            )
        }
        val chosen = representative(packages)
        val info = applicationInfo(chosen)
        val label = info?.let { appInfo ->
            try {
                packageManager.getApplicationLabel(appInfo).toString().trim().ifEmpty { chosen }
            } catch (_: Exception) {
                chosen
            }
        } ?: chosen
        val system = isSystemUid(uid) ||
            (info != null && info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0)
        return AppIdentity(uid = uid, packageName = chosen, label = label, isSystem = system)
    }

    /** Picks the package that best represents a (possibly shared) UID. */
    private fun representative(packages: List<String>): String {
        if (packages.size == 1) return packages[0]
        PREFERRED_SHARED_PACKAGES.firstOrNull { it in packages }?.let { return it }
        return packages.firstOrNull { pkg ->
            try {
                packageManager.getLaunchIntentForPackage(pkg) != null
            } catch (_: Exception) {
                false
            }
        } ?: packages[0]
    }

    private fun applicationInfo(packageName: String): ApplicationInfo? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getApplicationInfo(packageName, 0)
        }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    companion object {
        private const val TAG = "AppCatalog"

        /** Traffic whose owner could not be determined. */
        val UNKNOWN = AppIdentity(
            uid = ConnectionOwnerResolver.UID_UNKNOWN,
            packageName = UNKNOWN_PACKAGE,
            label = "Unknown app",
            isSystem = true,
        )

        /** Packages that represent their shared UID best (e.g. Google Play services over GSF). */
        private val PREFERRED_SHARED_PACKAGES = listOf("com.google.android.gms", "android")

        /** Labels of well-known Android system UIDs (AIDs), keyed by app id. */
        fun wellKnownLabel(appId: Int): String? = when (appId) {
            0 -> "Root (system)"
            1000 -> "Android System"
            1001 -> "Phone"
            1013 -> "Media"
            1021 -> "GPS"
            1051 -> "DNS (netd)"
            1052 -> "Tethering DNS"
            1073 -> "Network Stack"
            2000 -> "ADB shell"
            9999 -> "Nobody"
            else -> null
        }
    }
}
