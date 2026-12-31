package com.netflow.predict.data.capture

import com.netflow.predict.data.policy.BlockRule
import com.netflow.predict.engine.dpi.PiiType
import com.netflow.predict.engine.intel.DomainCategory
import com.netflow.predict.ui.state.AlertType
import com.netflow.predict.ui.state.Severity

// ═════════════════════════════════════════════════════════════════════════════
//  PrivacyDetector: turns observations into a small number of meaningful alerts.
//
//  Pure Kotlin (time is passed in), driven by the recorder's single writer thread.
//  Every alert has a dedupe key that names its condition and local day, so repeated
//  detections refresh one row instead of adding new ones; cool-downs limit how often
//  a condition is re-evaluated and how often an aggregated alert is rewritten.
// ═════════════════════════════════════════════════════════════════════════════

/** App identity as alerts mention it. */
data class AlertApp(val appId: Long, val label: String)

/** Where traffic went, as known when it was observed. */
data class Destination(
    /** Hostname, or the IP literal when no name is known. */
    val name: String,
    val category: DomainCategory,
    val organization: String?,
    val service: String?,
    /** The user trusts this destination: it never causes alerts. */
    val trusted: Boolean,
)

/** How the recorder stores an [AlertCandidate]. */
enum class AlertWriteMode {
    /** Create the alert if its dedupe key is new; never touch an existing one. */
    INSERT_ONLY,
    /** Create the alert or refresh the existing row with the same dedupe key. */
    UPSERT,
}

data class AlertCandidate(
    val type: AlertType,
    val severity: Severity,
    val title: String,
    val description: String,
    val appId: Long?,
    val domain: String?,
    /** Database id of the most relevant connection, if any. */
    val connectionId: Long?,
    val dedupeKey: String,
    val timestamp: Long,
    /** Notify when this candidate creates the alert (or escalates it to HIGH). */
    val notify: Boolean,
    val mode: AlertWriteMode,
)

class DetectorResult(
    val alerts: List<AlertCandidate>,
    /** Connections (database ids) that took part in an upload burst above the user's threshold. */
    val largeUploadConnections: Set<Long>,
)

/** Thresholds; defaults follow the product rules. */
data class DetectorConfig(
    val uploadThresholdBytes: Long = 5L * MB,
    val windowMs: Long = 5 * MINUTE,
    val backgroundUploadBytes: Long = 1L * MB,
    val aiUploadBytes: Long = 256L * KB,
    val largeUploadCooldownMs: Long = 15 * MINUTE,
    val backgroundCooldownMs: Long = 60 * MINUTE,
    val aiCooldownMs: Long = 30 * MINUTE,
    val trackerDigestMinDomains: Int = 5,
    /** Minimum time between rewrites of one aggregated alert. */
    val aggregateUpdateIntervalMs: Long = MINUTE,
) {
    companion object {
        const val KB = 1_024L
        const val MB = 1_024L * 1_024L
        const val MINUTE = 60_000L
    }
}

class PrivacyDetector(config: DetectorConfig = DetectorConfig()) {

    var config: DetectorConfig = config

    // ── State ────────────────────────────────────────────────────────────────

    private class Upload(
        val time: Long,
        val connectionId: Long,
        val bytes: Long,
        val destination: Destination,
        val screenOn: Boolean,
    )

    private class AppWindow(val app: AlertApp) {
        val uploads = ArrayDeque<Upload>()
        val background = ArrayDeque<Upload>()
    }

    private class AiWindow(val app: AlertApp, val destination: Destination) {
        val uploads = ArrayDeque<Upload>()
    }

    /** Per-day running state of an aggregated alert. */
    private class Aggregate {
        var count = 0
        var bytes = 0L
        var severity = Severity.INFO
        var dirty = false
        var lastWritten = Long.MIN_VALUE
        var connectionId: Long? = null
        var app: AlertApp? = null
        var domain: String? = null
        val names = LinkedHashSet<String>()
        val labels = LinkedHashSet<String>()
        val types = LinkedHashSet<PiiType>()
        val rules = LinkedHashMap<BlockRule, Int>()
        var lookups = 0
        var detail: String? = null
    }

    private val appWindows = HashMap<Long, AppWindow>()
    private val aiWindows = HashMap<String, AiWindow>()
    private val cooldowns = HashMap<String, Long>()
    private val aggregates = HashMap<String, Aggregate>()
    private val emittedOnce = HashSet<String>()
    private val pending = ArrayList<AlertCandidate>()
    private var currentDay = Long.MIN_VALUE

