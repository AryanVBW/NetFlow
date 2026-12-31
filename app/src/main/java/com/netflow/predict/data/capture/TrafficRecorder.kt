package com.netflow.predict.data.capture

import android.util.Log
import androidx.room.withTransaction
import com.netflow.predict.data.device.AndroidDeviceContext
import com.netflow.predict.data.local.NetFlowDatabase
import com.netflow.predict.data.local.entity.*
import com.netflow.predict.data.model.PrivateDnsMode
import com.netflow.predict.data.model.UserSettings
import com.netflow.predict.data.policy.BlockRule
import com.netflow.predict.data.policy.PolicySnapshot
import com.netflow.predict.data.policy.RulesTrafficPolicy
import com.netflow.predict.data.repository.SettingsRepository
import com.netflow.predict.di.ApplicationScope
import com.netflow.predict.engine.AppProtocol
import com.netflow.predict.engine.ConnectionCheck
import com.netflow.predict.engine.ConnectionOwnerResolver
import com.netflow.predict.engine.ConnectionSnapshot
import com.netflow.predict.engine.ConnectionState
import com.netflow.predict.engine.DnsQueryEvent
import com.netflow.predict.engine.EngineConfig
import com.netflow.predict.engine.EngineStats
import com.netflow.predict.engine.HttpRequestEvent
import com.netflow.predict.engine.TrafficSink
import com.netflow.predict.engine.intel.DomainCategory
import com.netflow.predict.engine.intel.DomainIntel
import com.netflow.predict.ui.state.ConnectionFlag
import com.netflow.predict.ui.state.ThroughputPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/** Receives alerts that deserve a notification (implemented by the notification layer). */
fun interface AlertPublisher {
    suspend fun publish(alerts: List<NotifiableAlert>)
}

/**
 * Records everything the capture engine reports into the encrypted database.
 *
 * Engine side: each engine instance gets its own [TrafficSink] from [startSession]. Callbacks only
 * append to a lock-free queue (bounded by weight, dropping the oldest events with a counter) and
 * return. Stats go to a [StateFlow] for the live dashboard.
 *
 * Writer side: one coroutine drains the queue every [BATCH_INTERVAL_MS] and writes the whole batch
 * in one transaction: connection rows (insert, then update), apps and domains, DNS and HTTP rows,
 * the hourly / daily aggregates that dashboards read, connection flags, and the alerts produced by
 * [PrivacyDetector].
 *
 * Aggregates are attributed once per connection, when its destination has settled (SNI or HTTP
 * Host seen, closed, rejected, or [SETTLE_MS] old), so a name learned a moment after the first
 * snapshot is counted under the right domain and app.
 */
