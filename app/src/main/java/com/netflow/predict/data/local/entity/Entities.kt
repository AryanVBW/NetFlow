package com.netflow.predict.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.netflow.predict.engine.AppProtocol
import com.netflow.predict.engine.ConnectionState
import com.netflow.predict.engine.NetworkType
import com.netflow.predict.engine.Transport
import com.netflow.predict.engine.intel.DomainCategory
import com.netflow.predict.ui.state.AlertType
import com.netflow.predict.ui.state.RiskLevel
import com.netflow.predict.ui.state.Severity

// ═════════════════════════════════════════════════════════════════════════════
//  Room schema (database version 2). Every query in Daos.kt is backed by one of
//  the indices declared here. Times are epoch milliseconds; hour and day buckets
//  start at the local-time hour / midnight in which the traffic was observed.
// ═════════════════════════════════════════════════════════════════════════════

// ── Apps ─────────────────────────────────────────────────────────────────────

/**
 * One row per UID that produced traffic. Shared UIDs are represented by one package;
 * system UIDs without a package use pseudo-packages such as `android.uid.1000`.
 * Also stores the user's per-app rules and the latest risk assessment.
 */
@Entity(
    tableName = "apps",
    indices = [
        Index(value = ["packageName"], unique = true),
        Index(value = ["uid"]),
        Index(value = ["riskLevel", "riskScore"]),
    ],
)
data class AppEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uid: Int,
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
    val firstSeen: Long,
    val lastSeen: Long,
    val blockAll: Boolean = false,
    val blockTrackers: Boolean = false,
    val blockWhenScreenOff: Boolean = false,
    val allowOnWifi: Boolean = false,
    val riskLevel: RiskLevel = RiskLevel.UNKNOWN,
    val riskScore: Int = 0,
    /** Newline-separated, human-readable reasons behind [riskScore]. */
    val riskReasons: String = "",
    val riskUpdatedAt: Long = 0,
)

// ── Domains ──────────────────────────────────────────────────────────────────

/** A hostname (or an IP literal for connections without one) with its classification and user decisions. */
@Entity(
    tableName = "domains",
    indices = [
        Index(value = ["name"], unique = true),
        Index(value = ["isBlocked"]),
        Index(value = ["isTrusted"]),
    ],
)
data class DomainEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val category: DomainCategory,
    val organization: String?,
    val service: String?,
    val firstSeen: Long,
    val lastSeen: Long,
    val isBlocked: Boolean = false,
    val isTrusted: Boolean = false,
)

// ── Connections ──────────────────────────────────────────────────────────────

/**
 * One row per engine connection (TCP session or UDP flow). [flags] is a bitmask of
 * `ConnectionFlag` ordinals plus internal bits (see `ConnectionFlags`).
 *
 * Index `(startTime, flags, domainId)` serves the newest-first Activity list: every filter
 * except the app filter is evaluated on the index alone, without touching table rows.
 */
@Entity(
    tableName = "connections",
    indices = [
        Index(value = ["startTime", "flags", "domainId"]),
        Index(value = ["appId", "startTime"]),
        Index(value = ["domainId"]),
        Index(value = ["endTime"]),
    ],
)
data class ConnectionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val appId: Long,
    val uid: Int,
    val domainId: Long?,
    /** Best known destination name: SNI, then HTTP Host, then DNS. */
    val host: String?,
    val dstIp: String,
    val dstPort: Int,
    val srcPort: Int,
    val transport: Transport,
    val appProtocol: AppProtocol,
    val ipVersion: Int,
    val sni: String?,
    val dnsName: String?,
    val httpHost: String?,
    val alpn: List<String>,
    val tlsVersion: String?,
    val hasEch: Boolean,
    val category: DomainCategory,
    val startTime: Long,
    val lastActivity: Long,
    val endTime: Long?,
    val bytesOut: Long,
    val bytesIn: Long,
    val packetsOut: Long,
    val packetsIn: Long,
    val state: ConnectionState,
    val closeReason: String?,
    val screenOnAtStart: Boolean,
    val networkType: NetworkType,
    val flags: Int,
)

