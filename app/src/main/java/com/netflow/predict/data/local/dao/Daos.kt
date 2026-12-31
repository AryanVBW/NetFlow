package com.netflow.predict.data.local.dao

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.room.Update
import androidx.sqlite.db.SupportSQLiteQuery
import com.netflow.predict.data.local.entity.*
import com.netflow.predict.engine.ConnectionState
import com.netflow.predict.engine.intel.DomainCategory
import com.netflow.predict.ui.state.RiskLevel
import com.netflow.predict.ui.state.Severity
import kotlinx.coroutines.flow.Flow

// ═════════════════════════════════════════════════════════════════════════════
//  Data access objects. Each query names the index it relies on (see Entities.kt).
// ═════════════════════════════════════════════════════════════════════════════

// ── Apps ─────────────────────────────────────────────────────────────────────

@Dao
interface AppDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(app: AppEntity): Long

    @Query("SELECT * FROM apps WHERE packageName = :packageName LIMIT 1")
    suspend fun findByPackage(packageName: String): AppEntity?

    @Query("SELECT * FROM apps WHERE packageName = :packageName LIMIT 1")
    fun observeByPackage(packageName: String): Flow<AppEntity?>

    @Query("SELECT * FROM apps")
    suspend fun getAll(): List<AppEntity>

    @Query("SELECT * FROM apps")
    fun observeAll(): Flow<List<AppEntity>>

    /** Apps assessed as MEDIUM or HIGH risk, most risky first (small table: no index needed). */
    @Query("SELECT * FROM apps WHERE riskLevel IN ('MEDIUM', 'HIGH') ORDER BY riskScore DESC, lastSeen DESC")
    fun observeAtRisk(): Flow<List<AppEntity>>

    @Query("UPDATE apps SET uid = :uid, label = :label, isSystem = :isSystem WHERE id = :id")
    suspend fun updateIdentity(id: Long, uid: Int, label: String, isSystem: Boolean)

    @Query("UPDATE apps SET lastSeen = MAX(lastSeen, :timestamp) WHERE id = :id")
    suspend fun touch(id: Long, timestamp: Long)

    /** Rows with at least one active rule, read by the traffic policy. */
    @Query(
        """
        SELECT uid, packageName, blockAll, blockTrackers, blockWhenScreenOff, allowOnWifi
        FROM apps
        WHERE blockAll = 1 OR blockTrackers = 1 OR blockWhenScreenOff = 1
        """
    )
    fun observeRules(): Flow<List<AppRuleRow>>

    @Query(
        """
        UPDATE apps SET blockAll = :blockAll, blockTrackers = :blockTrackers,
            blockWhenScreenOff = :blockWhenScreenOff, allowOnWifi = :allowOnWifi
        WHERE packageName = :packageName
        """
    )
    suspend fun updateRules(
        packageName: String,
        blockAll: Boolean,
        blockTrackers: Boolean,
        blockWhenScreenOff: Boolean,
        allowOnWifi: Boolean,
    ): Int

    @Query(
        """
        UPDATE apps SET riskLevel = :level, riskScore = :score, riskReasons = :reasons, riskUpdatedAt = :updatedAt
        WHERE id = :id
        """
    )
    suspend fun updateRisk(id: Long, level: RiskLevel, score: Int, reasons: String, updatedAt: Long)

    @Query("UPDATE apps SET riskLevel = 'UNKNOWN', riskScore = 0, riskReasons = '', riskUpdatedAt = 0")
    suspend fun resetRisk()
}

// ── Domains ──────────────────────────────────────────────────────────────────

