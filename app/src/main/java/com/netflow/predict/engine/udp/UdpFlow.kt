package com.netflow.predict.engine.udp

import com.netflow.predict.engine.AppProtocol
import com.netflow.predict.engine.ConnectionOwnerResolver
import com.netflow.predict.engine.ConnectionState
import com.netflow.predict.engine.Transport
import com.netflow.predict.engine.Verdict
import com.netflow.predict.engine.core.EngineCore
import com.netflow.predict.engine.dns.DirectDnsObserver
import com.netflow.predict.engine.dpi.QuicInitialInspector
import com.netflow.predict.engine.dpi.QuicParseResult
import com.netflow.predict.engine.loop.EngineLog
import com.netflow.predict.engine.loop.LruNode
import com.netflow.predict.engine.loop.SelectHandler
import com.netflow.predict.engine.net.FlowKey
import com.netflow.predict.engine.net.IpPacket
import com.netflow.predict.engine.net.putU16
import com.netflow.predict.engine.owner.OwnerListener
import com.netflow.predict.engine.report.ConnectionRecord
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PortUnreachableException
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey

/**
 * One app UDP flow (app port → remote address and port) relayed through a protected, connected
 * [DatagramChannel].
 *
 * The first datagrams are queued (bounded) while the owner lookup and policy check run. QUIC
 * Initial packets to port 443 are fed to a [QuicInitialInspector] (up to `quicInspectDatagrams`)
 * so the SNI is known — and re-checked by the policy — before the handshake leaves the device.
 * Policy blocks answer with ICMP port unreachable so the app fails fast (QUIC falls back to TCP);
 * a blocked flow stays in the table until idle to absorb retries. ICMP errors from upstream are
 * passed back to the app the same way. DNS to hardcoded servers (port 53) is also observed.
 */
