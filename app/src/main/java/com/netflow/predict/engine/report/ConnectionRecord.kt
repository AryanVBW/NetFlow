package com.netflow.predict.engine.report

import com.netflow.predict.engine.AppProtocol
import com.netflow.predict.engine.ConnectionOwnerResolver
import com.netflow.predict.engine.ConnectionSnapshot
import com.netflow.predict.engine.ConnectionState
import com.netflow.predict.engine.NetworkType
import com.netflow.predict.engine.Transport

/**
 * Mutable per-connection facts the engine reports through [ConnectionSnapshot]s. Owned by the
 * TCP session or UDP flow it describes; event-loop only.
 */
internal class ConnectionRecord(
    val id: Long,
    val transport: Transport,
    val ipVersion: Int,
    val srcPort: Int,
    val dstIp: String,
    val dstPort: Int,
    val startTime: Long,
    val screenOnAtStart: Boolean,
    val networkType: NetworkType,
) {
    var uid: Int = ConnectionOwnerResolver.UID_UNKNOWN
    var dnsName: String? = null
    var sni: String? = null
    var httpHost: String? = null
    var appProtocol: AppProtocol = AppProtocol.UNKNOWN
    var alpn: List<String> = emptyList()
    var tlsVersion: String? = null
    var hasEch: Boolean = false
    var lastActivity: Long = startTime
    var endTime: Long? = null
    var bytesOut = 0L
    var bytesIn = 0L
    var packetsOut = 0L
    var packetsIn = 0L
    var state: ConnectionState = ConnectionState.CONNECTING
    var closeReason: String? = null

    // ── Reporting bookkeeping ────────────────────────────────────────────────

    /** Queued for the next snapshot batch. */
    internal var dirty = false

    /** The closing snapshot was emitted; the record must never be reported again. */
    internal var finalReported = false

    /**
     * Monotonic time until which the closing snapshot is held back while the owner lookup is
     * still running (so even instantly rejected connections are attributed); 0 when not waiting.
     */
    internal var ownerWaitUntil = 0L

    val isClosed: Boolean get() = endTime != null

    /** Best-known hostname: SNI, then HTTP Host, then DNS (same order as [ConnectionSnapshot.hostname]). */
    val hostname: String? get() = sni ?: httpHost ?: dnsName

    fun snapshot(): ConnectionSnapshot = ConnectionSnapshot(
        id = id,
        uid = uid,
        transport = transport,
        ipVersion = ipVersion,
        srcPort = srcPort,
        dstIp = dstIp,
        dstPort = dstPort,
        dnsName = dnsName,
        sni = sni,
        httpHost = httpHost,
        appProtocol = appProtocol,
        alpn = alpn,
        tlsVersion = tlsVersion,
        hasEch = hasEch,
        startTime = startTime,
        lastActivity = lastActivity,
        endTime = endTime,
        bytesOut = bytesOut,
        bytesIn = bytesIn,
        packetsOut = packetsOut,
        packetsIn = packetsIn,
        state = state,
        screenOnAtStart = screenOnAtStart,
        networkType = networkType,
        closeReason = closeReason,
    )
}