    // ── Observations ─────────────────────────────────────────────────────────

    /** [bytes] were sent on connection [connectionId] at [time]. */
    fun onUpload(
        time: Long,
        app: AlertApp,
        connectionId: Long,
        bytes: Long,
        destination: Destination,
        screenOn: Boolean,
    ) {
        if (bytes <= 0 || destination.trusted) return
        val upload = Upload(time, connectionId, bytes, destination, screenOn)
        val window = appWindows.getOrPut(app.appId) { AppWindow(app) }
        window.uploads.addLast(upload)
        if (!screenOn) window.background.addLast(upload)
        if (destination.category == DomainCategory.AI) {
            val key = "${app.appId}|${serviceKey(destination)}"
            aiWindows.getOrPut(key) { AiWindow(app, destination) }.uploads.addLast(upload)
        }
    }

    /** A connection's destination is settled; [cleartext] means plain HTTP, [dnsBypass] its own resolver. */
    fun onConnection(
        time: Long,
        day: Long,
        app: AlertApp,
        connectionId: Long,
        destination: Destination,
        cleartext: Boolean,
        dnsBypass: Boolean,
    ) {
        rollDay(day)
        if (destination.trusted) return
        if (cleartext) {
            emitOnce(key = "CLEARTEXT_TRAFFIC:${app.appId}:${destination.name}:$day") { key ->
                AlertCandidate(
                    type = AlertType.CLEARTEXT_TRAFFIC,
                    severity = Severity.LOW,
                    title = "Unencrypted connection by ${app.label}",
                    description = "${app.label} connected to ${destination.name} over plain HTTP. " +
                        "Anyone on the network path can read or change this traffic.",
                    appId = app.appId,
                    domain = destination.name,
                    connectionId = connectionId,
                    dedupeKey = key,
                    timestamp = time,
                    notify = false,
                    mode = AlertWriteMode.INSERT_ONLY,
                )
            }
        }
        if (dnsBypass) onDnsBypass(time = time, day = day, app = app, server = destination.name)
        if (destination.category.isTracker) {
            val aggregate = aggregate("TRACKER_ACTIVITY:${app.appId}:$day", app)
            if (aggregate.names.add(destination.name)) {
                TextFormat.serviceName(destination.service, destination.organization)?.let(aggregate.labels::add)
                if (aggregate.names.size >= config.trackerDigestMinDomains) aggregate.dirty = true
            }
        }
    }

    /** The app sent DNS to [server] directly instead of the system resolver. */
    fun onDnsBypass(time: Long, day: Long, app: AlertApp, server: String) {
        rollDay(day)
        emitOnce(key = "DNS_BYPASS:${app.appId}:$day") { key ->
            AlertCandidate(
                type = AlertType.DNS_BYPASS,
                severity = Severity.LOW,
                title = "${app.label} uses its own DNS resolver",
                description = "${app.label} looked up names through $server instead of the system resolver. " +
                    "NetFlow still sees its connections, but may not learn every name they use.",
                appId = app.appId,
                domain = server,
                connectionId = null,
                dedupeKey = key,
                timestamp = time,
                notify = false,
                mode = AlertWriteMode.INSERT_ONLY,
            )
        }
    }

    /** Personal data of [types] was seen in a cleartext request to [destination]. */
    fun onPersonalData(
        time: Long,
        day: Long,
        app: AlertApp,
        connectionId: Long,
        destination: Destination,
        types: Collection<PiiType>,
    ) {
        rollDay(day)
        if (destination.trusted || types.isEmpty()) return
        val aggregate = aggregate("PII_LEAK:${app.appId}:${destination.name}:$day", app)
        val before = aggregate.types.size
        aggregate.types.addAll(types)
        aggregate.domain = destination.name
        aggregate.connectionId = aggregate.connectionId ?: connectionId
        if (aggregate.types.size != before) aggregate.dirty = true
    }

    /** A user rule blocked a connection or, with [isLookup], a DNS lookup. */
    fun onBlocked(time: Long, day: Long, app: AlertApp, rule: BlockRule, isLookup: Boolean) {
        rollDay(day)
        val aggregate = aggregate("BLOCKED:${app.appId}:$day", app)
        if (isLookup) aggregate.lookups++ else aggregate.rules[rule] = (aggregate.rules[rule] ?: 0) + 1
        aggregate.dirty = true
    }