// ── DNS queries ──────────────────────────────────────────────────────────────

@Entity(
    tableName = "dns_queries",
    indices = [
        Index(value = ["timestamp"]),
        Index(value = ["appId", "timestamp"]),
    ],
)
data class DnsQueryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    val appId: Long,
    val uid: Int,
    val domain: String,
    val queryType: String,
    val responseCode: String?,
    val answers: List<String>,
    val cnames: List<String>,
    val ttlSeconds: Int?,
    val latencyMs: Long?,
    val blocked: Boolean,
    val server: String,
    val viaVirtualDns: Boolean,
    val category: DomainCategory,
)

// ── Cleartext HTTP requests ──────────────────────────────────────────────────

/**
 * A cleartext HTTP request. [path] is stored with query values and personal-looking path
 * segments masked; [findings] is a JSON array of redacted PII samples (see `PiiFindingCodec`).
 */
@Entity(
    tableName = "http_requests",
    foreignKeys = [
        ForeignKey(
            entity = ConnectionEntity::class,
            parentColumns = ["id"],
            childColumns = ["connectionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["connectionId"]),
        Index(value = ["timestamp"]),
        Index(value = ["appId", "timestamp"]),
    ],
)
data class HttpRequestEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val connectionId: Long,
    val appId: Long,
    val timestamp: Long,
    val method: String,
    val host: String?,
    val path: String,
    val userAgent: String?,
    val contentType: String?,
    val contentLength: Long?,
    val findingCount: Int,
    val findings: String,
)

// ── Alerts ───────────────────────────────────────────────────────────────────

/** A privacy alert. [dedupeKey] identifies the condition so repeated detections update one row. */
@Entity(
    tableName = "alerts",
    foreignKeys = [
        ForeignKey(
            entity = ConnectionEntity::class,
            parentColumns = ["id"],
            childColumns = ["connectionId"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["dedupeKey"], unique = true),
        Index(value = ["isDismissed", "createdAt"]),
        Index(value = ["appId", "createdAt"]),
        Index(value = ["connectionId"]),
        Index(value = ["createdAt"]),
    ],
)
data class AlertEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val type: AlertType,
    val severity: Severity,
    val title: String,
    val description: String,
    val appId: Long?,
    val domain: String?,
    val connectionId: Long?,
    val createdAt: Long,
    val isRead: Boolean = false,
    val isDismissed: Boolean = false,
    val dedupeKey: String,
)

// ── Aggregates (maintained incrementally by the recorder) ───────────────────

/** Per-app traffic per local hour. Dashboards read these instead of scanning connections. */
@Entity(
    tableName = "traffic_hourly",
    primaryKeys = ["appId", "hourStart"],
    indices = [Index(value = ["hourStart"])],
)
data class TrafficHourlyEntity(
    val appId: Long,
    val hourStart: Long,
    val bytesOut: Long = 0,
    val bytesIn: Long = 0,
    /** Bytes sent while the screen was off. */
    val bytesOutScreenOff: Long = 0,
    val connections: Int = 0,
    val trackerConnections: Int = 0,
    val aiConnections: Int = 0,
    val cleartextConnections: Int = 0,
    val blockedConnections: Int = 0,
    val dnsQueries: Int = 0,
)

/** Per-(domain, app) traffic per local day. */
@Entity(
    tableName = "domain_daily",
    primaryKeys = ["domainId", "appId", "dayStart"],
    indices = [
        Index(value = ["dayStart"]),
        Index(value = ["appId", "dayStart"]),
    ],
)
data class DomainDailyEntity(
    val domainId: Long,
    val appId: Long,
    val dayStart: Long,
    val bytesOut: Long = 0,
    val bytesIn: Long = 0,
    val connections: Int = 0,
    val cleartextConnections: Int = 0,
    val blockedConnections: Int = 0,
    val lastSeen: Long = 0,
)

/** Device-wide risk assessment written by the prediction worker. */
@Entity(
    tableName = "risk_snapshots",
    indices = [Index(value = ["createdAt"])],
)
data class RiskSnapshotEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val createdAt: Long,
    val score: Int,
    val level: RiskLevel,
    val headline: String,
    val appsAtRisk: Int,
)