@Dao
interface DomainDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(domain: DomainEntity): Long

    @Query("SELECT * FROM domains WHERE name = :name LIMIT 1")
    suspend fun findByName(name: String): DomainEntity?

    @Query("SELECT * FROM domains WHERE name = :name LIMIT 1")
    fun observeByName(name: String): Flow<DomainEntity?>

    @Query("UPDATE domains SET category = :category, organization = :organization, service = :service WHERE id = :id")
    suspend fun updateClassification(id: Long, category: DomainCategory, organization: String?, service: String?)

    @Query("UPDATE domains SET lastSeen = MAX(lastSeen, :timestamp) WHERE id = :id")
    suspend fun touch(id: Long, timestamp: Long)

    /** Blocking a domain removes its trusted mark (the two decisions are exclusive). */
    @Query(
        """
        UPDATE domains SET isBlocked = :blocked,
            isTrusted = CASE WHEN :blocked THEN 0 ELSE isTrusted END
        WHERE name = :name
        """
    )
    suspend fun setBlocked(name: String, blocked: Boolean): Int

    /** Trusting a domain removes its block (the two decisions are exclusive). */
    @Query(
        """
        UPDATE domains SET isTrusted = :trusted,
            isBlocked = CASE WHEN :trusted THEN 0 ELSE isBlocked END
        WHERE name = :name
        """
    )
    suspend fun setTrusted(name: String, trusted: Boolean): Int

    /** Uses the isBlocked and isTrusted indices. */
    @Query("SELECT name, isBlocked, isTrusted FROM domains WHERE isBlocked = 1 OR isTrusted = 1")
    fun observeDecisions(): Flow<List<DomainDecisionRow>>

    @Query("SELECT name, isBlocked, isTrusted FROM domains WHERE isBlocked = 1 OR isTrusted = 1")
    suspend fun getDecisions(): List<DomainDecisionRow>

    /** Deletes domains no longer referenced by logs or statistics and without a user decision. */
    @Query(
        """
        DELETE FROM domains
        WHERE isBlocked = 0 AND isTrusted = 0
          AND NOT EXISTS (SELECT 1 FROM connections c WHERE c.domainId = domains.id)
          AND NOT EXISTS (SELECT 1 FROM domain_daily dd WHERE dd.domainId = domains.id)
        """
    )
    suspend fun pruneOrphans(): Int
}

// ── Connections ──────────────────────────────────────────────────────────────

@Dao
interface ConnectionDao {

    @Insert
    suspend fun insert(connection: ConnectionEntity): Long

    @Update
    suspend fun update(connection: ConnectionEntity)

    /** Counter-only update for the common case where no indexed column changes (except [endTime] once). */
    @Query(
        """
        UPDATE connections SET lastActivity = :lastActivity, endTime = :endTime,
            bytesOut = :bytesOut, bytesIn = :bytesIn, packetsOut = :packetsOut, packetsIn = :packetsIn,
            state = :state, closeReason = :closeReason
        WHERE id = :id
        """
    )
    suspend fun updateProgress(
        id: Long,
        lastActivity: Long,
        endTime: Long?,
        bytesOut: Long,
        bytesIn: Long,
        packetsOut: Long,
        packetsIn: Long,
        state: ConnectionState,
        closeReason: String?,
    )

    @Query("UPDATE connections SET flags = :flags WHERE id = :id")
    suspend fun updateFlags(id: Long, flags: Int)

    @Query("UPDATE connections SET flags = flags | :bits WHERE id = :id")
    suspend fun addFlags(id: Long, bits: Int)

    /** Closes rows left open by an engine that stopped without a final snapshot (uses the endTime index). */
    @Query(
        """
        UPDATE connections SET endTime = MAX(lastActivity, startTime),
            state = CASE WHEN state IN ('CONNECTING', 'OPEN') THEN 'CLOSED' ELSE state END,
            closeReason = COALESCE(closeReason, :reason)
        WHERE endTime IS NULL
        """
    )
    suspend fun closeDangling(reason: String): Int

    /** Keyset page for the Activity list; built by `ConnectionQueryBuilder`. */
    @RawQuery
    suspend fun queryPage(query: SupportSQLiteQuery): List<ConnectionListRow>