    // ── Evaluation ───────────────────────────────────────────────────────────

    /** Emits alerts for everything observed so far. Call once per batch. */
    fun evaluate(now: Long, day: Long): DetectorResult {
        rollDay(day)
        val largeUploads = HashSet<Long>()
        val firedLarge = HashSet<Long>()
        evaluateLargeUploads(now, day, largeUploads, firedLarge)
        evaluateBackgroundUploads(now, day, firedLarge)
        evaluateAiUploads(now, day)
        flushAggregates(now, day)
        val alerts = ArrayList(pending)
        pending.clear()
        return DetectorResult(alerts, largeUploads)
    }

    private fun evaluateLargeUploads(now: Long, day: Long, largeUploads: MutableSet<Long>, fired: MutableSet<Long>) {
        val iterator = appWindows.values.iterator()
        while (iterator.hasNext()) {
            val window = iterator.next()
            evict(window.uploads, now)
            evict(window.background, now)
            if (window.uploads.isEmpty() && window.background.isEmpty()) {
                iterator.remove()
                continue
            }
            val total = window.uploads.sumOf { it.bytes }
            if (total < config.uploadThresholdBytes) continue
            val cooldownKey = "LARGE_UPLOAD:${window.app.appId}"
            if (coolingDown(cooldownKey, now, config.largeUploadCooldownMs)) continue

            val byConnection = window.uploads.groupBy { it.connectionId }.mapValues { (_, list) -> list.sumOf { it.bytes } }
            val top = window.uploads.groupBy { it.destination.name }
                .maxByOrNull { (_, list) -> list.sumOf { it.bytes } }?.value?.first()?.destination
            val riskyBytes = window.uploads.filter { it.destination.category.isRiskyUploadTarget() }.sumOf { it.bytes }
            val screenOffBytes = window.uploads.filter { !it.screenOn }.sumOf { it.bytes }
            val severity = if (riskyBytes * 2 > total || screenOffBytes * 2 > total) Severity.HIGH else Severity.MEDIUM
            val minShare = maxOf(256 * DetectorConfig.KB, total / 10)
            byConnection.filterValues { it >= minShare }.keys.forEach(largeUploads::add)
            val topConnection = byConnection.maxByOrNull { it.value }?.key

            val aggregate = aggregate("LARGE_UPLOAD:${window.app.appId}:$day", window.app)
            aggregate.count++
            aggregate.bytes += total
            aggregate.connectionId = topConnection
            aggregate.domain = top?.name
            val escalated = severity == Severity.HIGH && aggregate.severity != Severity.HIGH
            aggregate.severity = maxOf(aggregate.severity, severity)
            val where = top?.let { " to ${describe(it)}" }.orEmpty()
            val summary = if (aggregate.count > 1) {
                " Today: ${aggregate.count} large uploads, ${TextFormat.bytes(aggregate.bytes)} in total."
            } else {
                ""
            }
            pending += AlertCandidate(
                type = AlertType.LARGE_UPLOAD,
                severity = aggregate.severity,
                title = "Large upload by ${window.app.label}",
                description = "${window.app.label} sent ${TextFormat.bytes(total)} within " +
                    "${config.windowMs / DetectorConfig.MINUTE} minutes$where.$summary",
                appId = window.app.appId,
                domain = top?.name,
                connectionId = topConnection,
                dedupeKey = "LARGE_UPLOAD:${window.app.appId}:$day",
                timestamp = now,
                notify = aggregate.severity == Severity.HIGH && (aggregate.count == 1 || escalated),
                mode = AlertWriteMode.UPSERT,
            )
            cooldowns[cooldownKey] = now
            fired += window.app.appId
            window.uploads.clear()
            window.background.clear()
        }
    }

