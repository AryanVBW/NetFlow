package com.netflow.predict.ui.viewmodel

import com.netflow.predict.data.capture.ConnectionFlags
import com.netflow.predict.data.capture.PiiFindingCodec
import com.netflow.predict.data.capture.TimeBuckets
import com.netflow.predict.data.local.entity.*
import com.netflow.predict.engine.ConnectionOwnerResolver
import com.netflow.predict.ui.state.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import java.time.ZoneId

// ═════════════════════════════════════════════════════════════════════════════
//  Database rows → ui/state models.
// ═════════════════════════════════════════════════════════════════════════════

internal fun appRef(uid: Int?, packageName: String?, label: String?, isSystem: Boolean?): AppRef? {
    packageName ?: return null
    return AppRef(
        uid = uid ?: ConnectionOwnerResolver.UID_UNKNOWN,
        packageName = packageName,
        label = label ?: packageName,
        isSystem = isSystem ?: false,
    )
}

internal fun AppEntity.toRef() = AppRef(uid = uid, packageName = packageName, label = label, isSystem = isSystem)

internal fun ConnectionListRow.toItem(monitoring: Boolean) = ConnectionItem(
    id = id,
    app = appRef(uid, packageName, appLabel, appIsSystem),
    host = host,
    dstIp = dstIp,
    dstPort = dstPort,
    transport = transport.name,
    protocolLabel = Labels.protocol(appProtocol, tlsVersion, transport),
    category = category,
    organization = organization,
    startTime = startTime,
    endTime = endTime,
    bytesSent = bytesOut,
    bytesReceived = bytesIn,
    flags = ConnectionFlags.toSet(flags),
    isActive = monitoring && endTime == null,
)

internal fun ConnectionDetailRow.toItem(monitoring: Boolean): ConnectionItem {
    val c = connection
    return ConnectionItem(
        id = c.id,
        app = appRef(c.uid, packageName, appLabel, appIsSystem),
        host = c.host,
        dstIp = c.dstIp,
        dstPort = c.dstPort,
        transport = c.transport.name,
        protocolLabel = Labels.protocol(c.appProtocol, c.tlsVersion, c.transport),
        category = c.category,
        organization = organization,
        startTime = c.startTime,
        endTime = c.endTime,
        bytesSent = c.bytesOut,
        bytesReceived = c.bytesIn,
        flags = ConnectionFlags.toSet(c.flags),
        isActive = monitoring && c.endTime == null,
    )
}

internal fun DnsListRow.toItem() = DnsItem(
    id = id,
    app = appRef(uid, packageName, appLabel, appIsSystem),
    domain = domain,
    queryType = queryType,
    responseCode = responseCode,
    answers = answers,
    timestamp = timestamp,
    latencyMs = latencyMs,
    blocked = blocked,
    category = category,
)

internal fun AlertRow.toItem() = AlertItem(
    id = alert.id,
    type = alert.type,
    severity = alert.severity,
    title = alert.title,
    description = alert.description,
    app = appRef(appUid, packageName, appLabel, appIsSystem),
    domain = alert.domain,
    connectionId = alert.connectionId,
    timestamp = alert.createdAt,
    isRead = alert.isRead,
)

internal fun DomainUsageRow.toUsage() = DomainUsage(
    domain = name,
    category = category,
    organization = organization,
    bytesSent = bytesOut,
    bytesReceived = bytesIn,
    connections = connections,
    apps = apps,
    lastSeen = lastSeen,
)

internal fun AppTrafficRow.toUsage() = AppUsage(
    app = AppRef(uid = uid, packageName = packageName, label = label, isSystem = isSystem),
    bytesSent = bytesOut,
    bytesReceived = bytesIn,
    connections = connections,
)

internal fun RiskSnapshotEntity.toSummary() = RiskSummary(level = level, score = score, headline = headline, updatedAt = createdAt)