internal class UdpFlow(
    private val core: EngineCore,
    private val engine: UdpEngine,
    val key: FlowKey,
    private val remote: ByteArray,
    private val remotePort: Int,
    private val appPort: Int,
    val record: ConnectionRecord,
) : LruNode(), SelectHandler, OwnerListener {

    enum class Phase { AWAIT_OWNER, OPEN, BLOCKED, CLOSED }

    var phase = Phase.AWAIT_OWNER
        private set

    private val v6 = remote.size == 16
    private val tuning = core.tuning
    private var channel: DatagramChannel? = null
    private var selectionKey: SelectionKey? = null

    private var pending: ArrayDeque<ByteArray>? = null
    private var pendingBytes = 0

    private var quic: QuicInitialInspector? = if (remotePort == QUIC_PORT) QuicInitialInspector() else null
    private var quicDatagrams = 0
    private val dnsObserver: DirectDnsObserver? = if (remotePort == DNS_PORT) DirectDnsObserver(core, record) else null

    private var ownerDeadline = 0L
    private var lastActivity = core.now

    private val idleLimit = when (remotePort) {
        DNS_PORT -> tuning.udpDnsIdleMs
        QUIC_PORT -> tuning.udpQuicIdleMs
        else -> tuning.udpIdleMs
    }

    fun start() {
        ownerDeadline = core.now + tuning.ownerWaitMs
        record.ownerWaitUntil = ownerDeadline
        core.loop.timers.schedule(this, ownerDeadline)
        val local = if (v6) core.tunAddressV6 else core.tunAddressV4
        core.owners.request(
            transport = Transport.UDP,
            localAddress = local,
            localPort = appPort,
            remoteAddress = remote,
            remotePort = remotePort,
            listener = this,
        )
    }

    /** A datagram from the app; `p` is valid only during the call. */
    fun onDatagram(p: IpPacket, view: ByteBuffer) {
        lastActivity = core.now
        engine.touch(this)
        when (phase) {
            Phase.AWAIT_OWNER -> enqueue(p)
            Phase.OPEN -> forward(data = p.data, offset = p.payloadOffset, length = p.payloadLength, view = view)
            Phase.BLOCKED -> core.sendPortUnreachable(remote = remote, packet = p.data, offset = p.start, length = p.length)
            Phase.CLOSED -> Unit
        }
    }

    override fun onOwnerResolved(uid: Int) {
        record.ownerWaitUntil = 0L
        if (uid != ConnectionOwnerResolver.UID_UNKNOWN && uid != record.uid) {
            record.uid = uid
            core.reporter.markDirty(record)
        }
        when (phase) {
            Phase.AWAIT_OWNER -> {
                ownerDeadline = 0L
                decide()
            }
            Phase.OPEN -> if (uid != ConnectionOwnerResolver.UID_UNKNOWN) recheckPolicy()
            Phase.BLOCKED, Phase.CLOSED -> Unit
        }
    }

    private fun decide() {
        when {
            remotePort == QUIC_PORT && core.blockQuic() -> block(REASON_QUIC_BLOCKED)
            core.checkConnection(record) == Verdict.BLOCK -> block(REASON_POLICY)
            else -> open()
        }
    }

    private fun open() {
        val ch = try {
            DatagramChannel.open()
        } catch (e: IOException) {
            EngineLog.warn("UDP socket open failed", e)
            close(ConnectionState.FAILED, REASON_ERROR)
            return
        }
        try {
            ch.configureBlocking(false)
            if (!core.protector.protect(ch.socket())) {
                EngineLog.warn("protect() refused a UDP socket")
                ch.close()
                close(ConnectionState.FAILED, REASON_ERROR)
                return
            }
            ch.connect(InetSocketAddress(InetAddress.getByAddress(remote), remotePort))
            selectionKey = ch.register(core.loop.selector, SelectionKey.OP_READ, this)
            channel = ch
        } catch (e: Exception) {
            EngineLog.debug { "udp ${record.id} connect failed: ${e.javaClass.simpleName}" }
            try {
                ch.close()
            } catch (_: IOException) {
            }
            sendUnreachableToApp()
            close(ConnectionState.FAILED, REASON_CONNECT_FAILED)
            return
        }
        phase = Phase.OPEN
        record.state = ConnectionState.OPEN
        core.reporter.markDirty(record)
        val queued = pending
        pending = null
        pendingBytes = 0
        while (queued != null && queued.isNotEmpty() && phase == Phase.OPEN) {
            val datagram = queued.removeFirst()
            forward(data = datagram, offset = 0, length = datagram.size, view = ByteBuffer.wrap(datagram))
        }
        rearm()
    }

    // ── Relaying ─────────────────────────────────────────────────────────────

    private fun forward(data: ByteArray, offset: Int, length: Int, view: ByteBuffer) {
        if (!inspect(data = data, offset = offset, length = length)) return
        val ch = channel ?: return
        try {
            view.limit(offset + length)
            view.position(offset)
            if (ch.write(view) == 0) {
                core.reporter.droppedPackets++
                return
            }
        } catch (_: PortUnreachableException) {
            onUpstreamUnreachable()
            return
        } catch (_: IOException) {
            close(ConnectionState.FAILED, REASON_ERROR)
            return
        }
        record.bytesOut += length
        record.packetsOut++
        record.lastActivity = core.wallNow
        core.reporter.bytesOut += length
        core.reporter.markDirty(record)
    }

    /** Runs QUIC / DNS inspection; returns false when the datagram must not be forwarded. */
    private fun inspect(data: ByteArray, offset: Int, length: Int): Boolean {
        dnsObserver?.onQuery(data = data, offset = offset, length = length)
        val inspector = quic ?: return true
        quicDatagrams++
        val result = try {
            inspector.inspect(data, offset, length)
        } catch (e: Exception) {
            EngineLog.warn("QUIC inspection failed", e)
            QuicParseResult.NotQuic
        }
        when (result) {
            is QuicParseResult.Parsed -> {
                quic = null
                val info = result.info
                record.appProtocol = AppProtocol.QUIC
                record.sni = info.sni?.lowercase()
                record.alpn = info.alpn
                record.tlsVersion = info.tlsVersion
                record.hasEch = info.hasEch
                core.reporter.markDirty(record)
                if (record.sni != null && core.checkConnection(record) == Verdict.BLOCK) {
                    block(REASON_POLICY)
                    return false
                }
            }
            QuicParseResult.NotQuic -> quic = null
            QuicParseResult.NeedMoreData -> if (quicDatagrams >= tuning.quicInspectDatagrams) quic = null
        }
        return true
    }

    override fun onSelected(readyOps: Int) {
        if (phase != Phase.OPEN || readyOps and SelectionKey.OP_READ == 0) return
        val ch = channel ?: return
        val writer = core.writer
        val payloadOffset = writer.udpPayloadOffset(v6)
        val buffer = engine.receiveView
        val maxPayload = core.mtu - payloadOffset
        repeat(MAX_READS_PER_EVENT) {
            buffer.limit(buffer.capacity())
            buffer.position(payloadOffset)
            val n = try {
                ch.read(buffer)
            } catch (_: PortUnreachableException) {
                onUpstreamUnreachable()
                return
            } catch (_: IOException) {
                close(ConnectionState.FAILED, REASON_ERROR)
                return
            }
            if (n <= 0) return
            if (n > maxPayload) {
                // Larger than the TUN MTU: IPv4/IPv6 fragmentation towards the app is not supported.
                core.reporter.droppedPackets++
                return@repeat
            }
            dnsObserver?.onResponse(data = writer.buffer, offset = payloadOffset, length = n)
            val total = writer.udp(remote = remote, remotePort = remotePort, appPort = appPort, payloadLength = n)
            core.writeTun(total)
            record.bytesIn += n
            record.packetsIn++
            record.lastActivity = core.wallNow
            core.reporter.bytesIn += n
            core.reporter.markDirty(record)
            lastActivity = core.now
        }
    }

    // ── Policy and errors ────────────────────────────────────────────────────

    private fun recheckPolicy() {
        if (core.checkConnection(record) == Verdict.BLOCK) block(REASON_POLICY)
    }

    /** Stops relaying, tells the app (ICMP) and keeps the flow to absorb retries until idle. */
    private fun block(reason: String) {
        if (phase == Phase.BLOCKED || phase == Phase.CLOSED) return
        core.reporter.blockedConnections++
        closeChannel()
        pending = null
        pendingBytes = 0
        phase = Phase.BLOCKED
        sendUnreachableToApp()
        finishRecord(ConnectionState.BLOCKED, reason)
        rearm()
    }

    private fun onUpstreamUnreachable() {
        sendUnreachableToApp()
        close(ConnectionState.CLOSED, REASON_UNREACHABLE)
    }

    /**
     * Sends ICMP port unreachable quoting a synthesized copy of the app's datagram header: the
     * app's kernel only needs the quoted addresses and ports to find the socket.
     */
    private fun sendUnreachableToApp() {
        val quoted = engine.quoteScratch(v6)
        val ipLength = if (v6) IpPacket.IPV6_HEADER else IpPacket.IPV4_HEADER
        quoted.fill(0)
        if (v6) {
            quoted[0] = 0x60
            quoted.putU16(4, IpPacket.UDP_HEADER)
            quoted[6] = IpPacket.PROTO_UDP.toByte()
            quoted[7] = 64
            System.arraycopy(core.tunAddressV6, 0, quoted, 8, 16)
            System.arraycopy(remote, 0, quoted, 24, 16)
        } else {
            quoted[0] = 0x45
            quoted.putU16(2, IpPacket.IPV4_HEADER + IpPacket.UDP_HEADER)
            quoted[8] = 64
            quoted[9] = IpPacket.PROTO_UDP.toByte()
            System.arraycopy(core.tunAddressV4, 0, quoted, 12, 4)
            System.arraycopy(remote, 0, quoted, 16, 4)
        }
        quoted.putU16(ipLength, appPort)
        quoted.putU16(ipLength + 2, remotePort)
        quoted.putU16(ipLength + 4, IpPacket.UDP_HEADER)
        core.sendPortUnreachable(remote = remote, packet = quoted, offset = 0, length = ipLength + IpPacket.UDP_HEADER)
    }

    // ── Timers and teardown ──────────────────────────────────────────────────

    override fun onTimer(now: Long) {
        if (phase == Phase.CLOSED) return
        if (ownerDeadline != 0L && now >= ownerDeadline) {
            ownerDeadline = 0L
            if (phase == Phase.AWAIT_OWNER) decide()
            if (phase == Phase.CLOSED) return
        }
        if (now - lastActivity >= idleLimit) {
            close(ConnectionState.CLOSED, REASON_TIMEOUT)
            return
        }
        rearm()
    }

    private fun rearm() {
        if (phase == Phase.CLOSED) return
        var next = lastActivity + idleLimit
        if (ownerDeadline != 0L && ownerDeadline < next) next = ownerDeadline
        core.loop.timers.schedule(this, next)
    }

    /** Ends the flow; a blocked flow's record was already finished when it was blocked. */
    fun close(state: ConnectionState, reason: String) {
        if (phase == Phase.CLOSED) return
        val wasBlocked = phase == Phase.BLOCKED
        phase = Phase.CLOSED
        core.loop.timers.cancel(this)
        closeChannel()
        pending = null
        dnsObserver?.flush()
        if (!wasBlocked) finishRecord(state, reason)
        engine.remove(this)
    }

    private fun finishRecord(state: ConnectionState, reason: String) {
        record.state = state
        record.closeReason = reason
        record.endTime = core.wallNow
        core.reporter.markDirty(record)
        EngineLog.debug { "udp ${record.id} closed: $reason" }
    }

    private fun closeChannel() {
        selectionKey?.cancel()
        selectionKey = null
        channel?.let {
            try {
                it.close()
            } catch (_: IOException) {
            }
        }
        channel = null
    }

    private fun enqueue(p: IpPacket) {
        val length = p.payloadLength
        val queue = pending ?: ArrayDeque<ByteArray>(4).also { pending = it }
        if (queue.size >= tuning.udpPendingDatagrams || pendingBytes + length > tuning.udpPendingBytes) {
            core.reporter.droppedPackets++
            return
        }
        queue.addLast(p.data.copyOfRange(p.payloadOffset, p.payloadOffset + length))
        pendingBytes += length
    }

    companion object {
        const val DNS_PORT = 53
        const val QUIC_PORT = 443

        const val REASON_TIMEOUT = "timeout"
        const val REASON_POLICY = "policy"
        const val REASON_QUIC_BLOCKED = "quic_blocked"
        const val REASON_UNREACHABLE = "unreachable"
        const val REASON_CONNECT_FAILED = "connect_failed"
        const val REASON_ERROR = "error"
        const val REASON_EVICTED = "evicted"
        const val REASON_STOPPED = "stopped"

        private const val MAX_READS_PER_EVENT = 16
    }
}