    private fun evaluateBackgroundUploads(now: Long, day: Long, firedLarge: Set<Long>) {
        for (window in appWindows.values) {
            if (window.background.isEmpty()) continue
            if (window.app.appId in firedLarge) {
                window.background.clear()
                continue
            }
            val total = window.background.sumOf { it.bytes }
            if (total < config.backgroundUploadBytes) continue
            val cooldownKey = "BACKGROUND_UPLOAD:${window.app.appId}"
            if (coolingDown(cooldownKey, now, config.backgroundCooldownMs)) continue
            val top = window.background.groupBy { it.destination.name }
                .maxByOrNull { (_, list) -> list.sumOf { it.bytes } }?.value?.first()
            val aggregate = aggregate("BACKGROUND_UPLOAD:${window.app.appId}:$day", window.app)
            aggregate.count++
            aggregate.bytes += total
            val summary = if (aggregate.count > 1) {
                " Today: ${TextFormat.bytes(aggregate.bytes)} sent in the background."
            } else {
                ""
            }
            pending += AlertCandidate(
                type = AlertType.BACKGROUND_UPLOAD,
                severity = Severity.MEDIUM,
                title = "Background upload by ${window.app.label}",
                description = "${window.app.label} sent ${TextFormat.bytes(total)} while the screen was off" +
                    top?.destination?.let { ", mostly to ${describe(it)}" }.orEmpty() + ".$summary",
                appId = window.app.appId,
                domain = top?.destination?.name,
                connectionId = top?.connectionId,
                dedupeKey = "BACKGROUND_UPLOAD:${window.app.appId}:$day",
                timestamp = now,
                notify = false,
                mode = AlertWriteMode.UPSERT,
            )
            cooldowns[cooldownKey] = now
            window.background.clear()
        }
    }

    private fun evaluateAiUploads(now: Long, day: Long) {
        val iterator = aiWindows.entries.iterator()
        while (iterator.hasNext()) {
            val (key, window) = iterator.next()
            evict(window.uploads, now)
            if (window.uploads.isEmpty()) {
                iterator.remove()
                continue
            }
            val total = window.uploads.sumOf { it.bytes }
            if (total < config.aiUploadBytes) continue
            val cooldownKey = "AI_UPLOAD:$key"
            if (coolingDown(cooldownKey, now, config.aiCooldownMs)) continue
            val service = TextFormat.serviceName(window.destination.service, window.destination.organization)
                ?: window.destination.name
            val dedupeKey = "AI_UPLOAD:${window.app.appId}:${serviceKey(window.destination)}:$day"
            val aggregate = aggregate(dedupeKey, window.app)
            aggregate.count++
            aggregate.bytes += total
            val summary = if (aggregate.count > 1) " Today: ${TextFormat.bytes(aggregate.bytes)} in total." else ""
            pending += AlertCandidate(
                type = AlertType.AI_UPLOAD,
                severity = Severity.MEDIUM,
                title = "${window.app.label} sent data to ${window.destination.service ?: window.destination.organization ?: "an AI service"}",
                description = "${window.app.label} sent ${TextFormat.bytes(total)} to $service, a generative-AI " +
                    "service, within ${config.windowMs / DetectorConfig.MINUTE} minutes.$summary",
                appId = window.app.appId,
                domain = window.destination.name,
                connectionId = window.uploads.maxByOrNull { it.bytes }?.connectionId,
                dedupeKey = dedupeKey,
                timestamp = now,
                notify = aggregate.count == 1,
                mode = AlertWriteMode.UPSERT,
            )
            cooldowns[cooldownKey] = now
            window.uploads.clear()
        }
    }

    /** Writes aggregated alerts (PII, trackers, blocks) that changed, at most once per update interval. */
    private fun flushAggregates(now: Long, day: Long) {
        for ((key, aggregate) in aggregates) {
            if (!aggregate.dirty || !key.endsWith(":$day")) continue
            val first = aggregate.lastWritten == Long.MIN_VALUE
            if (!first && now - aggregate.lastWritten < config.aggregateUpdateIntervalMs) continue
            val app = aggregate.app ?: continue
            val candidate = when {
                key.startsWith("PII_LEAK:") -> piiCandidate(key, aggregate, app, now, first)
                key.startsWith("TRACKER_ACTIVITY:") -> trackerCandidate(key, aggregate, app, now)
                key.startsWith("BLOCKED:") -> blockedCandidate(key, aggregate, app, now)
                else -> null
            } ?: continue
            pending += candidate
            aggregate.dirty = false
            aggregate.lastWritten = now
        }
    }

