package com.netflow.predict.data.repository

import android.content.Context
import android.os.BatteryManager
import android.util.Log
import androidx.room.withTransaction
import com.netflow.predict.data.capture.TimeBuckets
import com.netflow.predict.data.capture.TrafficRecorder
import com.netflow.predict.data.local.NetFlowDatabase
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/** Retention, "clear all data", storage size and encryption status of the database. */
@Singleton
class DataMaintenance @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: NetFlowDatabase,
    private val settings: SettingsRepository,
    private val recorder: TrafficRecorder,
) {
    /** Deletes logs, alerts and statistics older than the retention setting, then prunes unused domains. */
    suspend fun applyRetention(now: Long = System.currentTimeMillis()) = withContext(Dispatchers.IO) {
        val days = settings.current().retentionDays
        val cutoff = TimeBuckets.dayStart(nowMs = now, zone = ZoneId.systemDefault(), daysAgo = days)
        val deleted = recorder.exclusive(resetConnections = false) {
            db.withTransaction {
                val connections = db.connectionDao().deleteOlderThan(cutoff)
                db.httpRequestDao().deleteOlderThan(cutoff)
                val dns = db.dnsQueryDao().deleteOlderThan(cutoff)
                db.alertDao().deleteOlderThan(cutoff)
                db.trafficHourlyDao().deleteOlderThan(cutoff)
                db.domainDailyDao().deleteOlderThan(cutoff)
                db.riskSnapshotDao().deleteOlderThan(cutoff)
                db.domainDao().pruneOrphans()
                connections + dns
            }
        }
        Log.d(TAG, "Retention removed $deleted rows older than $days days")
        if (deleted > 0) compactIfWorthwhile(requireCharging = true)
    }

    /** Deletes every log, alert and statistic. App rules, domain decisions and settings are kept. */
    suspend fun clearAll() = withContext(Dispatchers.IO) {
        recorder.exclusive(resetConnections = true) {
            db.withTransaction {
                db.alertDao().deleteAll()
                db.httpRequestDao().deleteAll()
                db.dnsQueryDao().deleteAll()
                db.connectionDao().deleteAll()
                db.trafficHourlyDao().deleteAll()
                db.domainDailyDao().deleteAll()
                db.riskSnapshotDao().deleteAll()
                db.appDao().resetRisk()
                db.domainDao().pruneOrphans()
            }
        }
        compactIfWorthwhile(requireCharging = false)
    }

    /** Size of the database files on disk (main file, WAL and shared memory). */
    suspend fun storageBytes(): Long = withContext(Dispatchers.IO) {
        val main = context.getDatabasePath(NetFlowDatabase.NAME)
        listOf(main.path, main.path + "-wal", main.path + "-shm", main.path + "-journal")
            .sumOf { path -> File(path).takeIf(File::exists)?.length() ?: 0L }
    }

    /** True when the open database reports a SQLCipher version, i.e. it is encrypted. */
    suspend fun isEncrypted(): Boolean = withContext(Dispatchers.IO) {
        try {
            db.openHelper.readableDatabase.query("PRAGMA cipher_version").use { cursor ->
                cursor.moveToFirst() && !cursor.getString(0).isNullOrBlank()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not read the cipher version", e)
            false
        }
    }

    /**
     * Rewrites the database when at least a quarter of it is free pages, so deleted data stops
     * taking space. VACUUM is heavy, so retention runs it only while charging; the recorder waits
     * instead of failing on a locked database.
     */
    private suspend fun compactIfWorthwhile(requireCharging: Boolean) {
        if (requireCharging && !isCharging()) return
        recorder.exclusive(resetConnections = false) {
            try {
                val sqlite = db.openHelper.writableDatabase
                val pages = sqlite.query("PRAGMA page_count").use { if (it.moveToFirst()) it.getLong(0) else 0L }
                val free = sqlite.query("PRAGMA freelist_count").use { if (it.moveToFirst()) it.getLong(0) else 0L }
                if (pages > 0 && free * 4 >= pages) sqlite.execSQL("VACUUM")
            } catch (e: Exception) {
                Log.w(TAG, "VACUUM skipped", e)
            }
        }
    }

    private fun isCharging(): Boolean =
        context.getSystemService(BatteryManager::class.java)?.isCharging ?: false

    private companion object {
        const val TAG = "DataMaintenance"
    }
}