    @Query(
        """
        SELECT c.*, a.packageName AS packageName, a.label AS appLabel, a.isSystem AS appIsSystem,
            d.name AS domainName, d.organization AS organization, d.service AS service,
            d.isBlocked AS domainBlocked, d.isTrusted AS domainTrusted
        FROM connections c
        LEFT JOIN apps a ON a.id = c.appId
        LEFT JOIN domains d ON d.id = c.domainId
        WHERE c.id = :id
        """
    )
    fun observeDetail(id: Long): Flow<ConnectionDetailRow?>

    /** Uses index (appId, startTime). */
    @Query(
        """
        SELECT c.id, c.appId, c.uid, a.packageName AS packageName, a.label AS appLabel, a.isSystem AS appIsSystem,
            c.host, c.dstIp, c.dstPort, c.transport, c.appProtocol, c.tlsVersion, c.category,
            d.organization AS organization, c.startTime, c.endTime, c.bytesOut, c.bytesIn, c.flags
        FROM connections c
        LEFT JOIN apps a ON a.id = c.appId
        LEFT JOIN domains d ON d.id = c.domainId
        WHERE c.appId = :appId
        ORDER BY c.startTime DESC, c.id DESC
        LIMIT :limit
        """
    )
    fun observeRecentForApp(appId: Long, limit: Int): Flow<List<ConnectionListRow>>

    /** Export page in primary-key order. */
    @Query(
        """
        SELECT c.*, a.packageName AS packageName, a.label AS appLabel, a.isSystem AS appIsSystem,
            d.name AS domainName, d.organization AS organization, d.service AS service,
            d.isBlocked AS domainBlocked, d.isTrusted AS domainTrusted
        FROM connections c
        LEFT JOIN apps a ON a.id = c.appId
        LEFT JOIN domains d ON d.id = c.domainId
        WHERE c.id > :afterId
        ORDER BY c.id
        LIMIT :limit
        """
    )
    suspend fun exportPage(afterId: Long, limit: Int): List<ConnectionDetailRow>

    /** Uses the (startTime, …) index. HTTP rows and alert links follow through foreign keys. */
    @Query("DELETE FROM connections WHERE startTime < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long): Int

    @Query("DELETE FROM connections")
    suspend fun deleteAll()
}

// ── DNS queries ──────────────────────────────────────────────────────────────

@Dao
interface DnsQueryDao {

    @Insert
    suspend fun insertAll(queries: List<DnsQueryEntity>)

    /** Keyset page for the DNS list; built by `DnsQueryBuilder`. */
    @RawQuery
    suspend fun queryPage(query: SupportSQLiteQuery): List<DnsListRow>

    @Query(
        """
        SELECT q.*, a.packageName AS packageName, a.label AS appLabel
        FROM dns_queries q
        LEFT JOIN apps a ON a.id = q.appId
        WHERE q.id > :afterId
        ORDER BY q.id
        LIMIT :limit
        """
    )
    suspend fun exportPage(afterId: Long, limit: Int): List<DnsExportRow>

    /** Uses the timestamp index. */
    @Query("DELETE FROM dns_queries WHERE timestamp < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long): Int

    @Query("DELETE FROM dns_queries")
    suspend fun deleteAll()
}

/** A DNS query with its app, for export. */
data class DnsExportRow(
    @Embedded val query: DnsQueryEntity,
    val packageName: String?,
    val appLabel: String?,
)

// ── HTTP requests ────────────────────────────────────────────────────────────

@Dao
interface HttpRequestDao {

    @Insert
    suspend fun insert(request: HttpRequestEntity): Long

    /** Uses the connectionId index. */
    @Query("SELECT * FROM http_requests WHERE connectionId = :connectionId ORDER BY timestamp, id")
    fun observeForConnection(connectionId: Long): Flow<List<HttpRequestEntity>>

    /** Total personal-data findings since [since] (timestamp index). */
    @Query("SELECT COALESCE(SUM(findingCount), 0) FROM http_requests WHERE timestamp >= :since")
    fun observeFindingCountSince(since: Long): Flow<Int>