    private fun piiCandidate(key: String, aggregate: Aggregate, app: AlertApp, now: Long, first: Boolean): AlertCandidate {
        val labels = aggregate.types.map { TextFormat.piiLabel(it).lowercase() }
        val host = aggregate.domain.orEmpty()
        return AlertCandidate(
            type = AlertType.PII_LEAK,
            severity = Severity.HIGH,
            title = "${app.label} sent personal data unencrypted",
            description = "${app.label} sent ${TextFormat.joinList(labels)} to $host without encryption. " +
                "Anyone on the network path could read it.",
            appId = app.appId,
            domain = host,
            connectionId = aggregate.connectionId,
            dedupeKey = key,
            timestamp = now,
            notify = first,
            mode = AlertWriteMode.UPSERT,
        )
    }

    private fun trackerCandidate(key: String, aggregate: Aggregate, app: AlertApp, now: Long): AlertCandidate? {
        val count = aggregate.names.size
        if (count < config.trackerDigestMinDomains) return null
        val examples = aggregate.labels.take(3)
        return AlertCandidate(
            type = AlertType.TRACKER_ACTIVITY,
            severity = Severity.INFO,
            title = "${app.label} contacted $count tracker domains today",
            description = buildString {
                append(app.label).append(" connected to ").append(count).append(" advertising or analytics domains today")
                if (examples.isNotEmpty()) append(", including ").append(TextFormat.joinList(examples))
                append('.')
            },
            appId = app.appId,
            domain = null,
            connectionId = null,
            dedupeKey = key,
            timestamp = now,
            notify = false,
            mode = AlertWriteMode.UPSERT,
        )
    }

    private fun blockedCandidate(key: String, aggregate: Aggregate, app: AlertApp, now: Long): AlertCandidate {
        val connections = aggregate.rules.values.sum()
        val parts = buildList {
            if (connections > 0) add(plural(connections, "connection"))
            if (aggregate.lookups > 0) add(plural(aggregate.lookups, "DNS lookup"))
        }
        val rules = aggregate.rules.keys.map(::ruleLabel)
        return AlertCandidate(
            type = AlertType.BLOCKED,
            severity = Severity.INFO,
            title = "Blocked ${TextFormat.joinList(parts)} from ${app.label}",
            description = "Your rules stopped ${TextFormat.joinList(parts)} by ${app.label} today" +
                (if (rules.isNotEmpty()) " (${TextFormat.joinList(rules)})." else "."),
            appId = app.appId,
            domain = null,
            connectionId = null,
            dedupeKey = key,
            timestamp = now,
            notify = false,
            mode = AlertWriteMode.UPSERT,
        )
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private inline fun emitOnce(key: String, build: (String) -> AlertCandidate) {
        if (emittedOnce.add(key)) pending += build(key)
    }

    private fun aggregate(key: String, app: AlertApp): Aggregate =
        aggregates.getOrPut(key) { Aggregate() }.also { it.app = app }

    private fun coolingDown(key: String, now: Long, cooldownMs: Long): Boolean {
        val last = cooldowns[key] ?: return false
        return now - last < cooldownMs
    }

    private fun evict(queue: ArrayDeque<Upload>, now: Long) {
        val oldest = now - config.windowMs
        while (queue.isNotEmpty() && queue.first().time < oldest) queue.removeFirst()
    }

    /** Daily state is dropped when the local day changes; windows and cool-downs carry over. */
    private fun rollDay(day: Long) {
        if (day == currentDay) return
        if (day < currentDay) return
        currentDay = day
        aggregates.clear()
        emittedOnce.clear()
    }

    private fun DomainCategory.isRiskyUploadTarget(): Boolean =
        this == DomainCategory.UNKNOWN || this == DomainCategory.AI || isTracker

    private fun serviceKey(destination: Destination): String =
        destination.service ?: destination.organization ?: destination.name

    /** "upload.example.com (Firebase Storage)" or just the name. */
    private fun describe(destination: Destination): String =
        (destination.service ?: destination.organization)?.let { "${destination.name} ($it)" } ?: destination.name

    private fun plural(count: Int, noun: String): String = if (count == 1) "1 $noun" else "$count ${noun}s"

    private fun ruleLabel(rule: BlockRule): String = when (rule) {
        BlockRule.APP_BLOCKED -> "block all access"
        BlockRule.DOMAIN_BLOCKED -> "blocked domains"
        BlockRule.TRACKER_BLOCKED -> "block trackers"
        BlockRule.SCREEN_OFF -> "block when screen is off"
    }
}
