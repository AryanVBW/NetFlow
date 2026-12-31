package com.netflow.predict.engine.tcp

import com.netflow.predict.engine.AppProtocol
import com.netflow.predict.engine.ConnectionState
import com.netflow.predict.engine.Transport
import com.netflow.predict.engine.core.EngineCore
import com.netflow.predict.engine.loop.LruList
import com.netflow.predict.engine.net.FlowKey
import com.netflow.predict.engine.net.IpPacket
import com.netflow.predict.engine.net.TcpFlags
import java.nio.ByteBuffer

/**
 * Table of TCP sessions keyed by flow, with LRU eviction at `tcpMaxSessions`.
 *
 * New SYNs create sessions; segments for unknown flows (e.g. connections opened before the
 * engine started) are answered with RST so apps fail fast and reconnect instead of hanging.
 * Engine-level rejections that need no record happen here: IPv6 when disabled, and any port
 * other than 53 on the virtual DNS address (including the Private DNS DoT probe).
 */
internal class TcpEngine(private val core: EngineCore) {

    private val sessions = HashMap<FlowKey, TcpSession>(INITIAL_CAPACITY)
    private val lru = LruList<TcpSession>()
    private val probe = FlowKey()
    private val flushQueue = ArrayList<TcpSession>()
    private val scratchV4 = ByteArray(4)
    private val scratchV6 = ByteArray(16)

    val activeCount: Int get() = sessions.size

    fun onPacket(p: IpPacket, view: ByteBuffer) {
        if (p.isV6 && !core.config.ipv6Enabled) {
            // IPv6 is never relayed when disabled: reset so the app falls back to IPv4 at once.
            if (!p.isRst) sendReset(p)
            core.reporter.droppedPackets++
            return
        }
        val existing = sessions[probe.set(p)]
        if (existing != null) {
            if (p.isSyn && !p.isAck && existing.canBeReplacedBy(p.seq)) {
                existing.closeQuietly()
                onNewSyn(p)
                return
            }
            existing.onSegment(p, view)
            return
        }
        if (p.isSyn && !p.isAck && !p.isRst && !p.isFin) {
            onNewSyn(p)
        } else if (!p.isRst) {
            sendReset(p)
        }
    }

    private fun onNewSyn(p: IpPacket) {
        val virtualDns = core.isVirtualDns(v6 = p.isV6, address = p.data, offset = p.dstAddressOffset)
        if (virtualDns && p.dstPort != TcpSession.DNS_PORT) {
            sendReset(p)
            return
        }
        if (sessions.size >= core.tuning.tcpMaxSessions) {
            lru.first()?.abort(ConnectionState.CLOSED, TcpSession.REASON_EVICTED)
        }
        p.parseTcpOptions()
        val remote = p.data.copyOfRange(p.dstAddressOffset, p.dstAddressOffset + p.addressLength)
        val key = probe.copy()
        val record = core.newRecord(
            transport = Transport.TCP,
            v6 = p.isV6,
            appPort = p.srcPort,
            remote = remote,
            remotePort = p.dstPort,
            dnsName = core.dnsCache.lookup(v6 = key.v6, high = key.high, low = key.low, now = core.now),
        )
        record.appProtocol = when (p.dstPort) {
            TcpSession.DNS_PORT -> AppProtocol.DNS
            TcpSession.DOT_PORT -> AppProtocol.DOT
            else -> AppProtocol.UNKNOWN
        }
        val session = TcpSession(
            core = core,
            engine = this,
            key = key,
            remote = remote,
            remotePort = p.dstPort,
            appPort = p.srcPort,
            toVirtualDns = virtualDns,
            record = record,
            appIsn = p.seq,
            appMss = p.mss,
            appWindowScale = p.windowScale,
            appSynWindow = p.window,
            appOfferedSack = p.sackPermitted,
        )
        sessions[key] = session
        lru.addLast(session)
        session.start()
    }

    /** Answers a segment that belongs to no session with RST (RFC 9293 §3.10.7.1). */
    private fun sendReset(p: IpPacket) {
        val remote = if (p.isV6) scratchV6 else scratchV4
        System.arraycopy(p.data, p.dstAddressOffset, remote, 0, remote.size)
        val total = if (p.isAck) {
            core.writer.tcp(
                remote = remote,
                remotePort = p.dstPort,
                appPort = p.srcPort,
                seq = p.ack,
                ack = 0,
                flags = TcpFlags.RST,
                window = 0,
                payloadLength = 0,
            )
        } else {
            val consumed = p.payloadLength + (if (p.isSyn) 1 else 0) + (if (p.isFin) 1 else 0)
            core.writer.tcp(
                remote = remote,
                remotePort = p.dstPort,
                appPort = p.srcPort,
                seq = 0,
                ack = p.seq + consumed,
                flags = TcpFlags.RST or TcpFlags.ACK,
                window = 0,
                payloadLength = 0,
            )
        }
        core.writeTun(total)
    }

    fun nextIsn(): Int = core.tuning.tcpIsnSource()

    fun touch(session: TcpSession) = lru.moveToLast(session)

    fun remove(session: TcpSession) {
        if (sessions[session.key] === session) sessions.remove(session.key)
        lru.remove(session)
    }

    fun queueFlush(session: TcpSession) {
        flushQueue.add(session)
    }

    /** Sends coalesced ACKs and pending data; called once per loop iteration. */
    fun flush() {
        var i = 0
        while (i < flushQueue.size) {
            flushQueue[i].flush()
            i++
        }
        flushQueue.clear()
    }

    /** Resets every session (engine stop). */
    fun closeAll(reason: String) {
        val all = ArrayList(sessions.values)
        for (session in all) session.abort(ConnectionState.CLOSED, reason)
        sessions.clear()
        flushQueue.clear()
    }

    private companion object {
        const val INITIAL_CAPACITY = 1_024
    }
}
