package com.netflow.predict.data.repository

import androidx.room.withTransaction
import com.netflow.predict.data.local.NetFlowDatabase
import com.netflow.predict.data.local.entity.*
import com.netflow.predict.engine.intel.DomainCategory
import com.netflow.predict.engine.intel.DomainIntel
import com.netflow.predict.data.policy.PolicySnapshot
import com.netflow.predict.ui.state.AppRulesState
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

// ── Traffic statistics ───────────────────────────────────────────────────────

/** Dashboard and detail queries. Statistics come from the incremental aggregate tables. */
@Singleton
class TrafficRepository @Inject constructor(
    private val db: NetFlowDatabase,
) {
    fun totals(since: Long): Flow<TrafficTotalsRow> = db.trafficHourlyDao().observeTotals(since)

    fun distinctDomains(since: Long): Flow<Int> = db.domainDailyDao().observeDistinctDomainCount(since)

    fun hourly(since: Long): Flow<List<HourlyBytesRow>> = db.trafficHourlyDao().observeHourly(since)

    fun appTraffic(since: Long): Flow<List<AppTrafficRow>> = db.trafficHourlyDao().observeAppTraffic(since)

    fun appTraffic(appId: Long, since: Long): Flow<AppTrafficRow?> =
        db.trafficHourlyDao().observeAppTrafficFor(appId, since)

    fun appHourly(appId: Long, since: Long): Flow<List<HourlyBytesRow>> =
        db.trafficHourlyDao().observeAppHourly(appId, since)

    fun appDomainCounts(since: Long): Flow<List<AppDomainCountsRow>> =
        db.domainDailyDao().observeAppDomainCounts(since)

    fun appDomainCounts(appId: Long, since: Long): Flow<AppDomainCountsRow?> =
        db.domainDailyDao().observeAppDomainCountsFor(appId, since)

    fun topDomains(since: Long, limit: Int): Flow<List<DomainUsageRow>> =
        db.domainDailyDao().observeTopDomains(since, limit)

    fun domainsByCategory(since: Long, categories: Collection<DomainCategory>, limit: Int): Flow<List<DomainUsageRow>> =
        db.domainDailyDao().observeDomainsByCategory(since, categories.map { it.name }, limit)

    fun cleartextDomains(since: Long, limit: Int): Flow<List<DomainUsageRow>> =
        db.domainDailyDao().observeCleartextDomains(since, limit)

    fun appDomains(appId: Long, since: Long, limit: Int): Flow<List<DomainUsageRow>> =
        db.domainDailyDao().observeAppDomains(appId, since, limit)

    fun piiFindings(since: Long): Flow<Int> = db.httpRequestDao().observeFindingCountSince(since)

    fun apps(): Flow<List<AppEntity>> = db.appDao().observeAll()

    fun app(packageName: String): Flow<AppEntity?> = db.appDao().observeByPackage(packageName)

    suspend fun findApp(packageName: String): AppEntity? = db.appDao().findByPackage(packageName)

    fun appsAtRisk(): Flow<List<AppEntity>> = db.appDao().observeAtRisk()

    fun latestRisk(): Flow<RiskSnapshotEntity?> = db.riskSnapshotDao().observeLatest()

    fun connection(id: Long): Flow<ConnectionDetailRow?> = db.connectionDao().observeDetail(id)

    fun httpRequests(connectionId: Long): Flow<List<HttpRequestEntity>> =
        db.httpRequestDao().observeForConnection(connectionId)

    fun recentConnections(appId: Long, limit: Int): Flow<List<ConnectionListRow>> =
        db.connectionDao().observeRecentForApp(appId, limit)
}

// ── Alerts ───────────────────────────────────────────────────────────────────

@Singleton
class AlertRepository @Inject constructor(
    private val db: NetFlowDatabase,
) {
    /** Alerts that were not dismissed, newest first. */
    fun active(limit: Int): Flow<List<AlertRow>> = db.alertDao().observeActive(limit)

    fun forApp(appId: Long, limit: Int): Flow<List<AlertRow>> = db.alertDao().observeForApp(appId, limit)

    fun unreadCount(): Flow<Int> = db.alertDao().observeUnreadCount()

    suspend fun markRead(id: Long) = db.alertDao().markRead(id)

    suspend fun markAllRead() = db.alertDao().markAllRead()

    suspend fun dismiss(id: Long) = db.alertDao().dismiss(id)
}

// ── Rules ────────────────────────────────────────────────────────────────────

/** User decisions about domains and apps. The traffic policy follows these tables. */
@Singleton
class RulesRepository @Inject constructor(
    private val db: NetFlowDatabase,
) {
    /** Blocks or unblocks [name] (a hostname or an IP literal) and its subdomains. */
    suspend fun setDomainBlocked(name: String, blocked: Boolean) = db.withTransaction {
        val normalized = ensureDomain(name)
        db.domainDao().setBlocked(normalized, blocked)
    }

    /** Trusts or untrusts [name]: trusted destinations never raise alerts or count as blocked trackers. */
    suspend fun setDomainTrusted(name: String, trusted: Boolean) = db.withTransaction {
        val normalized = ensureDomain(name)
        db.domainDao().setTrusted(normalized, trusted)
    }

    /** @return false when the app is unknown. */
    suspend fun updateAppRules(packageName: String, rules: AppRulesState): Boolean =
        db.appDao().updateRules(
            packageName = packageName,
            blockAll = rules.blockAll,
            blockTrackers = rules.blockTrackers,
            blockWhenScreenOff = rules.blockWhenScreenOff,
            allowOnWifi = rules.allowOnWifi,
        ) > 0

    private suspend fun ensureDomain(name: String): String {
        val normalized = PolicySnapshot.normalizeHost(name.trim())
        val dao = db.domainDao()
        if (dao.findByName(normalized) == null) {
            val info = DomainIntel.classify(normalized)
            val now = System.currentTimeMillis()
            dao.insert(
                DomainEntity(
                    name = normalized,
                    category = info.category,
                    organization = info.organization,
                    service = info.service,
                    firstSeen = now,
                    lastSeen = now,
                )
            )
        }
        return normalized
    }
}
