package com.netflow.predict.worker

import android.util.Log
import androidx.room.withTransaction
import com.netflow.predict.data.capture.AlertCandidate
import com.netflow.predict.data.capture.AlertStore
import com.netflow.predict.data.capture.AlertWriteMode
import com.netflow.predict.data.capture.TextFormat
import com.netflow.predict.data.capture.TimeBuckets
import com.netflow.predict.data.local.NetFlowDatabase
import com.netflow.predict.data.local.entity.RiskSnapshotEntity
import com.netflow.predict.ui.state.AlertType
import com.netflow.predict.ui.state.RiskLevel
import com.netflow.predict.ui.state.Severity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Computes per-app risk scores and the device risk summary from the 7-day aggregate tables
 * (never from raw logs), stores them, and raises NEW_DOMAIN_BURST / DATA_SPIKE alerts.
 * Shared by [PredictionWorker] and the "Run analysis now" action; runs are serialized.
 */
@Singleton
class RiskAnalyzer @Inject constructor(
    private val db: NetFlowDatabase,
    private val alertStore: AlertStore,
) {
    private val mutex = Mutex()
    private val _running = MutableStateFlow(false)

    /** True while an analysis runs. */
    val running: StateFlow<Boolean> = _running.asStateFlow()

    suspend fun analyze(now: Long = System.currentTimeMillis()): DeviceRisk = mutex.withLock {
        _running.value = true
        try {
            withContext(Dispatchers.IO) { runAnalysis(now) }
        } finally {
            _running.value = false
        }
    }

    private suspend fun runAnalysis(now: Long): DeviceRisk {
        val zone = ZoneId.systemDefault()
        val weekStart = TimeBuckets.dayStart(nowMs = now, zone = zone, daysAgo = WINDOW_DAYS - 1)
        val todayStart = TimeBuckets.dayStart(now, zone)
        val last24h = now - DAY_MS

        val apps = db.appDao().getAll().associateBy { it.id }
        val traffic = db.trafficHourlyDao().getAppTraffic(weekStart).associateBy { it.appId }
        val ai = db.domainDailyDao().getAiUploads(weekStart).groupBy { it.appId }
        val pii = db.httpRequestDao().getPiiCountsSince(weekStart).associateBy { it.appId }
        val newDomains = db.domainDailyDao().getNewDomainCounts(todayStart).associate { it.appId to it.count }
        val uploads = db.trafficHourlyDao().getHourlyUploads(weekStart).groupBy { it.appId }

        val results = traffic.values.map { row ->
            val hourly = uploads[row.appId].orEmpty()
            val recent = hourly.filter { it.hourStart >= last24h }.sumOf { it.bytesOut }
            val baselineByDay = hourly.filter { it.hourStart < last24h && it.bytesOut > 0 }
                .groupBy { TimeBuckets.dayStart(it.hourStart, zone) }
                .mapValues { (_, list) -> list.sumOf { it.bytesOut } }
            val firstSeen = apps[row.appId]?.firstSeen ?: now
            RiskScorer.score(
                AppRiskInput(
                    appId = row.appId,
                    label = row.label,
                    connections = row.connections,
                    trackerConnections = row.trackerConnections,
                    cleartextConnections = row.cleartextConnections,
                    bytesOut = row.bytesOut,
                    bytesOutScreenOff = row.bytesOutScreenOff,
                    aiUploads = ai[row.appId].orEmpty().map {
                        AiUpload(
                            service = TextFormat.serviceName(it.service, it.organization) ?: it.name,
                            bytes = it.bytesOut,
                        )
                    },
                    piiRequests = pii[row.appId]?.requests ?: 0,
                    newDomainsToday = newDomains[row.appId] ?: 0,
                    establishedApp = now - firstSeen >= ESTABLISHED_MS,
                    uploadLast24h = recent,
                    baselineDailyUpload = if (baselineByDay.isEmpty()) 0 else baselineByDay.values.sum() / baselineByDay.size,
                    baselineDays = baselineByDay.size,
                )
            )
        }
        val labels = traffic.mapValues { it.value.label }
        val device = RiskScorer.summarize(results, labels)
        val day = todayStart
        val alerts = results.flatMap { result -> signalAlerts(result, labels[result.appId].orEmpty(), day, now) }

        db.withTransaction {
            val appDao = db.appDao()
            val scored = results.associateBy { it.appId }
            for (app in apps.values) {
                val result = scored[app.id]
                appDao.updateRisk(
                    id = app.id,
                    level = result?.level ?: RiskLevel.UNKNOWN,
                    score = result?.score ?: 0,
                    reasons = result?.reasons?.joinToString("\n").orEmpty(),
                    updatedAt = now,
                )
            }
            db.riskSnapshotDao().insert(
                RiskSnapshotEntity(
                    createdAt = now,
                    score = device.score,
                    level = device.level,
                    headline = device.headline,
                    appsAtRisk = device.appsAtRisk,
                )
            )
            alertStore.persist(alerts)
        }
        Log.d(TAG, "Analysis done: ${results.size} apps, device level ${device.level}")
        return device
    }

    private fun signalAlerts(result: AppRiskResult, label: String, day: Long, now: Long): List<AlertCandidate> =
        result.signals.map { signal ->
            when (signal) {
                RiskSignal.NEW_DOMAIN_BURST -> AlertCandidate(
                    type = AlertType.NEW_DOMAIN_BURST,
                    severity = Severity.LOW,
                    title = "$label contacted many new domains",
                    description = result.reasons.firstOrNull { it.startsWith("Contacted") }
                        ?.let { "$label ${it.replaceFirstChar(Char::lowercase)} that it had never used before." }
                        ?: "$label contacted many domains today that it had never used before.",
                    appId = result.appId,
                    domain = null,
                    connectionId = null,
                    dedupeKey = "NEW_DOMAIN_BURST:${result.appId}:$day",
                    timestamp = now,
                    notify = false,
                    mode = AlertWriteMode.INSERT_ONLY,
                )
                RiskSignal.DATA_SPIKE -> AlertCandidate(
                    type = AlertType.DATA_SPIKE,
                    severity = Severity.MEDIUM,
                    title = "Unusual upload volume from $label",
                    description = result.reasons.firstOrNull { it.startsWith("Uploaded") }
                        ?.let { "$label ${it.replaceFirstChar(Char::lowercase)}." }
                        ?: "$label uploaded much more than usual in the last 24 hours.",
                    appId = result.appId,
                    domain = null,
                    connectionId = null,
                    dedupeKey = "DATA_SPIKE:${result.appId}:$day",
                    timestamp = now,
                    notify = false,
                    mode = AlertWriteMode.INSERT_ONLY,
                )
            }
        }

    private companion object {
        const val TAG = "RiskAnalyzer"
        const val WINDOW_DAYS = 7
        const val DAY_MS = 24 * 60 * 60_000L
        const val ESTABLISHED_MS = 3 * DAY_MS
    }
}