@Singleton
class TrafficRecorder @Inject constructor(
    private val db: NetFlowDatabase,
    private val catalog: AppCatalog,
    private val policy: RulesTrafficPolicy,
    private val device: AndroidDeviceContext,
    settingsRepository: SettingsRepository,
    private val alertStore: AlertStore,
    private val publisher: AlertPublisher,
    @ApplicationScope private val scope: CoroutineScope,
) {
    // ── Live state ───────────────────────────────────────────────────────────

    private val _stats = MutableStateFlow(EngineStats())

    /** Latest engine counters (zeroed when no engine runs). */
    val stats: StateFlow<EngineStats> = _stats.asStateFlow()

    private val _throughput = MutableStateFlow<List<ThroughputPoint>>(emptyList())

    /** Last [THROUGHPUT_SAMPLES] one-second samples, oldest first. */
    val throughput: StateFlow<List<ThroughputPoint>> = _throughput.asStateFlow()

    /** Open TCP sessions plus UDP flows of the running engine. */
    val activeConnections: StateFlow<Int> = _stats
        .map { it.activeTcp + it.activeUdp }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, 0)

    private val settings: StateFlow<UserSettings> =
        settingsRepository.settings.stateIn(scope, SharingStarted.Eagerly, UserSettings())

    // ── Queue ────────────────────────────────────────────────────────────────

    private sealed class Event(val session: Session, val weight: Int)
    private class ConnectionsEvent(session: Session, val updates: List<ConnectionSnapshot>) :
        Event(session, updates.size.coerceAtLeast(1))
    private class DnsEvent(session: Session, val event: DnsQueryEvent) : Event(session, 1)
    private class HttpEvent(session: Session, val event: HttpRequestEvent) : Event(session, 1)

    private val queue = ConcurrentLinkedQueue<Event>()
    private val queuedWeight = AtomicInteger()
    private val dropped = AtomicLong()
    private val sessions = CopyOnWriteArrayList<Session>()
    private val sessionIds = AtomicInteger()
    private val writerStarted = AtomicBoolean(false)
    private val kick = Channel<Unit>(Channel.CONFLATED)

    /** Events dropped because the writer fell behind (diagnostics). */
    val droppedEvents: Long get() = dropped.get()

    /** Sink for one engine instance. Engine ids are only unique per instance, so state is per session. */
    inner class Session internal constructor(
        val id: Int,
        internal val config: EngineConfig,
    ) : TrafficSink {
        @Volatile
        internal var ended = false
        internal var finalized = false
        internal val finished = CompletableDeferred<Unit>()
        internal val connections = HashMap<Long, Tracked>()
        internal val byRow = HashMap<Long, Tracked>()
        internal val pendingHttp = LinkedHashMap<Long, MutableList<PendingHttp>>()

        /** Byte counters of live connections whose rows were deleted by "clear all data". */
        internal val clearedBaselines = HashMap<Long, Pair<Long, Long>>()

        /** Closed connections kept briefly so late HTTP events still find their row. */
        internal val recentlyClosed = object : LinkedHashMap<Long, Tracked>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Tracked>) = size > RECENTLY_CLOSED
        }

        override fun onConnections(updates: List<ConnectionSnapshot>) {
            if (updates.isNotEmpty()) enqueue(ConnectionsEvent(this, updates.toList()))
        }

        override fun onDnsQuery(event: DnsQueryEvent) = enqueue(DnsEvent(this, event))

        override fun onHttpRequest(event: HttpRequestEvent) = enqueue(HttpEvent(this, event))

        override fun onStats(stats: EngineStats) {
            if (!ended) _stats.value = stats
        }
    }

    /** Begins recording for a new engine instance and returns the sink to hand to it. */
    fun startSession(config: EngineConfig): Session {
        ensureWriter()
        return Session(sessionIds.incrementAndGet(), config).also {
            sessions.add(it)
            kick.trySend(Unit)
        }
    }

    /**
     * Ends [session]: flushes its queued events, closes its still-open connection rows and resets the
     * live stats. Waits at most [timeoutMs] for the writer.
     */
    suspend fun endSession(session: Session, timeoutMs: Long = 5_000) {
        session.ended = true
        kick.trySend(Unit)
        withTimeoutOrNull(timeoutMs) { session.finished.await() }
        if (sessions.none { !it.ended }) {
            _stats.value = EngineStats()
            _throughput.value = emptyList()
        }
    }

    /**
     * Runs [block] (e.g. retention or "clear all data") while no batch is being written, then drops
     * cached row ids that [block] may have deleted. With [resetConnections], live connections get
     * new rows on their next snapshot and only bytes sent after the reset are counted again.
     */
    suspend fun <T> exclusive(resetConnections: Boolean, block: suspend () -> T): T = writerLock.withLock {
        val result = block()
        domainCache.clear()
        appCache.clear()
        appById.clear()
        pendingFlagBits.clear()
        if (resetConnections) {
            detector = PrivacyDetector(detector.config)
            sessions.forEach { session ->
                session.connections.forEach { (id, tracked) -> session.clearedBaselines[id] = tracked.lastOut to tracked.lastIn }
                session.connections.clear()
                session.byRow.clear()
                session.recentlyClosed.clear()
                session.pendingHttp.clear()
            }
        }
        result
    }

    private fun enqueue(event: Event) {
        queue.offer(event)
        if (queuedWeight.addAndGet(event.weight) > MAX_QUEUED_WEIGHT) {
            while (queuedWeight.get() > MAX_QUEUED_WEIGHT) {
                val oldest = queue.poll() ?: break
                queuedWeight.addAndGet(-oldest.weight)
                dropped.addAndGet(oldest.weight.toLong())
            }
        }
    }

    private fun ensureWriter() {
        if (!writerStarted.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            var danglingClosed = false
            while (isActive) {
                // Without a session nothing arrives: sleep until the next one starts instead of polling.
                if (sessions.isEmpty() && queue.isEmpty()) kick.receive()
                else withTimeoutOrNull(BATCH_INTERVAL_MS) { kick.receive() }
                try {
                    if (!danglingClosed) {
                        db.connectionDao().closeDangling(CLOSE_REASON_STOPPED)
                        danglingClosed = true
                    }
                    writerLock.withLock { processBatch() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Recording batch failed", e)
                }
            }
        }
        scope.launch {
            _stats.collect { stats ->
                if (stats.uptimeMs == 0L && stats.totalConnections == 0L) return@collect
                val point = ThroughputPoint(System.currentTimeMillis(), stats.rateOutBps, stats.rateInBps)
                _throughput.update { (it + point).takeLast(THROUGHPUT_SAMPLES) }
            }
        }
    }

    // ── Writer state (writer coroutine only) ─────────────────────────────────

    internal class Tracked(
        val rowId: Long,
        var entity: ConnectionEntity,
        var app: AppRow,
        var domain: DomainRow,
    ) {
        var sticky = 0
        var attributed = false
        var attributedAppId = 0L
        var attributedDomainId = 0L
        var lastOut = 0L
        var lastIn = 0L
    }

    internal class PendingHttp(val event: HttpRequestEvent, val queuedAt: Long)

    internal data class AppRow(val id: Long, val uid: Int, val label: String, val isSystem: Boolean)

    internal data class DomainRow(
        val id: Long,
        val name: String,
        val category: DomainCategory,
        val organization: String?,
        val service: String?,
    )

    private class HourKey(val appId: Long, val hourStart: Long) {
        override fun equals(other: Any?) = other is HourKey && other.appId == appId && other.hourStart == hourStart
        override fun hashCode() = 31 * appId.hashCode() + hourStart.hashCode()
    }

    private class DayKey(val domainId: Long, val appId: Long, val dayStart: Long) {
        override fun equals(other: Any?) =
            other is DayKey && other.domainId == domainId && other.appId == appId && other.dayStart == dayStart
        override fun hashCode() = (31 * domainId.hashCode() + appId.hashCode()) * 31 + dayStart.hashCode()
    }

    private class HourAcc {
        var bytesOut = 0L
        var bytesIn = 0L
        var bytesOutScreenOff = 0L
        var connections = 0
        var trackers = 0
        var ai = 0
        var cleartext = 0
        var blocked = 0
        var dns = 0
    }

    private class DayAcc {
        var bytesOut = 0L
        var bytesIn = 0L
        var connections = 0
        var cleartext = 0
        var blocked = 0
        var lastSeen = 0L
    }

    /** Everything one batch accumulates before it is written. */
    private inner class Batch(
        val now: Long,
        val buckets: TimeBuckets,
        val screenOn: Boolean,
        val privateDnsStrict: Boolean,
        val policySnapshot: PolicySnapshot,
        val identities: Map<Int, AppIdentity>,
    ) {
        val day = buckets.dayStart(now)
        val hourly = HashMap<HourKey, HourAcc>()
        val daily = HashMap<DayKey, DayAcc>()
        val appTouches = HashMap<Long, Long>()
        val domainTouches = HashMap<Long, Long>()
        val dnsRows = ArrayList<DnsQueryEntity>()
        val createdConnections = ArrayList<Pair<Session, Long>>()
        val createdApps = ArrayList<Int>()
        val createdDomains = ArrayList<String>()

        fun hour(appId: Long, time: Long) = hourly.getOrPut(HourKey(appId, buckets.hourStart(time))) { HourAcc() }
        fun day(domainId: Long, appId: Long) = daily.getOrPut(DayKey(domainId, appId, day)) { DayAcc() }
    }

    private val writerLock = Mutex()
    private var detector = PrivacyDetector()
    private val appCache = HashMap<Int, AppRow>()
    private val appById = HashMap<Long, AppRow>()
    private var appCacheVersion = -1
    private val domainCache = object : LinkedHashMap<String, DomainRow>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DomainRow>) = size > DOMAIN_CACHE_SIZE
    }
    private var buckets = TimeBuckets(ZoneId.systemDefault())
    private var bucketZone: ZoneId = ZoneId.systemDefault()

    /** Sticky flag bits (PII, LARGE_UPLOAD) to OR into connection rows at the end of the batch. */
    private val pendingFlagBits = HashMap<Long, Int>()

    // ── Batch processing ─────────────────────────────────────────────────────

    private suspend fun processBatch() {
        val events = drain()
        val ending = sessions.filter { it.ended && !it.finalized }
        if (events.isEmpty() && ending.isEmpty()) return

        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        if (zone != bucketZone) {
            bucketZone = zone
            buckets = TimeBuckets(zone)
        }
        if (catalog.version.value != appCacheVersion) {
            appCacheVersion = catalog.version.value
            appCache.clear()
            appById.clear()
        }
        val current = settings.value
        detector.config = detector.config.copy(
            uploadThresholdBytes = current.uploadAlertThresholdMb * DetectorConfig.MB,
        )

        // PackageManager lookups happen before the transaction so they never hold the write lock.
        val identities = HashMap<Int, AppIdentity>()
        for (event in events) {
            val uids = when (event) {
                is ConnectionsEvent -> event.updates.map { it.uid }
                is DnsEvent -> listOf(event.event.uid)
                is HttpEvent -> emptyList()
            }
            for (uid in uids) if (uid !in appCache && uid !in identities) identities[uid] = catalog.resolve(uid)
        }

        val batch = Batch(
            now = now,
            buckets = buckets,
            screenOn = device.isInteractive,
            privateDnsStrict = device.network.value.privateDns == PrivateDnsMode.STRICT,
            policySnapshot = policy.snapshot,
            identities = identities,
        )
        val notifiable = try {
            db.withTransaction { writeBatch(events, ending, batch) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            rollBackMemory(batch)
            throw e
        }
        ending.forEach {
            it.finalized = true
            it.finished.complete(Unit)
        }
        sessions.removeAll { it.finalized }
        if (notifiable.isNotEmpty()) publisher.publish(notifiable)
    }

    private fun drain(): List<Event> {
        val events = ArrayList<Event>()
        while (true) {
            val event = queue.poll() ?: break
            queuedWeight.addAndGet(-event.weight)
            if (!event.session.finalized) events += event
        }
        return events
    }

    private suspend fun writeBatch(events: List<Event>, ending: List<Session>, batch: Batch): List<NotifiableAlert> {
        // Latest snapshot per connection and session, in arrival order.
        val latest = LinkedHashMap<Pair<Session, Long>, ConnectionSnapshot>()
        events.forEach { event ->
            if (event is ConnectionsEvent) event.updates.forEach { latest[event.session to it.id] = it }
        }
        latest.forEach { (key, snapshot) -> handleSnapshot(key.first, snapshot, batch) }
        events.forEach { event ->
            when (event) {
                is DnsEvent -> handleDns(event.event, batch)
                is HttpEvent -> handleHttp(event.session, event.event, batch)
                is ConnectionsEvent -> Unit
            }
        }
        sessions.forEach { expirePendingHttp(it, batch.now) }
        ending.forEach { finalizeSession(it, batch) }

        val result = detector.evaluate(batch.now, batch.day)
        applyLargeUploads(result.largeUploadConnections)
        flushAggregates(batch)
        return alertStore.persist(result.alerts)
    }

    private fun rollBackMemory(batch: Batch) {
        pendingFlagBits.clear()
        batch.createdConnections.forEach { (session, engineId) ->
            session.connections.remove(engineId)?.let { session.byRow.remove(it.rowId) }
            session.recentlyClosed.remove(engineId)
        }
        batch.createdApps.forEach { uid -> appCache.remove(uid)?.let { appById.remove(it.id) } }
        batch.createdDomains.forEach(domainCache::remove)
    }

    // ── Connections ──────────────────────────────────────────────────────────

    private suspend fun handleSnapshot(session: Session, snapshot: ConnectionSnapshot, batch: Batch) {
        if (isVirtualDns(session.config, snapshot) || snapshot.id in session.recentlyClosed) return
        val tracked = session.connections[snapshot.id]
        val app = appFor(snapshot.uid, batch)
        val host = snapshot.hostname?.let(PolicySnapshot::normalizeHost)?.takeIf { it.isNotEmpty() }
        val domain = domainFor(host ?: snapshot.dstIp, batch)
        val computed = ConnectionFlags.compute(
            ConnectionFlags.Input(
                uid = snapshot.uid,
                transport = snapshot.transport,
                dstIp = snapshot.dstIp,
                dstPort = snapshot.dstPort,
                appProtocol = snapshot.appProtocol,
                sni = snapshot.sni,
                httpHost = snapshot.httpHost,
                dnsName = snapshot.dnsName,
                hasEch = snapshot.hasEch,
                state = snapshot.state,
                screenOnAtStart = snapshot.screenOnAtStart,
                category = domain.category,
                isSystemApp = app.isSystem,
                privateDnsStrict = batch.privateDnsStrict,
            )
        )
        val entity = ConnectionEntity(
            id = tracked?.rowId ?: 0,
            appId = app.id,
            uid = snapshot.uid,
            domainId = domain.id,
            host = host,
            dstIp = snapshot.dstIp,
            dstPort = snapshot.dstPort,
            srcPort = snapshot.srcPort,
            transport = snapshot.transport,
            appProtocol = snapshot.appProtocol,
            ipVersion = snapshot.ipVersion,
            sni = snapshot.sni,
            dnsName = snapshot.dnsName,
            httpHost = snapshot.httpHost,
            alpn = snapshot.alpn,
            tlsVersion = snapshot.tlsVersion,
            hasEch = snapshot.hasEch,
            category = domain.category,
            startTime = snapshot.startTime,
            lastActivity = snapshot.lastActivity,
            endTime = snapshot.endTime,
            bytesOut = snapshot.bytesOut,
            bytesIn = snapshot.bytesIn,
            packetsOut = snapshot.packetsOut,
            packetsIn = snapshot.packetsIn,
            state = snapshot.state,
            closeReason = snapshot.closeReason,
            screenOnAtStart = snapshot.screenOnAtStart,
            networkType = snapshot.networkType,
            flags = computed or (tracked?.sticky ?: 0),
        )
        val dao = db.connectionDao()
        val current = if (tracked == null) {
            val rowId = dao.insert(entity)
            Tracked(rowId = rowId, entity = entity.copy(id = rowId), app = app, domain = domain).also {
                session.clearedBaselines.remove(snapshot.id)?.let { (out, inbound) ->
                    it.lastOut = out
                    it.lastIn = inbound
                }
                session.connections[snapshot.id] = it
                session.byRow[rowId] = it
                batch.createdConnections += session to snapshot.id
                session.pendingHttp.remove(snapshot.id)?.forEach { pending -> recordHttp(it, pending.event, batch) }
            }
        } else {
            val previous = tracked.entity
            when {
                metadataChanged(previous, entity) -> dao.update(entity)
                progressChanged(previous, entity) -> dao.updateProgress(
                    id = tracked.rowId,
                    lastActivity = entity.lastActivity,
                    endTime = entity.endTime,
                    bytesOut = entity.bytesOut,
                    bytesIn = entity.bytesIn,
                    packetsOut = entity.packetsOut,
                    packetsIn = entity.packetsIn,
                    state = entity.state,
                    closeReason = entity.closeReason,
                )
            }
            tracked.entity = entity
            tracked.app = app
            tracked.domain = domain
            tracked
        }
        batch.appTouches.merge(app.id, snapshot.lastActivity, ::maxOf)
        batch.domainTouches.merge(domain.id, snapshot.lastActivity, ::maxOf)
        aggregate(current, batch, force = false)
        if (snapshot.endTime != null) {
            session.connections.remove(snapshot.id)
            session.byRow.remove(current.rowId)
            session.recentlyClosed[snapshot.id] = current
        }
    }

    /** Adds the connection to the hourly and daily aggregates (once) and its new bytes (always). */
    private fun aggregate(tracked: Tracked, batch: Batch, force: Boolean) {
        val entity = tracked.entity
        if (!tracked.attributed) {
            val age = batch.now - entity.startTime
            val settled = entity.sni != null || entity.httpHost != null || entity.endTime != null ||
                entity.state == ConnectionState.BLOCKED || entity.state == ConnectionState.FAILED ||
                age >= SETTLE_MS
            val ownerKnown = entity.uid != ConnectionOwnerResolver.UID_UNKNOWN || entity.endTime != null || age >= SETTLE_MS
            if (!force && !(settled && ownerKnown)) return
            tracked.attributed = true
            tracked.attributedAppId = tracked.app.id
            tracked.attributedDomainId = tracked.domain.id
            val flags = entity.flags
            batch.hour(tracked.app.id, batch.now).apply {
                connections++
                if (ConnectionFlags.has(flags, ConnectionFlag.TRACKER)) trackers++
                if (ConnectionFlags.has(flags, ConnectionFlag.AI_SERVICE)) ai++
                if (ConnectionFlags.has(flags, ConnectionFlag.CLEARTEXT)) cleartext++
                if (ConnectionFlags.has(flags, ConnectionFlag.BLOCKED)) blocked++
            }
            batch.day(tracked.domain.id, tracked.app.id).apply {
                connections++
                if (ConnectionFlags.has(flags, ConnectionFlag.CLEARTEXT)) cleartext++
                if (ConnectionFlags.has(flags, ConnectionFlag.BLOCKED)) blocked++
                lastSeen = maxOf(lastSeen, entity.lastActivity)
            }
            observeSettled(tracked, batch)
        }
        val deltaOut = (entity.bytesOut - tracked.lastOut).coerceAtLeast(0)
        val deltaIn = (entity.bytesIn - tracked.lastIn).coerceAtLeast(0)
        tracked.lastOut = maxOf(tracked.lastOut, entity.bytesOut)
        tracked.lastIn = maxOf(tracked.lastIn, entity.bytesIn)
        if (deltaOut == 0L && deltaIn == 0L) return
        batch.hour(tracked.attributedAppId, batch.now).apply {
            bytesOut += deltaOut
            bytesIn += deltaIn
            if (!batch.screenOn) bytesOutScreenOff += deltaOut
        }
        batch.day(tracked.attributedDomainId, tracked.attributedAppId).apply {
            bytesOut += deltaOut
            bytesIn += deltaIn
            lastSeen = maxOf(lastSeen, entity.lastActivity)
        }
        if (deltaOut > 0) {
            detector.onUpload(
                time = batch.now,
                app = alertApp(tracked.app),
                connectionId = tracked.rowId,
                bytes = deltaOut,
                destination = destinationOf(tracked.domain, batch),
                screenOn = batch.screenOn,
            )
        }
    }

    /** Feeds a connection whose destination just settled to the detector. */
    private fun observeSettled(tracked: Tracked, batch: Batch) {
        val entity = tracked.entity
        if (entity.state == ConnectionState.BLOCKED) {
            observeBlocked(tracked, batch)
            return
        }
        // A connection that never reached its server exchanged no data: nothing to report.
        if (entity.state == ConnectionState.FAILED) return
        detector.onConnection(
            time = batch.now,
            day = batch.day,
            app = alertApp(tracked.app),
            connectionId = tracked.rowId,
            destination = destinationOf(tracked.domain, batch),
            cleartext = entity.appProtocol == AppProtocol.HTTP,
            dnsBypass = ConnectionFlags.has(entity.flags, ConnectionFlag.DNS_BYPASS),
        )
    }

    /** Counts blocks caused by the user's own rules (not by capture options such as QUIC blocking). */
    private fun observeBlocked(tracked: Tracked, batch: Batch) {
        val entity = tracked.entity
        val rule = batch.policySnapshot.evaluate(
            request = ConnectionCheck(
                uid = entity.uid,
                transport = entity.transport,
                dstIp = entity.dstIp,
                dstPort = entity.dstPort,
                hostname = entity.host,
            ),
            interactive = device.isInteractive,
            networkType = device.networkType,
            classify = { DomainIntel.classify(it) },
        ) ?: return
        detector.onBlocked(time = batch.now, day = batch.day, app = alertApp(tracked.app), rule = rule, isLookup = false)
    }

    private suspend fun finalizeSession(session: Session, batch: Batch) {
        val dao = db.connectionDao()
        for (tracked in session.connections.values) {
            val entity = tracked.entity
            if (entity.endTime == null) {
                val closed = entity.copy(
                    endTime = maxOf(entity.lastActivity, entity.startTime),
                    state = when (entity.state) {
                        ConnectionState.CONNECTING, ConnectionState.OPEN -> ConnectionState.CLOSED
                        ConnectionState.CLOSED, ConnectionState.FAILED, ConnectionState.BLOCKED -> entity.state
                    },
                    closeReason = entity.closeReason ?: CLOSE_REASON_STOPPED,
                )
                dao.update(closed)
                tracked.entity = closed
            }
            aggregate(tracked, batch, force = true)
        }
        session.connections.clear()
        session.byRow.clear()
        session.pendingHttp.clear()
        session.recentlyClosed.clear()
    }

    private fun applyLargeUploads(rowIds: Set<Long>) {
        val bit = ConnectionFlags.bit(ConnectionFlag.LARGE_UPLOAD)
        for (rowId in rowIds) {
            val tracked = sessions.firstNotNullOfOrNull { it.byRow[rowId] }
            if (tracked != null) {
                if (tracked.sticky and bit != 0) continue
                tracked.sticky = tracked.sticky or bit
                tracked.entity = tracked.entity.copy(flags = tracked.entity.flags or bit)
            }
            addStickyFlag(rowId, bit)
        }
    }

    private fun addStickyFlag(rowId: Long, bit: Int) {
        pendingFlagBits[rowId] = (pendingFlagBits[rowId] ?: 0) or bit
    }

    // ── DNS and HTTP ─────────────────────────────────────────────────────────

    private suspend fun handleDns(event: DnsQueryEvent, batch: Batch) {
        val app = appFor(event.uid, batch)
        val name = PolicySnapshot.normalizeHost(event.domain).take(MAX_NAME_LENGTH)
        batch.dnsRows += DnsQueryEntity(
            timestamp = event.timestamp,
            appId = app.id,
            uid = event.uid,
            domain = name,
            queryType = event.queryType.take(16),
            responseCode = event.responseCode?.take(16),
            answers = event.answers.take(MAX_DNS_ANSWERS).map { it.take(MAX_NAME_LENGTH) },
            cnames = event.cnames.take(MAX_DNS_ANSWERS).map { it.take(MAX_NAME_LENGTH) },
            ttlSeconds = event.ttlSeconds,
            latencyMs = event.latencyMs,
            blocked = event.blocked,
            server = event.server.take(64),
            viaVirtualDns = event.viaVirtualDns,
            category = DomainIntel.classify(name).category,
        )
        batch.hour(app.id, event.timestamp).dns++
        batch.appTouches.merge(app.id, event.timestamp, ::maxOf)
        if (!event.viaVirtualDns && !isSystemUid(event.uid) && !batch.policySnapshot.isTrusted(event.server)) {
            detector.onDnsBypass(time = batch.now, day = batch.day, app = alertApp(app), server = event.server)
        }
        if (event.blocked && batch.policySnapshot.isDomainBlocked(name)) {
            detector.onBlocked(
                time = batch.now,
                day = batch.day,
                app = alertApp(app),
                rule = BlockRule.DOMAIN_BLOCKED,
                isLookup = true,
            )
        }
    }

    private suspend fun handleHttp(session: Session, event: HttpRequestEvent, batch: Batch) {
        val tracked = session.connections[event.connectionId] ?: session.recentlyClosed[event.connectionId]
        if (tracked != null) {
            recordHttp(tracked, event, batch)
            return
        }
        // The request can arrive before the connection's first snapshot: keep it briefly.
        val waiting = session.pendingHttp.values.sumOf { it.size }
        if (waiting >= MAX_PENDING_HTTP) {
            dropped.incrementAndGet()
            return
        }
        session.pendingHttp.getOrPut(event.connectionId) { ArrayList() } += PendingHttp(event, batch.now)
    }

    private suspend fun recordHttp(tracked: Tracked, event: HttpRequestEvent, batch: Batch) {
        val host = event.host?.let(PolicySnapshot::normalizeHost)?.take(MAX_NAME_LENGTH)
        db.httpRequestDao().insert(
            HttpRequestEntity(
                connectionId = tracked.rowId,
                appId = tracked.app.id,
                timestamp = event.timestamp,
                method = event.method.take(16),
                host = host,
                path = HttpPathRedactor.redact(event.path),
                userAgent = event.userAgent?.take(256),
                contentType = event.contentType?.take(128),
                contentLength = event.contentLength,
                findingCount = event.findings.size,
                findings = PiiFindingCodec.encode(event.findings),
            )
        )
        if (event.findings.isEmpty()) return
        val bit = ConnectionFlags.bit(ConnectionFlag.PII)
        if (tracked.sticky and bit == 0) {
            tracked.sticky = tracked.sticky or bit
            tracked.entity = tracked.entity.copy(flags = tracked.entity.flags or bit)
            addStickyFlag(tracked.rowId, bit)
        }
        val destination = host?.let { destinationOf(domainFor(it, batch), batch) } ?: destinationOf(tracked.domain, batch)
        detector.onPersonalData(
            time = batch.now,
            day = batch.day,
            app = alertApp(tracked.app),
            connectionId = tracked.rowId,
            destination = destination,
            types = event.findings.map { it.type }.distinct(),
        )
    }

    private fun expirePendingHttp(session: Session, now: Long) {
        val iterator = session.pendingHttp.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            entry.value.removeAll { now - it.queuedAt > PENDING_HTTP_TTL_MS }
            if (entry.value.isEmpty()) iterator.remove()
        }
    }

    // ── Apps and domains ─────────────────────────────────────────────────────

    private suspend fun appFor(uid: Int, batch: Batch): AppRow {
        appCache[uid]?.let { return it }
        val identity = batch.identities[uid] ?: catalog.resolve(uid)
        val dao = db.appDao()
        val existing = dao.findByPackage(identity.packageName)
        val row = if (existing == null) {
            val inserted = dao.insert(
                AppEntity(
                    uid = identity.uid,
                    packageName = identity.packageName,
                    label = identity.label,
                    isSystem = identity.isSystem,
                    firstSeen = batch.now,
                    lastSeen = batch.now,
                )
            )
            val id = if (inserted > 0) inserted else dao.findByPackage(identity.packageName)?.id
                ?: error("App row missing after insert")
            batch.createdApps += uid
            AppRow(id = id, uid = identity.uid, label = identity.label, isSystem = identity.isSystem)
        } else {
            if (existing.uid != identity.uid || existing.label != identity.label || existing.isSystem != identity.isSystem) {
                dao.updateIdentity(id = existing.id, uid = identity.uid, label = identity.label, isSystem = identity.isSystem)
            }
            AppRow(id = existing.id, uid = identity.uid, label = identity.label, isSystem = identity.isSystem)
        }
        appCache[uid] = row
        appById[row.id] = row
        return row
    }

    private suspend fun domainFor(name: String, batch: Batch): DomainRow {
        domainCache[name]?.let { return it }
        val info = DomainIntel.classify(name)
        val dao = db.domainDao()
        val existing = dao.findByName(name)
        val row = if (existing == null) {
            val inserted = dao.insert(
                DomainEntity(
                    name = name,
                    category = info.category,
                    organization = info.organization,
                    service = info.service,
                    firstSeen = batch.now,
                    lastSeen = batch.now,
                )
            )
            val id = if (inserted > 0) inserted else dao.findByName(name)?.id ?: error("Domain row missing after insert")
            batch.createdDomains += name
            DomainRow(id = id, name = name, category = info.category, organization = info.organization, service = info.service)
        } else {
            if (existing.category != info.category || existing.organization != info.organization ||
                existing.service != info.service
            ) {
                dao.updateClassification(
                    id = existing.id,
                    category = info.category,
                    organization = info.organization,
                    service = info.service,
                )
            }
            DomainRow(id = existing.id, name = name, category = info.category, organization = info.organization, service = info.service)
        }
        domainCache[name] = row
        return row
    }

    private fun alertApp(app: AppRow) = AlertApp(appId = app.id, label = app.label)

    private fun destinationOf(domain: DomainRow, batch: Batch) = Destination(
        name = domain.name,
        category = domain.category,
        organization = domain.organization,
        service = domain.service,
        trusted = batch.policySnapshot.isTrusted(domain.name),
    )

    // ── Flushing ─────────────────────────────────────────────────────────────

    private suspend fun flushAggregates(batch: Batch) {
        if (batch.dnsRows.isNotEmpty()) db.dnsQueryDao().insertAll(batch.dnsRows)
        val connections = db.connectionDao()
        pendingFlagBits.forEach { (rowId, bits) -> connections.addFlags(rowId, bits) }
        pendingFlagBits.clear()
        val hourly = db.trafficHourlyDao()
        batch.hourly.forEach { (key, acc) ->
            hourly.add(
                TrafficHourlyEntity(
                    appId = key.appId,
                    hourStart = key.hourStart,
                    bytesOut = acc.bytesOut,
                    bytesIn = acc.bytesIn,
                    bytesOutScreenOff = acc.bytesOutScreenOff,
                    connections = acc.connections,
                    trackerConnections = acc.trackers,
                    aiConnections = acc.ai,
                    cleartextConnections = acc.cleartext,
                    blockedConnections = acc.blocked,
                    dnsQueries = acc.dns,
                )
            )
        }
        val daily = db.domainDailyDao()
        batch.daily.forEach { (key, acc) ->
            daily.add(
                DomainDailyEntity(
                    domainId = key.domainId,
                    appId = key.appId,
                    dayStart = key.dayStart,
                    bytesOut = acc.bytesOut,
                    bytesIn = acc.bytesIn,
                    connections = acc.connections,
                    cleartextConnections = acc.cleartext,
                    blockedConnections = acc.blocked,
                    lastSeen = acc.lastSeen,
                )
            )
        }
        val apps = db.appDao()
        batch.appTouches.forEach { (id, time) -> apps.touch(id, time) }
        val domains = db.domainDao()
        batch.domainTouches.forEach { (id, time) -> domains.touch(id, time) }
    }

    private fun metadataChanged(old: ConnectionEntity, new: ConnectionEntity): Boolean =
        old.appId != new.appId || old.uid != new.uid || old.domainId != new.domainId || old.host != new.host ||
            old.appProtocol != new.appProtocol || old.sni != new.sni || old.dnsName != new.dnsName ||
            old.httpHost != new.httpHost || old.alpn != new.alpn || old.tlsVersion != new.tlsVersion ||
            old.hasEch != new.hasEch || old.category != new.category || old.flags != new.flags

    private fun progressChanged(old: ConnectionEntity, new: ConnectionEntity): Boolean =
        old.lastActivity != new.lastActivity || old.endTime != new.endTime || old.bytesOut != new.bytesOut ||
            old.bytesIn != new.bytesIn || old.packetsOut != new.packetsOut || old.packetsIn != new.packetsIn ||
            old.state != new.state || old.closeReason != new.closeReason

    private fun isVirtualDns(config: EngineConfig, snapshot: ConnectionSnapshot): Boolean =
        snapshot.dstPort == DNS_PORT &&
            (snapshot.dstIp == config.virtualDnsV4 || snapshot.dstIp.equals(config.virtualDnsV6, ignoreCase = true))

    companion object {
        private const val TAG = "TrafficRecorder"
        const val BATCH_INTERVAL_MS = 2_000L
        const val SETTLE_MS = 5_000L
        const val THROUGHPUT_SAMPLES = 60
        const val CLOSE_REASON_STOPPED = "monitoring_stopped"
        private const val MAX_QUEUED_WEIGHT = 50_000
        private const val MAX_PENDING_HTTP = 500
        private const val PENDING_HTTP_TTL_MS = 60_000L
        private const val DOMAIN_CACHE_SIZE = 4_096
        private const val MAX_NAME_LENGTH = 253
        private const val MAX_DNS_ANSWERS = 32
        private const val DNS_PORT = 53
        private const val RECENTLY_CLOSED = 256
    }
}