    /** Per-app cleartext requests carrying personal data since [since]. */
    @Query(
        """
        SELECT appId, COUNT(*) AS requests, COALESCE(SUM(findingCount), 0) AS findings
        FROM http_requests
        WHERE timestamp >= :since AND findingCount > 0
        GROUP BY appId
        """
    )
    suspend fun getPiiCountsSince(since: Long): List<AppPiiCountRow>

    @Query("DELETE FROM http_requests WHERE timestamp < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long): Int

    @Query("DELETE FROM http_requests")
    suspend fun deleteAll()
}

data class AppPiiCountRow(
    val appId: Long,
    val requests: Int,
    val findings: Int,
)

// ── Alerts ───────────────────────────────────────────────────────────────────

@Dao
interface AlertDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(alert: AlertEntity): Long

    @Query("SELECT * FROM alerts WHERE dedupeKey = :dedupeKey LIMIT 1")
    suspend fun findByDedupeKey(dedupeKey: String): AlertEntity?

    /** Refreshes an aggregated alert; read and dismissed state are left as they are. */
    @Query(
        """
        UPDATE alerts SET severity = :severity, title = :title, description = :description,
            connectionId = COALESCE(:connectionId, connectionId), createdAt = :timestamp
        WHERE id = :id
        """
    )
    suspend fun updateAggregated(
        id: Long,
        severity: Severity,
        title: String,
        description: String,
        connectionId: Long?,
        timestamp: Long,
    )

    /** Uses index (isDismissed, createdAt). */
    @Query(
        """
        SELECT al.*, ap.uid AS appUid, ap.packageName AS packageName, ap.label AS appLabel, ap.isSystem AS appIsSystem
        FROM alerts al
        LEFT JOIN apps ap ON ap.id = al.appId
        WHERE al.isDismissed = 0
        ORDER BY al.createdAt DESC, al.id DESC
        LIMIT :limit
        """
    )
    fun observeActive(limit: Int): Flow<List<AlertRow>>

    /** Uses index (appId, createdAt). */
    @Query(
        """
        SELECT al.*, ap.uid AS appUid, ap.packageName AS packageName, ap.label AS appLabel, ap.isSystem AS appIsSystem
        FROM alerts al
        LEFT JOIN apps ap ON ap.id = al.appId
        WHERE al.appId = :appId AND al.isDismissed = 0
        ORDER BY al.createdAt DESC, al.id DESC
        LIMIT :limit
        """
    )
    fun observeForApp(appId: Long, limit: Int): Flow<List<AlertRow>>

    @Query("SELECT COUNT(*) FROM alerts WHERE isDismissed = 0 AND isRead = 0")
    fun observeUnreadCount(): Flow<Int>

    @Query("UPDATE alerts SET isRead = 1 WHERE id = :id")
    suspend fun markRead(id: Long)

    @Query("UPDATE alerts SET isRead = 1 WHERE isRead = 0")
    suspend fun markAllRead()

    @Query("UPDATE alerts SET isDismissed = 1, isRead = 1 WHERE id = :id")
    suspend fun dismiss(id: Long)

    @Query(
        """
        SELECT al.*, ap.uid AS appUid, ap.packageName AS packageName, ap.label AS appLabel, ap.isSystem AS appIsSystem
        FROM alerts al
        LEFT JOIN apps ap ON ap.id = al.appId
        WHERE al.id > :afterId
        ORDER BY al.id
        LIMIT :limit
        """
    )
    suspend fun exportPage(afterId: Long, limit: Int): List<AlertRow>

    @Query("DELETE FROM alerts WHERE createdAt < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long): Int

    @Query("DELETE FROM alerts")
    suspend fun deleteAll()
}

// ── Hourly app traffic ───────────────────────────────────────────────────────

@Dao
interface TrafficHourlyDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(row: TrafficHourlyEntity): Long

