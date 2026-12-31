package com.netflow.predict.engine.report

import com.netflow.predict.engine.ConnectionSnapshot
import com.netflow.predict.engine.DnsQueryEvent
import com.netflow.predict.engine.EngineStats
import com.netflow.predict.engine.HttpRequestEvent
import com.netflow.predict.engine.TrafficSink
import com.netflow.predict.engine.loop.EngineLog
import com.netflow.predict.engine.loop.EventLoop
import com.netflow.predict.engine.loop.TimerNode

/** Live session counts for [EngineStats]. */
internal interface ActiveCounts {
    fun activeTcp(): Int
    fun activeUdp(): Int
}

/**
 * Collects engine counters and reports to the [TrafficSink]:
 *
 * - connection snapshots every `snapshotIntervalMs`, containing only records marked dirty since
 *   the previous batch (new, changed or closed). A closed record is reported exactly once and
 *   then dropped; its final snapshot waits (briefly) for a pending owner lookup so even
 *   instantly rejected connections carry their UID;
 * - [EngineStats] every `statsIntervalMs`, with rates computed from counter deltas.
 *
 * Sink exceptions are caught: a faulty consumer must never stop packet processing.
 */
internal class Reporter(
    private val sink: TrafficSink,
    private val loop: EventLoop,
    private val snapshotIntervalMs: Long,
    private val statsIntervalMs: Long,
    private val counts: ActiveCounts,
) {
    private var dirty = ArrayList<ConnectionRecord>()
    private var deferred = ArrayList<ConnectionRecord>()

    private val startedAt = loop.now

    // ── Engine-wide counters (event loop only) ───────────────────────────────
    var totalConnections = 0L
    var bytesIn = 0L
    var bytesOut = 0L
    var dnsQueries = 0L
    var blockedConnections = 0L
    var droppedPackets = 0L

    private var lastStatsAt = startedAt
    private var lastBytesIn = 0L
    private var lastBytesOut = 0L

    @Volatile
    var latestStats: EngineStats = EngineStats()
        private set

    private val snapshotTimer = object : TimerNode() {
        override fun onTimer(now: Long) {
            flushSnapshots(now)
            loop.timers.schedule(this, now + snapshotIntervalMs)
        }
    }

    private val statsTimer = object : TimerNode() {
        override fun onTimer(now: Long) {
            emitStats(now)
            loop.timers.schedule(this, now + statsIntervalMs)
        }
    }

    fun start() {
        loop.timers.schedule(snapshotTimer, loop.now + snapshotIntervalMs)
        loop.timers.schedule(statsTimer, loop.now + statsIntervalMs)
    }

    /** Queues [record] for the next snapshot batch. */
    fun markDirty(record: ConnectionRecord) {
        if (record.dirty || record.finalReported) return
        record.dirty = true
        dirty.add(record)
    }

    fun onDnsQuery(event: DnsQueryEvent) {
        try {
            sink.onDnsQuery(event)
        } catch (e: Exception) {
            EngineLog.warn("sink.onDnsQuery failed", e)
        }
    }

    fun onHttpRequest(event: HttpRequestEvent) {
        try {
            sink.onHttpRequest(event)
        } catch (e: Exception) {
            EngineLog.warn("sink.onHttpRequest failed", e)
        }
    }

    /** Emits the pending batch (if any). Also used for the final flush on shutdown with [force]. */
    fun flushSnapshots(now: Long, force: Boolean = false) {
        if (dirty.isEmpty()) return
        val batch = ArrayList<ConnectionSnapshot>(dirty.size)
        val current = dirty
        dirty = deferred
        deferred = current
        for (record in current) {
            if (!force && record.isClosed && record.ownerWaitUntil > now) {
                dirty.add(record)
                continue
            }
            record.dirty = false
            if (record.isClosed) record.finalReported = true
            batch.add(record.snapshot())
        }
        current.clear()
        if (batch.isEmpty()) return
        try {
            sink.onConnections(batch)
        } catch (e: Exception) {
            EngineLog.warn("sink.onConnections failed", e)
        }
    }

    fun emitStats(now: Long) {
        val elapsed = (now - lastStatsAt).coerceAtLeast(1L)
        val stats = EngineStats(
            uptimeMs = now - startedAt,
            activeTcp = counts.activeTcp(),
            activeUdp = counts.activeUdp(),
            totalConnections = totalConnections,
            bytesIn = bytesIn,
            bytesOut = bytesOut,
            rateInBps = (bytesIn - lastBytesIn) * 1000L / elapsed,
            rateOutBps = (bytesOut - lastBytesOut) * 1000L / elapsed,
            dnsQueries = dnsQueries,
            blockedConnections = blockedConnections,
            droppedPackets = droppedPackets,
        )
        lastStatsAt = now
        lastBytesIn = bytesIn
        lastBytesOut = bytesOut
        latestStats = stats
        try {
            sink.onStats(stats)
        } catch (e: Exception) {
            EngineLog.warn("sink.onStats failed", e)
        }
    }

    fun stop() {
        loop.timers.cancel(snapshotTimer)
        loop.timers.cancel(statsTimer)
    }
}
