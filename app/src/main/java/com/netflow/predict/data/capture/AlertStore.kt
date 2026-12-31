package com.netflow.predict.data.capture

import com.netflow.predict.data.local.dao.AlertDao
import com.netflow.predict.data.local.entity.AlertEntity
import com.netflow.predict.ui.state.Severity
import javax.inject.Inject
import javax.inject.Singleton

/** An alert that was just created (or escalated) and deserves a notification. */
data class NotifiableAlert(
    val alertId: Long,
    val title: String,
    val description: String,
    val severity: Severity,
    val connectionId: Long?,
)

/** Persists [AlertCandidate]s with their dedupe semantics. */
@Singleton
class AlertStore @Inject constructor(
    private val alertDao: AlertDao,
) {
    /**
     * Inserts new alerts and refreshes aggregated ones. Call inside the caller's transaction.
     * @return alerts to notify: newly created ones that asked for it, and existing ones escalated to HIGH.
     */
    suspend fun persist(candidates: List<AlertCandidate>): List<NotifiableAlert> {
        if (candidates.isEmpty()) return emptyList()
        val notifiable = ArrayList<NotifiableAlert>()
        for (candidate in candidates) {
            val existing = alertDao.findByDedupeKey(candidate.dedupeKey)
            if (existing == null) {
                val id = alertDao.insertIgnore(candidate.toEntity())
                if (id > 0 && candidate.notify) notifiable += candidate.toNotifiable(id)
                continue
            }
            if (candidate.mode == AlertWriteMode.INSERT_ONLY) continue
            val severity = maxOf(existing.severity, candidate.severity)
            alertDao.updateAggregated(
                id = existing.id,
                severity = severity,
                title = candidate.title,
                description = candidate.description,
                connectionId = candidate.connectionId,
                timestamp = candidate.timestamp,
            )
            val escalated = severity == Severity.HIGH && existing.severity != Severity.HIGH
            if (escalated && candidate.notify && !existing.isDismissed) notifiable += candidate.toNotifiable(existing.id)
        }
        return notifiable
    }

    private fun AlertCandidate.toEntity() = AlertEntity(
        type = type,
        severity = severity,
        title = title,
        description = description,
        appId = appId,
        domain = domain,
        connectionId = connectionId,
        createdAt = timestamp,
        dedupeKey = dedupeKey,
    )

    private fun AlertCandidate.toNotifiable(id: Long) = NotifiableAlert(
        alertId = id,
        title = title,
        description = description,
        severity = severity,
        connectionId = connectionId,
    )
}