    @Query(
        """
        UPDATE traffic_hourly SET bytesOut = bytesOut + :bytesOut, bytesIn = bytesIn + :bytesIn,
            bytesOutScreenOff = bytesOutScreenOff + :bytesOutScreenOff,
            connections = connections + :connections,
            trackerConnections = trackerConnections + :trackerConnections,
            aiConnections = aiConnections + :aiConnections,
            cleartextConnections = cleartextConnections + :cleartextConnections,
            blockedConnections = blockedConnections + :blockedConnections,
            dnsQueries = dnsQueries + :dnsQueries
        WHERE appId = :appId AND hourStart = :hourStart
        """
    )
    suspend fun increment(
        appId: Long,
        hourStart: Long,
        bytesOut: Long,
        bytesIn: Long,
        bytesOutScreenOff: Long,
        connections: Int,
        trackerConnections: Int,
        aiConnections: Int,
        cleartextConnections: Int,
        blockedConnections: Int,
        dnsQueries: Int,
    ): Int

    /** Adds [delta] to the row for its (appId, hourStart), creating the row when needed. */
    @Transaction
    suspend fun add(delta: TrafficHourlyEntity) {
        val updated = increment(
            appId = delta.appId,
            hourStart = delta.hourStart,
            bytesOut = delta.bytesOut,
            bytesIn = delta.bytesIn,
            bytesOutScreenOff = delta.bytesOutScreenOff,
            connections = delta.connections,
            trackerConnections = delta.trackerConnections,
            aiConnections = delta.aiConnections,
            cleartextConnections = delta.cleartextConnections,
            blockedConnections = delta.blockedConnections,
            dnsQueries = delta.dnsQueries,
        )
        if (updated == 0) insertIgnore(delta)
    }

    /** Uses the hourStart index. */
    @Query(
        """
        SELECT COALESCE(SUM(bytesOut), 0) AS bytesOut, COALESCE(SUM(bytesIn), 0) AS bytesIn,
            COALESCE(SUM(bytesOutScreenOff), 0) AS bytesOutScreenOff,
            COALESCE(SUM(connections), 0) AS connections,
            COALESCE(SUM(trackerConnections), 0) AS trackerConnections,
            COALESCE(SUM(aiConnections), 0) AS aiConnections,
            COALESCE(SUM(cleartextConnections), 0) AS cleartextConnections,
            COALESCE(SUM(blockedConnections), 0) AS blockedConnections,
            COALESCE(SUM(dnsQueries), 0) AS dnsQueries,
            COUNT(DISTINCT CASE WHEN connections > 0 THEN appId END) AS apps
        FROM traffic_hourly
        WHERE hourStart >= :since
        """
    )
    fun observeTotals(since: Long): Flow<TrafficTotalsRow>

    /** Uses the hourStart index. */
    @Query(
        """
        SELECT hourStart, SUM(bytesOut) AS bytesOut, SUM(bytesIn) AS bytesIn
        FROM traffic_hourly
        WHERE hourStart >= :since
        GROUP BY hourStart
        ORDER BY hourStart
        """
    )
    fun observeHourly(since: Long): Flow<List<HourlyBytesRow>>

    /** Uses the primary key (appId, hourStart). */
    @Query(
        """
        SELECT hourStart, bytesOut, bytesIn
        FROM traffic_hourly
        WHERE appId = :appId AND hourStart >= :since
        ORDER BY hourStart
        """
    )
    fun observeAppHourly(appId: Long, since: Long): Flow<List<HourlyBytesRow>>

    @Query(
        """
        SELECT t.appId, a.uid, a.packageName, a.label, a.isSystem,
            SUM(t.bytesOut) AS bytesOut, SUM(t.bytesIn) AS bytesIn,
            SUM(t.bytesOutScreenOff) AS bytesOutScreenOff, SUM(t.connections) AS connections,
            SUM(t.trackerConnections) AS trackerConnections, SUM(t.aiConnections) AS aiConnections,
            SUM(t.cleartextConnections) AS cleartextConnections, SUM(t.blockedConnections) AS blockedConnections
        FROM traffic_hourly t
        JOIN apps a ON a.id = t.appId
        WHERE t.hourStart >= :since
        GROUP BY t.appId
        """
    )
    fun observeAppTraffic(since: Long): Flow<List<AppTrafficRow>>