// ── Query results ────────────────────────────────────────────────────────────

/** One Activity-list row: a connection joined with its app and domain. */
data class ConnectionListRow(
    val id: Long,
    val appId: Long,
    val uid: Int,
    val packageName: String?,
    val appLabel: String?,
    val appIsSystem: Boolean?,
    val host: String?,
    val dstIp: String,
    val dstPort: Int,
    val transport: Transport,
    val appProtocol: AppProtocol,
    val tlsVersion: String?,
    val category: DomainCategory,
    val organization: String?,
    val startTime: Long,
    val endTime: Long?,
    val bytesOut: Long,
    val bytesIn: Long,
    val flags: Int,
)

/** A connection with everything the detail screen shows about its app and domain. */
data class ConnectionDetailRow(
    @Embedded val connection: ConnectionEntity,
    val packageName: String?,
    val appLabel: String?,
    val appIsSystem: Boolean?,
    val domainName: String?,
    val organization: String?,
    val service: String?,
    @ColumnInfo(name = "domainBlocked") val domainBlocked: Boolean?,
    @ColumnInfo(name = "domainTrusted") val domainTrusted: Boolean?,
)

/** One DNS-list row: a query joined with its app. */
data class DnsListRow(
    val id: Long,
    val appId: Long,
    val uid: Int,
    val packageName: String?,
    val appLabel: String?,
    val appIsSystem: Boolean?,
    val domain: String,
    val queryType: String,
    val responseCode: String?,
    val answers: List<String>,
    val timestamp: Long,
    val latencyMs: Long?,
    val blocked: Boolean,
    val category: DomainCategory,
)

/** An alert joined with its app. */
data class AlertRow(
    @Embedded val alert: AlertEntity,
    val appUid: Int?,
    val packageName: String?,
    val appLabel: String?,
    val appIsSystem: Boolean?,
)

/** Sum of the hourly aggregates over a period. */
data class TrafficTotalsRow(
    val bytesOut: Long,
    val bytesIn: Long,
    val bytesOutScreenOff: Long,
    val connections: Int,
    val trackerConnections: Int,
    val aiConnections: Int,
    val cleartextConnections: Int,
    val blockedConnections: Int,
    val dnsQueries: Int,
    val apps: Int,
)

data class HourlyBytesRow(
    val hourStart: Long,
    val bytesOut: Long,
    val bytesIn: Long,
)

/** Per-app totals over a period, joined with the app. */
data class AppTrafficRow(
    val appId: Long,
    val uid: Int,
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
    val bytesOut: Long,
    val bytesIn: Long,
    val bytesOutScreenOff: Long,
    val connections: Int,
    val trackerConnections: Int,
    val aiConnections: Int,
    val cleartextConnections: Int,
    val blockedConnections: Int,
)

/** Per-app distinct-domain counts over a period. */
data class AppDomainCountsRow(
    val appId: Long,
    val domains: Int,
    val trackerDomains: Int,
    val aiDomains: Int,
)

/** Per-domain totals over a period, joined with the domain. */
data class DomainUsageRow(
    val domainId: Long,
    val name: String,
    val category: DomainCategory,
    val organization: String?,
    val service: String?,
    val bytesOut: Long,
    val bytesIn: Long,
    val connections: Int,
    val cleartextConnections: Int,
    val apps: Int,
    val lastSeen: Long,
)

/** Uploads to one AI service by one app over a period. */
data class AiUploadRow(
    val appId: Long,
    val organization: String?,
    val service: String?,
    val name: String,
    val bytesOut: Long,
)

/** Per-app rule columns read by the traffic policy. */
data class AppRuleRow(
    val uid: Int,
    val packageName: String,
    val blockAll: Boolean,
    val blockTrackers: Boolean,
    val blockWhenScreenOff: Boolean,
    val allowOnWifi: Boolean,
)

/** Name and user decisions for a domain the policy has to know about. */
data class DomainDecisionRow(
    val name: String,
    val isBlocked: Boolean,
    val isTrusted: Boolean,
)