internal fun AppEntity.toRisk(): AppRisk? {
    if (riskLevel == RiskLevel.UNKNOWN && riskScore == 0) return null
    return AppRisk(
        app = toRef(),
        level = riskLevel,
        score = riskScore,
        reasons = riskReasons.split('\n').filter { it.isNotBlank() },
    )
}

internal fun AppEntity.toRules() = AppRulesState(
    blockAll = blockAll,
    blockTrackers = blockTrackers,
    blockWhenScreenOff = blockWhenScreenOff,
    allowOnWifi = allowOnWifi,
)

internal fun HttpRequestEntity.toItem() = HttpRequestItem(
    timestamp = timestamp,
    method = method,
    host = host,
    path = path,
    userAgent = userAgent,
    contentType = contentType,
    contentLength = contentLength,
    findings = PiiFindingCodec.decode(findings).map { PiiItem(type = Labels.pii(it.type), location = it.location, sample = it.sample) },
)

internal fun TrafficTotalsRow.toDailyTotals(domains: Int) = DailyTotals(
    bytesSent = bytesOut,
    bytesReceived = bytesIn,
    connections = connections,
    domains = domains,
    apps = apps,
    trackerConnections = trackerConnections,
    aiConnections = aiConnections,
    cleartextConnections = cleartextConnections,
    blockedConnections = blockedConnections,
    dnsQueries = dnsQueries,
)

/** [count] consecutive local-hour buckets ending with the current hour, oldest first. */
internal fun hourlyBuckets(rows: List<HourlyBytesRow>, nowMs: Long, zone: ZoneId, count: Int = 24): List<UsageBucket> {
    val byHour = rows.associateBy { it.hourStart }
    return (count - 1 downTo 0).map { hoursAgo ->
        val start = TimeBuckets.hourStart(nowMs = nowMs, zone = zone, hoursAgo = hoursAgo)
        val row = byHour[start]
        UsageBucket(start = start, bytesSent = row?.bytesOut ?: 0, bytesReceived = row?.bytesIn ?: 0)
    }
}

/** [count] local-day buckets ending today, oldest first, summed from hourly rows. */
internal fun dailyBuckets(rows: List<HourlyBytesRow>, nowMs: Long, zone: ZoneId, count: Int = 7): List<UsageBucket> {
    val buckets = TimeBuckets(zone)
    val byDay = rows.groupBy { buckets.dayStart(it.hourStart) }
    return (count - 1 downTo 0).map { daysAgo ->
        val start = TimeBuckets.dayStart(nowMs = nowMs, zone = zone, daysAgo = daysAgo)
        val dayRows = byDay[start].orEmpty()
        UsageBucket(start = start, bytesSent = dayRows.sumOf { it.bytesOut }, bytesReceived = dayRows.sumOf { it.bytesIn })
    }
}

// ── Time ─────────────────────────────────────────────────────────────────────

/** Emits the start of the local day [daysBack] days ago now and again after every midnight. */
internal fun localDayStarts(
    daysBack: Int = 0,
    now: () -> Long = System::currentTimeMillis,
    zone: () -> ZoneId = ZoneId::systemDefault,
): Flow<Long> = flow {
    while (true) {
        val nowMs = now()
        val z = zone()
        emit(TimeBuckets.dayStart(nowMs = nowMs, zone = z, daysAgo = daysBack))
        delay((TimeBuckets.nextDayStart(nowMs, z) - nowMs).coerceAtLeast(1_000L))
    }
}.distinctUntilChanged()

/** Emits the current time now and again at every local hour boundary. */
internal fun localHourTicks(
    now: () -> Long = System::currentTimeMillis,
    zone: () -> ZoneId = ZoneId::systemDefault,
): Flow<Long> = flow {
    while (true) {
        val nowMs = now()
        emit(nowMs)
        val nextHour = TimeBuckets.hourStart(nowMs = nowMs, zone = zone(), hoursAgo = -1)
        delay((nextHour - nowMs).coerceAtLeast(1_000L))
    }
}