    @Query(
        """
        SELECT t.appId, a.uid, a.packageName, a.label, a.isSystem,
            SUM(t.bytesOut) AS bytesOut, SUM(t.bytesIn) AS bytesIn,
            SUM(t.bytesOutScreenOff) AS bytesOutScreenOff, SUM(t.connections) AS connections,
            SUM(t.trackerConnections) AS trackerConnections, SUM(t.aiConnections) AS aiConnections,
            SUM(t.cleartextConnections) AS cleartextConnections, SUM(t.blockedConnections) AS blockedConnections
        FROM traffic_hourly t
        JOIN apps a ON a.id = t.appId
        WHERE t.hourStart >= :since
        GROUP BY t.appId
        """
    )
    suspend fun getAppTraffic(since: Long): List<AppTrafficRow>

    /** One app's totals since [since] (primary key (appId, hourStart)); null when it had no traffic. */
    @Query(
        """
        SELECT t.appId, a.uid, a.packageName, a.label, a.isSystem,
            SUM(t.bytesOut) AS bytesOut, SUM(t.bytesIn) AS bytesIn,
            SUM(t.bytesOutScreenOff) AS bytesOutScreenOff, SUM(t.connections) AS connections,
            SUM(t.trackerConnections) AS trackerConnections, SUM(t.aiConnections) AS aiConnections,
            SUM(t.cleartextConnections) AS cleartextConnections, SUM(t.blockedConnections) AS blockedConnections
        FROM traffic_hourly t
        JOIN apps a ON a.id = t.appId
        WHERE t.appId = :appId AND t.hourStart >= :since
        GROUP BY t.appId
        """
    )
    fun observeAppTrafficFor(appId: Long, since: Long): Flow<AppTrafficRow?>

    /** Per-app, per-hour upload volume since [since], for baselines (hourStart index). */
    @Query("SELECT appId, hourStart, bytesOut FROM traffic_hourly WHERE hourStart >= :since")
    suspend fun getHourlyUploads(since: Long): List<AppHourlyUploadRow>

    @Query("DELETE FROM traffic_hourly WHERE hourStart < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long): Int

    @Query("DELETE FROM traffic_hourly")
    suspend fun deleteAll()
}

data class AppHourlyUploadRow(
    val appId: Long,
    val hourStart: Long,
    val bytesOut: Long,
)

// ── Daily domain traffic ─────────────────────────────────────────────────────

@Dao
interface DomainDailyDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(row: DomainDailyEntity): Long

    @Query(
        """
        UPDATE domain_daily SET bytesOut = bytesOut + :bytesOut, bytesIn = bytesIn + :bytesIn,
            connections = connections + :connections,
            cleartextConnections = cleartextConnections + :cleartextConnections,
            blockedConnections = blockedConnections + :blockedConnections,
            lastSeen = MAX(lastSeen, :lastSeen)
        WHERE domainId = :domainId AND appId = :appId AND dayStart = :dayStart
        """
    )
    suspend fun increment(
        domainId: Long,
        appId: Long,
        dayStart: Long,
        bytesOut: Long,
        bytesIn: Long,
        connections: Int,
        cleartextConnections: Int,
        blockedConnections: Int,
        lastSeen: Long,
    ): Int

    /** Adds [delta] to the row for its (domainId, appId, dayStart), creating the row when needed. */
    @Transaction
    suspend fun add(delta: DomainDailyEntity) {
        val updated = increment(
            domainId = delta.domainId,
            appId = delta.appId,
            dayStart = delta.dayStart,
            bytesOut = delta.bytesOut,
            bytesIn = delta.bytesIn,
            connections = delta.connections,
            cleartextConnections = delta.cleartextConnections,
            blockedConnections = delta.blockedConnections,
            lastSeen = delta.lastSeen,
        )
        if (updated == 0) insertIgnore(delta)
    }

