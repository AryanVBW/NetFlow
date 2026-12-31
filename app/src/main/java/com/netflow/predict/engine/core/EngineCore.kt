package com.netflow.predict.engine.core

import com.netflow.predict.engine.ConnectionCheck
import com.netflow.predict.engine.ConnectionOwnerResolver
import com.netflow.predict.engine.DeviceContext
import com.netflow.predict.engine.EngineConfig
import com.netflow.predict.engine.NetworkType
import com.netflow.predict.engine.SocketProtector
import com.netflow.predict.engine.TrafficPolicy
import com.netflow.predict.engine.TrafficSink
import com.netflow.predict.engine.Transport
import com.netflow.predict.engine.TunDevice
import com.netflow.predict.engine.Verdict
import com.netflow.predict.engine.dns.DnsNameCache
import com.netflow.predict.engine.loop.EngineLog
import com.netflow.predict.engine.loop.EventLoop
import com.netflow.predict.engine.net.ChunkPool
import com.netflow.predict.engine.net.InetText
import com.netflow.predict.engine.net.PacketWriter
import com.netflow.predict.engine.owner.OwnerLookup
import com.netflow.predict.engine.report.ActiveCounts
import com.netflow.predict.engine.report.ConnectionRecord
import com.netflow.predict.engine.report.Reporter
import java.io.IOException
import java.net.InetSocketAddress

/**
 * Services shared by the TCP, UDP and DNS handlers, all owned by the event loop: the packet
 * writer and TUN output, buffer pool, DNS name cache, reporter, owner lookups, and guarded
 * access to the policy and device context (a throwing collaborator must never break relaying:
 * policy errors fail open, device errors fall back to neutral values).
 */
internal class EngineCore(
    val config: EngineConfig,
    val tuning: EngineTuning,
    private val tun: TunDevice,
    val protector: SocketProtector,
    private val policy: TrafficPolicy,
    private val device: DeviceContext,
    sink: TrafficSink,
    val loop: EventLoop,
    ownerResolver: ConnectionOwnerResolver,
    counts: ActiveCounts,
) {
    val mtu: Int = config.mtu.coerceIn(MIN_MTU, MAX_MTU)
    val tunAddressV4: ByteArray = literal(config.tunAddressV4, 4)
    val tunAddressV6: ByteArray = literal(config.tunAddressV6, 16)
    val virtualDnsV4: ByteArray = literal(config.virtualDnsV4, 4)
    val virtualDnsV6: ByteArray = literal(config.virtualDnsV6, 16)

    /** Large enough for any UDP datagram so oversized ones are detected instead of truncated. */
    val writer = PacketWriter(bufferSize = MAX_DATAGRAM_PACKET, tunAddressV4 = tunAddressV4, tunAddressV6 = tunAddressV6)
    val pool = ChunkPool()
    val dnsCache = DnsNameCache(tuning.dnsCacheEntries)
    val reporter = Reporter(
        sink = sink,
        loop = loop,
        snapshotIntervalMs = config.snapshotIntervalMs.coerceAtLeast(MIN_SNAPSHOT_INTERVAL_MS),
        statsIntervalMs = tuning.statsIntervalMs,
        counts = counts,
    )
    val owners = OwnerLookup(ownerResolver, loop)

    /** Upstream resolvers in priority order; replaced on the loop by `updateUpstreamDns`. */
    var upstreamDns: List<InetSocketAddress> = config.upstreamDns

    /**
     * Whether the real network can carry IPv6. When false, AAAA lookups get an empty answer so apps
     * go straight to IPv4 instead of first trying (and failing) IPv6 through the tunnel.
     */
    var ipv6Reachable: Boolean = config.ipv6Enabled

    private var nextConnectionId = 1L
    private var tunWriteFailures = 0L

    val now: Long get() = loop.now
    val wallNow: Long get() = loop.wallNow

    /** Writes `writer.buffer[0 until length]` to the TUN device. */
    fun writeTun(length: Int): Boolean = try {
        tun.write(buffer = writer.buffer, offset = 0, length = length)
        true
    } catch (e: IOException) {
        if (tunWriteFailures++ == 0L) EngineLog.warn("TUN write failed", e)
        reporter.droppedPackets++
        false
    }

    /** Creates and registers the record of a new connection, sampling the device state. */
    fun newRecord(
        transport: Transport,
        v6: Boolean,
        appPort: Int,
        remote: ByteArray,
        remotePort: Int,
        dnsName: String?,
    ): ConnectionRecord {
        val record = ConnectionRecord(
            id = nextConnectionId++,
            transport = transport,
            ipVersion = if (v6) 6 else 4,
            srcPort = appPort,
            dstIp = InetText.format(remote),
            dstPort = remotePort,
            startTime = wallNow,
            screenOnAtStart = interactive(),
            networkType = networkType(),
        )
        record.dnsName = dnsName
        reporter.totalConnections++
        reporter.markDirty(record)
        return record
    }

    /** Policy decision for [record] with its best-known hostname; errors allow the connection. */
    fun checkConnection(record: ConnectionRecord): Verdict = try {
        policy.checkConnection(
            ConnectionCheck(
                uid = record.uid,
                transport = record.transport,
                dstIp = record.dstIp,
                dstPort = record.dstPort,
                hostname = record.hostname,
            ),
        )
    } catch (e: Exception) {
        EngineLog.warn("policy.checkConnection failed", e)
        Verdict.ALLOW
    }

    fun checkDns(uid: Int, domain: String): Verdict = try {
        policy.checkDns(uid, domain)
    } catch (e: Exception) {
        EngineLog.warn("policy.checkDns failed", e)
        Verdict.ALLOW
    }

    fun blockQuic(): Boolean = try {
        policy.blockQuic
    } catch (_: Exception) {
        false
    }

    fun blockPrivateDnsProbe(): Boolean = try {
        policy.blockPrivateDnsProbe
    } catch (_: Exception) {
        false
    }

    fun isVirtualDns(v6: Boolean, address: ByteArray, offset: Int): Boolean {
        val target = if (v6) virtualDnsV6 else virtualDnsV4
        for (i in target.indices) if (address[offset + i] != target[i]) return false
        return true
    }

    /** Sends an ICMP / ICMPv6 port-unreachable for `packet[offset until offset + length]`. */
    fun sendPortUnreachable(remote: ByteArray, packet: ByteArray, offset: Int, length: Int) {
        val total = writer.icmpPortUnreachable(remote = remote, original = packet, offset = offset, length = length)
        writeTun(total)
    }

    private fun interactive(): Boolean = try {
        device.isInteractive
    } catch (_: Exception) {
        true
    }

    private fun networkType(): NetworkType = try {
        device.networkType
    } catch (_: Exception) {
        NetworkType.OTHER
    }

    private fun literal(text: String, size: Int): ByteArray {
        val bytes = InetText.parseLiteral(text)
        require(bytes != null && bytes.size == size) { "not an IPv${if (size == 4) 4 else 6} literal: $text" }
        return bytes
    }

    companion object {
        const val MIN_MTU = 1_280
        const val MAX_MTU = 65_535
        private const val MAX_DATAGRAM_PACKET = 65_535 + 64
        private const val MIN_SNAPSHOT_INTERVAL_MS = 100L
    }
}