    /** Domains by total traffic since [since] (dayStart index). */
    @Query(
        """
        SELECT dd.domainId, d.name, d.category, d.organization, d.service,
            SUM(dd.bytesOut) AS bytesOut, SUM(dd.bytesIn) AS bytesIn, SUM(dd.connections) AS connections,
            SUM(dd.cleartextConnections) AS cleartextConnections, COUNT(DISTINCT dd.appId) AS apps,
            MAX(dd.lastSeen) AS lastSeen
        FROM domain_daily dd
        JOIN domains d ON d.id = dd.domainId
        WHERE dd.dayStart >= :since
        GROUP BY dd.domainId
        ORDER BY SUM(dd.bytesOut) + SUM(dd.bytesIn) DESC
        LIMIT :limit
        """
    )
    fun observeTopDomains(since: Long, limit: Int): Flow<List<DomainUsageRow>>

    /** Domains of the given categories by connection count since [since]. */
    @Query(
        """
        SELECT dd.domainId, d.name, d.category, d.organization, d.service,
            SUM(dd.bytesOut) AS bytesOut, SUM(dd.bytesIn) AS bytesIn, SUM(dd.connections) AS connections,
            SUM(dd.cleartextConnections) AS cleartextConnections, COUNT(DISTINCT dd.appId) AS apps,
            MAX(dd.lastSeen) AS lastSeen
        FROM domain_daily dd
        JOIN domains d ON d.id = dd.domainId
        WHERE dd.dayStart >= :since AND d.category IN (:categoryNames)
        GROUP BY dd.domainId
        ORDER BY SUM(dd.connections) DESC, MAX(dd.lastSeen) DESC
        LIMIT :limit
        """
    )
    fun observeDomainsByCategory(since: Long, categoryNames: List<String>, limit: Int): Flow<List<DomainUsageRow>>

    /** Domains reached over cleartext since [since]. */
    @Query(
        """
        SELECT dd.domainId, d.name, d.category, d.organization, d.service,
            SUM(dd.bytesOut) AS bytesOut, SUM(dd.bytesIn) AS bytesIn, SUM(dd.connections) AS connections,
            SUM(dd.cleartextConnections) AS cleartextConnections, COUNT(DISTINCT dd.appId) AS apps,
            MAX(dd.lastSeen) AS lastSeen
        FROM domain_daily dd
        JOIN domains d ON d.id = dd.domainId
        WHERE dd.dayStart >= :since
        GROUP BY dd.domainId
        HAVING SUM(dd.cleartextConnections) > 0
        ORDER BY SUM(dd.cleartextConnections) DESC, MAX(dd.lastSeen) DESC
        LIMIT :limit
        """
    )
    fun observeCleartextDomains(since: Long, limit: Int): Flow<List<DomainUsageRow>>

    /** Domains contacted by one app since [since] (index appId, dayStart). */
    @Query(
        """
        SELECT dd.domainId, d.name, d.category, d.organization, d.service,
            SUM(dd.bytesOut) AS bytesOut, SUM(dd.bytesIn) AS bytesIn, SUM(dd.connections) AS connections,
            SUM(dd.cleartextConnections) AS cleartextConnections, COUNT(DISTINCT dd.appId) AS apps,
            MAX(dd.lastSeen) AS lastSeen
        FROM domain_daily dd
        JOIN domains d ON d.id = dd.domainId
        WHERE dd.appId = :appId AND dd.dayStart >= :since
        GROUP BY dd.domainId
        ORDER BY SUM(dd.connections) DESC, MAX(dd.lastSeen) DESC
        LIMIT :limit
        """
    )
    fun observeAppDomains(appId: Long, since: Long, limit: Int): Flow<List<DomainUsageRow>>

    /** Distinct domains, tracker domains and AI domains per app since [since]. */
    @Query(
        """
        SELECT dd.appId,
            COUNT(DISTINCT dd.domainId) AS domains,
            COUNT(DISTINCT CASE WHEN d.category IN ('ADVERTISING', 'ANALYTICS') THEN dd.domainId END) AS trackerDomains,
            COUNT(DISTINCT CASE WHEN d.category = 'AI' THEN dd.domainId END) AS aiDomains
        FROM domain_daily dd
        JOIN domains d ON d.id = dd.domainId
        WHERE dd.dayStart >= :since
        GROUP BY dd.appId
        """
    )
    fun observeAppDomainCounts(since: Long): Flow<List<AppDomainCountsRow>>

    @Query(
        """
        SELECT dd.appId,
            COUNT(DISTINCT dd.domainId) AS domains,
            COUNT(DISTINCT CASE WHEN d.category IN ('ADVERTISING', 'ANALYTICS') THEN dd.domainId END) AS trackerDomains,
            COUNT(DISTINCT CASE WHEN d.category = 'AI' THEN dd.domainId END) AS aiDomains
        FROM domain_daily dd
        JOIN domains d ON d.id = dd.domainId
        WHERE dd.dayStart >= :since
        GROUP BY dd.appId
        """
    )
    suspend fun getAppDomainCounts(since: Long): List<AppDomainCountsRow>

    /** One app's distinct-domain counts since [since] (index appId, dayStart). */
    @Query(
        """
        SELECT dd.appId,
            COUNT(DISTINCT dd.domainId) AS domains,
            COUNT(DISTINCT CASE WHEN d.category IN ('ADVERTISING', 'ANALYTICS') THEN dd.domainId END) AS trackerDomains,
            COUNT(DISTINCT CASE WHEN d.category = 'AI' THEN dd.domainId END) AS aiDomains
        FROM domain_daily dd
        JOIN domains d ON d.id = dd.domainId
        WHERE dd.appId = :appId AND dd.dayStart >= :since
        GROUP BY dd.appId
        """
    )
    fun observeAppDomainCountsFor(appId: Long, since: Long): Flow<AppDomainCountsRow?>

    @Query("SELECT COUNT(DISTINCT domainId) FROM domain_daily WHERE dayStart >= :since")
    fun observeDistinctDomainCount(since: Long): Flow<Int>

    /** Bytes each app sent to each AI-category domain since [since]. */
    @Query(
        """
        SELECT dd.appId, d.organization, d.service, d.name, SUM(dd.bytesOut) AS bytesOut
        FROM domain_daily dd
        JOIN domains d ON d.id = dd.domainId
        WHERE dd.dayStart >= :since AND d.category = 'AI'
        GROUP BY dd.appId, dd.domainId
        """
    )
    suspend fun getAiUploads(since: Long): List<AiUploadRow>

    /**
     * Per app: domains contacted since [recentSince] that the app had not contacted before it
     * (primary key (domainId, appId, dayStart) answers the NOT EXISTS probe).
     */
    @Query(
        """
        SELECT dd.appId AS appId, COUNT(DISTINCT dd.domainId) AS count
        FROM domain_daily dd
        WHERE dd.dayStart >= :recentSince
          AND NOT EXISTS (
              SELECT 1 FROM domain_daily old
              WHERE old.domainId = dd.domainId AND old.appId = dd.appId AND old.dayStart < :recentSince
          )
        GROUP BY dd.appId
        """
    )
    suspend fun getNewDomainCounts(recentSince: Long): List<AppCountRow>

    @Query("DELETE FROM domain_daily WHERE dayStart < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long): Int

    @Query("DELETE FROM domain_daily")
    suspend fun deleteAll()
}

data class AppCountRow(
    val appId: Long,
    val count: Int,
)

// ── Risk snapshots ───────────────────────────────────────────────────────────

@Dao
interface RiskSnapshotDao {

    @Insert
    suspend fun insert(snapshot: RiskSnapshotEntity): Long

    /** Uses the createdAt index. */
    @Query("SELECT * FROM risk_snapshots ORDER BY createdAt DESC LIMIT 1")
    fun observeLatest(): Flow<RiskSnapshotEntity?>

    @Query("DELETE FROM risk_snapshots WHERE createdAt < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long): Int

    @Query("DELETE FROM risk_snapshots")
    suspend fun deleteAll()
}
