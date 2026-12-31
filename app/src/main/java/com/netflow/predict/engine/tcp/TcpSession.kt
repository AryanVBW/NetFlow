package com.netflow.predict.engine.tcp

import com.netflow.predict.engine.AppProtocol
import com.netflow.predict.engine.ConnectionOwnerResolver
import com.netflow.predict.engine.ConnectionState
import com.netflow.predict.engine.HttpRequestEvent
import com.netflow.predict.engine.Transport
import com.netflow.predict.engine.Verdict
import com.netflow.predict.engine.core.EngineCore
import com.netflow.predict.engine.dpi.HttpRequestInfo
import com.netflow.predict.engine.dpi.SensitiveDataScanner
import com.netflow.predict.engine.dpi.TlsClientHelloInfo
import com.netflow.predict.engine.inspect.StreamInspector
import com.netflow.predict.engine.inspect.hostWithoutPort
import com.netflow.predict.engine.loop.EngineLog
import com.netflow.predict.engine.loop.LruNode
import com.netflow.predict.engine.loop.SelectHandler
import com.netflow.predict.engine.net.ByteQueue
import com.netflow.predict.engine.net.FlowKey
import com.netflow.predict.engine.net.IpPacket
import com.netflow.predict.engine.net.TcpFlags
import com.netflow.predict.engine.owner.OwnerListener
import com.netflow.predict.engine.report.ConnectionRecord
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SelectionKey
import java.nio.channels.SocketChannel

/**
 * One app TCP connection, terminated locally and relayed over a protected upstream socket.
 *
 * Towards the app this is the server side of a TCP connection written against RFC 793/9293:
 *
 * - **Handshake.** The SYN-ACK is sent only after the owner lookup (≤ `ownerWaitMs`), the policy
 *   check and a successful upstream connect, so refusals and unreachable servers surface to the
 *   app as an immediate RST (preserving Happy Eyeballs fallbacks). SYN retransmissions are
 *   absorbed while connecting and answered with the same SYN-ACK afterwards.
 * - **Options.** MSS is always sent (MTU − headers). Window scaling is used only when the app
 *   offered it (RFC 7323 §2.2). SACK and timestamps are not negotiated: the TUN path is local
 *   and practically lossless, and duplicate-ACK fast retransmit covers isolated losses.
 * - **App → upstream.** In-order data is accepted up to the free space of the upstream buffer,
 *   which is exactly the receive window advertised, so the right window edge never retracts.
 *   Overlaps are trimmed; duplicates, keep-alive and window probes are re-ACKed; out-of-order
 *   segments are dropped with a duplicate ACK. ACKs are coalesced to one per loop iteration.
 * - **Upstream → app.** Data read upstream stays queued until the app ACKs it. Segments are
 *   at most the app's MSS and never exceed its (scaled) window; reading pauses while the queue
 *   is full. Loss recovery: RTO starting at `tcpInitialRtoMs` with exponential backoff (giving
 *   up after `tcpRetransmitGiveUpMs`), fast retransmit after three duplicate ACKs and NewReno-
 *   style retransmission on partial ACKs (RFC 6582) without congestion-window reduction, which
 *   would only slow a local link. A zero window is probed Linux-style (an ACK with
 *   `SND.UNA − 1`), which forces the app to report its current window.
 * - **Close.** App FIN → ACK, flush, `shutdownOutput()` upstream. Upstream EOF → FIN to the app
 *   after the queued data. The session ends once both directions are closed and our FIN is
 *   acknowledged. Resets propagate both ways (upstream via `SO_LINGER 0`).
 *
 * All methods run on the event loop.
 */
internal class TcpSession(
    private val core: EngineCore,
    private val engine: TcpEngine,
    val key: FlowKey,
    private val remote: ByteArray,
    private val remotePort: Int,
    private val appPort: Int,
    /** Relay to the first upstream resolver instead of [remote] (connections to the virtual DNS IP). */
    private val toVirtualDns: Boolean,
    val record: ConnectionRecord,
    private val appIsn: Int,
    appMss: Int,
    appWindowScale: Int,
    appSynWindow: Int,
    /** SACK-permitted was offered by the app (recorded; SACK is not negotiated, see class KDoc). */
    val appOfferedSack: Boolean,
) : LruNode(), SelectHandler, OwnerListener, StreamInspector.Listener {

    enum class Phase { AWAIT_OWNER, CONNECTING, SYN_RECEIVED, ESTABLISHED, CLOSED }

    var phase = Phase.AWAIT_OWNER
        private set

    private val tuning = core.tuning
    private val v6 = remote.size == 16
    private val headerOverhead = (if (v6) IpPacket.IPV6_HEADER else IpPacket.IPV4_HEADER) + IpPacket.TCP_MIN_HEADER

    // ── Receive side (app → upstream) ────────────────────────────────────────
    private var rcvNxt = appIsn + 1
    /** Right edge of the receive window last advertised to the app. */
    private var advertisedEdge = rcvNxt
    /** RCV.NXT carried by the last segment we sent (to avoid redundant final ACKs). */
    private var lastAckSent = appIsn
    private var appFinReceived = false
    private var upstreamOutputShut = false
    private val windowScalingAgreed = appWindowScale >= 0
    private val ourShift = if (windowScalingAgreed) shiftFor(tuning.tcpReceiveBufferBytes) else 0
    private val ourMss = core.mtu - headerOverhead

    // ── Send side (upstream → app) ───────────────────────────────────────────
    private val iss = engine.nextIsn()
    private var sndUna = iss
    /** Next new data byte to send; the FIN (if sent) occupies sequence number [sndNxt]. */
    private var sndNxt = iss + 1
    private var sndWl1 = appIsn
    private var sndWl2 = iss
    private val appShift = if (windowScalingAgreed) appWindowScale else 0
    /** App receive window in bytes (already scaled). */
    private var appWindow: Long = appSynWindow.toLong()
    /** Largest window the app ever advertised, for sender silly-window avoidance. */
    private var maxAppWindow: Long = appWindow
    private val sendMss = minOf(if (appMss > 0) appMss else defaultMss(), core.mtu - headerOverhead).coerceAtLeast(MIN_MSS)
    private var upstreamEof = false
    private var finSent = false
    private var finAcked = false

    private val toApp = ByteQueue(core.pool)
    private val toUpstream = ByteQueue(core.pool)

    // ── Timers (monotonic ms, 0 = inactive) ──────────────────────────────────
    private var ownerDeadline = 0L
    private var connectDeadline = 0L
    private var rtoDeadline = 0L
    private var persistDeadline = 0L
    private var rto = tuning.tcpInitialRtoMs
    private var persistInterval = tuning.tcpInitialRtoMs
    private var lastActivity = core.now
    /** Last packet from the app; retransmission gives up only when the app has gone silent. */
    private var lastAppActivity = core.now

    // ── Loss recovery ────────────────────────────────────────────────────────
    private var duplicateAcks = 0
    private var inRecovery = false
    private var recoveryPoint = 0

    // ── Upstream socket and bookkeeping ──────────────────────────────────────
    private var channel: SocketChannel? = null
    private var selectionKey: SelectionKey? = null
    private var ackPending = false
    internal var flushQueued = false
    private var inspector: StreamInspector? = when (record.appProtocol) {
        AppProtocol.DNS -> null
        else -> StreamInspector(this)
    }

    // ── Lifecycle ────────────────────────────────────────────────────────────

    /** Starts the owner lookup; the policy check and upstream connect follow [onOwnerResolved]. */
    fun start() {
        ownerDeadline = core.now + tuning.ownerWaitMs
        record.ownerWaitUntil = ownerDeadline
        rearmTimer()
        val local = if (v6) core.tunAddressV6 else core.tunAddressV4
        core.owners.request(
            transport = Transport.TCP,
            localAddress = local,
            localPort = appPort,
            remoteAddress = remote,
            remotePort = remotePort,
            listener = this,
        )
    }

    override fun onOwnerResolved(uid: Int) {
        record.ownerWaitUntil = 0L
        if (uid != ConnectionOwnerResolver.UID_UNKNOWN && uid != record.uid) {
            record.uid = uid
            markDirty()
        }
        when (phase) {
            Phase.AWAIT_OWNER -> {
                ownerDeadline = 0L
                decideAndConnect()
            }
            Phase.CLOSED -> Unit
            // The lookup finished after the deadline: enforce per-app rules now.
            else -> if (uid != ConnectionOwnerResolver.UID_UNKNOWN) recheckPolicy()
        }
    }

    private fun decideAndConnect() {
        if (remotePort == DOT_PORT && core.blockPrivateDnsProbe()) {
            core.reporter.blockedConnections++
            refuse(ConnectionState.BLOCKED, REASON_DOT_BLOCKED)
            return
        }
        if (core.checkConnection(record) == Verdict.BLOCK) {
            core.reporter.blockedConnections++
            refuse(ConnectionState.BLOCKED, REASON_POLICY)
            return
        }
        connectUpstream()
    }

    private fun connectUpstream() {
        val target = upstreamTarget() ?: run {
            refuse(ConnectionState.FAILED, REASON_NO_DNS_SERVER)
            return
        }
        phase = Phase.CONNECTING
        val ch = try {
            SocketChannel.open()
        } catch (e: IOException) {
            EngineLog.warn("socket open failed", e)
            refuse(ConnectionState.FAILED, REASON_ERROR)
            return
        }
        channel = ch
        try {
            ch.configureBlocking(false)
            if (!core.protector.protect(ch.socket())) {
                EngineLog.warn("protect() refused a TCP socket")
                refuse(ConnectionState.FAILED, REASON_ERROR)
                return
            }
            ch.socket().tcpNoDelay = true
            ch.socket().keepAlive = true
            val connected = ch.connect(target)
            selectionKey = ch.register(core.loop.selector, if (connected) 0 else SelectionKey.OP_CONNECT, this)
            if (connected) {
                onUpstreamConnected()
            } else {
                connectDeadline = core.now + tuning.tcpConnectTimeoutMs
                rearmTimer()
            }
        } catch (e: Exception) {
            // IOException (unreachable, refused), UnresolvedAddress/UnsupportedAddressType, SecurityException.
            EngineLog.debug { "connect to ${record.dstIp}:${record.dstPort} failed: ${e.javaClass.simpleName}" }
            refuse(ConnectionState.FAILED, REASON_CONNECT_FAILED)
        }
    }

    private fun upstreamTarget(): InetSocketAddress? =
        if (toVirtualDns) {
            core.upstreamDns.firstOrNull()
        } else {
            InetSocketAddress(InetAddress.getByAddress(remote), remotePort)
        }

    private fun onUpstreamConnected() {
        connectDeadline = 0L
        phase = Phase.SYN_RECEIVED
        updateInterest()
        sendSynAck()
        rearmTimer()
    }

    // ── Selector events ──────────────────────────────────────────────────────

    override fun onSelected(readyOps: Int) {
        if (phase == Phase.CLOSED) return
        if (readyOps and SelectionKey.OP_CONNECT != 0) {
            finishConnect()
            if (phase == Phase.CLOSED) return
        }
        if (readyOps and SelectionKey.OP_WRITE != 0) {
            writeUpstream()
            if (phase == Phase.CLOSED) return
        }
        if (readyOps and SelectionKey.OP_READ != 0) readUpstream()
    }

    private fun finishConnect() {
        val ch = channel ?: return
        try {
            if (ch.finishConnect()) onUpstreamConnected()
        } catch (e: IOException) {
            EngineLog.debug { "connect to ${record.dstIp}:${record.dstPort} failed: ${e.javaClass.simpleName}" }
            refuse(ConnectionState.FAILED, REASON_CONNECT_FAILED)
        }
    }

    private fun readUpstream() {
        val ch = channel ?: return
        val space = tuning.tcpSendBufferBytes - toApp.size
        if (space <= 0) {
            updateInterest()
            return
        }
        val n = try {
            toApp.readFrom(ch, space)
        } catch (_: IOException) {
            abort(ConnectionState.CLOSED, REASON_RST_REMOTE)
            return
        }
        if (n > 0) {
            record.bytesIn += n
            core.reporter.bytesIn += n
            touch()
            pumpToApp()
        } else if (n < 0) {
            upstreamEof = true
            touch()
            pumpToApp()
        }
        if (phase == Phase.CLOSED) return
        updateInterest()
        maybeFinish()
    }

    private fun writeUpstream() {
        val ch = channel ?: return
        try {
            toUpstream.writeTo(ch)
        } catch (_: IOException) {
            abort(ConnectionState.CLOSED, REASON_RST_REMOTE)
            return
        }
        updateInterest()
        shutdownUpstreamIfDrained()
        if (phase == Phase.CLOSED) return
        maybeSendWindowUpdate()
    }

    // ── Segments from the app ────────────────────────────────────────────────

    /** Handles a segment of this connection; [view] wraps the packet buffer for zero-copy writes. */
    fun onSegment(p: IpPacket, view: ByteBuffer) {
        if (phase == Phase.CLOSED) return
        touch()
        lastAppActivity = core.now
        if (p.isRst) {
            onAppReset(p.seq)
            return
        }
        if (p.isSyn) {
            onRepeatedSyn(p.seq)
            return
        }
        when (phase) {
            Phase.AWAIT_OWNER, Phase.CONNECTING, Phase.CLOSED -> return
            Phase.SYN_RECEIVED -> {
                if (!p.isAck || p.ack != iss + 1) return
                establish()
            }
            Phase.ESTABLISHED -> if (!p.isAck) return
        }
        if (!processAck(p)) return
        processPayload(p, view)
        if (phase != Phase.CLOSED) maybeFinish()
    }

    /** True when a SYN with [isn] may replace this session (the app reused the port after closing). */
    fun canBeReplacedBy(isn: Int): Boolean =
        isn != appIsn && phase == Phase.ESTABLISHED && appFinReceived && (finSent || upstreamEof)

    private fun establish() {
        phase = Phase.ESTABLISHED
        sndUna = iss + 1
        sndNxt = iss + 1
        record.state = ConnectionState.OPEN
        markDirty()
    }

    private fun onRepeatedSyn(seq: Int) {
        when (phase) {
            Phase.AWAIT_OWNER, Phase.CONNECTING, Phase.CLOSED -> Unit
            Phase.SYN_RECEIVED -> if (seq == appIsn) sendSynAck()
            // RFC 5961 §4: answer an unexpected SYN with a challenge ACK.
            Phase.ESTABLISHED -> requestAck()
        }
    }

    private fun onAppReset(seq: Int) {
        val acceptable = when (phase) {
            Phase.AWAIT_OWNER, Phase.CONNECTING, Phase.SYN_RECEIVED -> true
            Phase.ESTABLISHED -> Seq.ge(seq, rcvNxt - 1) && Seq.le(seq, rcvNxt + maxOf(receiveWindow(), 1))
            Phase.CLOSED -> false
        }
        if (acceptable) finish(state = ConnectionState.CLOSED, reason = REASON_RST_APP, resetUpstream = true)
    }

    /** ACK processing; returns false when the segment must be dropped. */
    private fun processAck(p: IpPacket): Boolean {
        val ack = p.ack
        val sndMax = sndNxt + (if (finSent) 1 else 0)
        if (Seq.gt(ack, sndMax)) {
            // Acknowledges data never sent: reply with an ACK and drop (RFC 793 §3.9).
            requestAck()
            return false
        }
        val window = p.window.toLong() shl appShift
        if (Seq.gt(ack, sndUna)) {
            onNewAck(ack)
        } else if (ack == sndUna && p.payloadLength == 0 && !p.isFin && window == appWindow && hasUnacked()) {
            onDuplicateAck()
        }
        // RFC 9293 §3.10.7.4: only segments newer than the last window update may change it.
        if (Seq.ge(ack, sndUna) && (Seq.lt(sndWl1, p.seq) || (sndWl1 == p.seq && Seq.le(sndWl2, ack)))) {
            appWindow = window
            if (window > maxAppWindow) maxAppWindow = window
            sndWl1 = p.seq
            sndWl2 = ack
            if (appWindow > 0L) {
                persistDeadline = 0L
                persistInterval = tuning.tcpInitialRtoMs
            }
        }
        pumpToApp()
        return phase != Phase.CLOSED
    }

    private fun onNewAck(ack: Int) {
        val ackedData = if (Seq.ge(ack, sndNxt)) sndNxt - sndUna else ack - sndUna
        if (ackedData > 0) toApp.discard(ackedData)
        if (finSent && ack == sndNxt + 1) finAcked = true
        sndUna = ack
        duplicateAcks = 0
        rto = tuning.tcpInitialRtoMs
        if (inRecovery) {
            if (Seq.ge(ack, recoveryPoint)) inRecovery = false else retransmitHead()
        }
        rtoDeadline = if (hasUnacked()) core.now + rto else 0L
        if (rtoDeadline != 0L) armTimer(rtoDeadline)
        updateInterest()
    }

    private fun onDuplicateAck() {
        duplicateAcks++
        if (duplicateAcks == FAST_RETRANSMIT_THRESHOLD && !inRecovery) {
            inRecovery = true
            recoveryPoint = sndNxt + (if (finSent) 1 else 0)
            retransmitHead()
        }
    }

    private fun processPayload(p: IpPacket, view: ByteBuffer) {
        val length = p.payloadLength
        val fin = p.isFin
        if (length == 0 && !fin) {
            // Keep-alive or zero-window probe (sequence below RCV.NXT) or a future pure ACK.
            if (p.seq != rcvNxt) requestAck()
            return
        }
        if (appFinReceived) {
            requestAck()
            return
        }
        var seq = p.seq
        var offset = p.payloadOffset
        var remaining = length
        if (Seq.lt(seq, rcvNxt)) {
            val overlap = rcvNxt - seq
            if (overlap >= remaining) {
                val finIsNew = fin && seq + remaining == rcvNxt
                if (!finIsNew) {
                    requestAck()
                    return
                }
                remaining = 0
            } else {
                offset += overlap
                remaining -= overlap
            }
            seq = rcvNxt
        }
        if (seq != rcvNxt) {
            // Out of order: drop and send a duplicate ACK so the app retransmits.
            requestAck()
            return
        }
        val accepted = minOf(remaining, receiveWindow())
        if (accepted > 0) {
            deliverUpstream(data = p.data, offset = offset, length = accepted, view = view)
            if (phase == Phase.CLOSED) return
            rcvNxt += accepted
        }
        if (accepted < remaining) {
            requestAck()
            return
        }
        if (fin) {
            rcvNxt += 1
            appFinReceived = true
            shutdownUpstreamIfDrained()
        }
        requestAck()
    }

    private fun deliverUpstream(data: ByteArray, offset: Int, length: Int, view: ByteBuffer) {
        inspector?.let {
            it.onClientData(data = data, offset = offset, length = length)
            if (it.isDone) inspector = null
            if (phase == Phase.CLOSED) return
        }
        record.bytesOut += length
        record.packetsOut++
        core.reporter.bytesOut += length
        markDirty()
        val ch = channel ?: return
        var written = 0
        if (toUpstream.isEmpty()) {
            try {
                view.limit(offset + length)
                view.position(offset)
                written = ch.write(view)
            } catch (_: IOException) {
                abort(ConnectionState.CLOSED, REASON_RST_REMOTE)
                return
            }
        }
        if (written < length) {
            toUpstream.append(src = data, offset = offset + written, length = length - written)
            updateInterest()
        }
    }

    private fun shutdownUpstreamIfDrained() {
        if (!appFinReceived || upstreamOutputShut || !toUpstream.isEmpty()) return
        upstreamOutputShut = true
        try {
            channel?.shutdownOutput()
        } catch (_: IOException) {
            // The upstream side is already gone; the read side reports it.
        }
        maybeFinish()
    }

    // ── Sending to the app ───────────────────────────────────────────────────

    /** Sends queued upstream data within the app's window, then our FIN once upstream is done. */
    private fun pumpToApp() {
        if (phase != Phase.ESTABLISHED || finSent) return
        while (true) {
            val inFlight = sndNxt - sndUna
            val unsent = toApp.size - inFlight
            if (unsent <= 0) break
            val windowLeft = appWindow - inFlight
            if (windowLeft <= 0L) {
                if (inFlight == 0) startPersist()
                break
            }
            val length = minOf(sendMss.toLong(), unsent.toLong(), windowLeft).toInt()
            // Sender silly-window avoidance (RFC 9293 §3.8.6.2.1): with data in flight, send a short
            // segment only if it empties the queue or fills at least half the largest window seen.
            if (length < sendMss && length < unsent && inFlight > 0 && length < maxAppWindow / 2) break
            sendSegment(seq = sndNxt, queueOffset = inFlight, length = length, fin = false)
            sndNxt += length
            record.packetsIn++
            if (rtoDeadline == 0L) {
                rtoDeadline = core.now + rto
                armTimer(rtoDeadline)
            }
        }
        if (upstreamEof && toApp.size == sndNxt - sndUna) {
            finSent = true
            sendSegment(seq = sndNxt, queueOffset = toApp.size, length = 0, fin = true)
            if (rtoDeadline == 0L) {
                rtoDeadline = core.now + rto
                armTimer(rtoDeadline)
            }
        }
    }

    private fun sendSegment(seq: Int, queueOffset: Int, length: Int, fin: Boolean) {
        val writer = core.writer
        if (length > 0) {
            toApp.copyTo(position = queueOffset, dst = writer.buffer, dstOffset = writer.tcpPayloadOffset(v6), length = length)
        }
        var flags = TcpFlags.ACK
        if (fin) flags = flags or TcpFlags.FIN
        if (length > 0 && queueOffset + length == toApp.size) flags = flags or TcpFlags.PSH
        val window = windowField()
        val total = writer.tcp(
            remote = remote,
            remotePort = remotePort,
            appPort = appPort,
            seq = seq,
            ack = rcvNxt,
            flags = flags,
            window = window,
            payloadLength = length,
        )
        core.writeTun(total)
        advertisedEdge = rcvNxt + (window shl ourShift)
        lastAckSent = rcvNxt
        ackPending = false
    }

    private fun sendSynAck() {
        val window = minOf(receiveWindow(), 0xFFFF)
        val total = core.writer.tcp(
            remote = remote,
            remotePort = remotePort,
            appPort = appPort,
            seq = iss,
            ack = rcvNxt,
            flags = TcpFlags.SYN or TcpFlags.ACK,
            window = window,
            payloadLength = 0,
            mss = ourMss,
            windowScale = if (windowScalingAgreed) ourShift else -1,
        )
        core.writeTun(total)
        advertisedEdge = rcvNxt + window
        lastAckSent = rcvNxt
    }

    private fun sendPureAck(seq: Int = sndNxt + (if (finSent) 1 else 0)) {
        val window = windowField()
        val total = core.writer.tcp(
            remote = remote,
            remotePort = remotePort,
            appPort = appPort,
            seq = seq,
            ack = rcvNxt,
            flags = TcpFlags.ACK,
            window = window,
            payloadLength = 0,
        )
        core.writeTun(total)
        advertisedEdge = rcvNxt + (window shl ourShift)
        lastAckSent = rcvNxt
        ackPending = false
    }

    /** Sends an RST so the app's socket fails immediately. */
    private fun sendResetToApp() {
        val total = when (phase) {
            Phase.AWAIT_OWNER, Phase.CONNECTING -> core.writer.tcp(
                remote = remote,
                remotePort = remotePort,
                appPort = appPort,
                seq = 0,
                ack = appIsn + 1,
                flags = TcpFlags.RST or TcpFlags.ACK,
                window = 0,
                payloadLength = 0,
            )
            Phase.SYN_RECEIVED, Phase.ESTABLISHED -> core.writer.tcp(
                remote = remote,
                remotePort = remotePort,
                appPort = appPort,
                seq = if (phase == Phase.SYN_RECEIVED) iss + 1 else sndNxt + (if (finSent) 1 else 0),
                ack = rcvNxt,
                flags = TcpFlags.RST or TcpFlags.ACK,
                window = 0,
                payloadLength = 0,
            )
            Phase.CLOSED -> return
        }
        core.writeTun(total)
    }

    /** Called once per loop iteration when [requestFlush] queued this session. */
    fun flush() {
        flushQueued = false
        if (phase != Phase.ESTABLISHED) {
            ackPending = false
            return
        }
        pumpToApp()
        if (ackPending && phase == Phase.ESTABLISHED) sendPureAck()
    }

    private fun requestAck() {
        ackPending = true
        requestFlush()
    }

    private fun requestFlush() {
        if (flushQueued) return
        flushQueued = true
        engine.queueFlush(this)
    }

    private fun maybeSendWindowUpdate() {
        if (phase != Phase.ESTABLISHED) return
        val potentialEdge = rcvNxt + (windowField() shl ourShift)
        val threshold = minOf(tuning.tcpReceiveBufferBytes / 2, ourMss)
        if (potentialEdge - advertisedEdge >= threshold) requestAck()
    }

    // ── Retransmission and persist ───────────────────────────────────────────

    private fun retransmitHead() {
        val inFlight = sndNxt - sndUna
        if (inFlight > 0) {
            sendSegment(seq = sndUna, queueOffset = 0, length = minOf(sendMss, inFlight), fin = false)
        } else if (finSent && !finAcked) {
            sendSegment(seq = sndNxt, queueOffset = toApp.size, length = 0, fin = true)
        }
    }

    private fun onRetransmitTimeout(now: Long) {
        rtoDeadline = 0L
        if (!hasUnacked()) return
        // Give up only on a silent app: duplicate ACKs or zero-window replies prove it is alive.
        if (now - lastAppActivity >= tuning.tcpRetransmitGiveUpMs) {
            abort(ConnectionState.CLOSED, REASON_TIMEOUT)
            return
        }
        inRecovery = true
        recoveryPoint = sndNxt + (if (finSent) 1 else 0)
        duplicateAcks = 0
        retransmitHead()
        rto = minOf(rto * 2, tuning.tcpMaxRtoMs)
        rtoDeadline = now + rto
    }

    private fun startPersist() {
        if (persistDeadline != 0L) return
        persistDeadline = core.now + persistInterval
        armTimer(persistDeadline)
    }

    private fun onPersistTimeout(now: Long) {
        persistDeadline = 0L
        if (phase != Phase.ESTABLISHED || appWindow > 0L || toApp.size <= sndNxt - sndUna) return
        sendPureAck(seq = sndUna - 1)
        persistInterval = minOf(persistInterval * 2, tuning.tcpMaxRtoMs)
        persistDeadline = now + persistInterval
    }

    override fun onTimer(now: Long) {
        if (phase == Phase.CLOSED) return
        if (ownerDeadline != 0L && now >= ownerDeadline) {
            ownerDeadline = 0L
            if (phase == Phase.AWAIT_OWNER) decideAndConnect()
            if (phase == Phase.CLOSED) return
        }
        if (connectDeadline != 0L && now >= connectDeadline) {
            connectDeadline = 0L
            if (phase == Phase.CONNECTING) {
                refuse(ConnectionState.FAILED, REASON_CONNECT_TIMEOUT)
                return
            }
        }
        if (rtoDeadline != 0L && now >= rtoDeadline) {
            onRetransmitTimeout(now)
            if (phase == Phase.CLOSED) return
        }
        if (persistDeadline != 0L && now >= persistDeadline) onPersistTimeout(now)
        if (now - lastActivity >= idleLimit()) {
            abort(ConnectionState.CLOSED, REASON_TIMEOUT)
            return
        }
        rearmTimer()
    }

    private fun idleLimit(): Long = when (phase) {
        Phase.AWAIT_OWNER, Phase.CONNECTING -> tuning.ownerWaitMs + tuning.tcpConnectTimeoutMs * 2
        Phase.SYN_RECEIVED -> tuning.tcpHandshakeTimeoutMs
        Phase.ESTABLISHED -> if (appFinReceived || upstreamEof) tuning.tcpHalfClosedTimeoutMs else tuning.tcpIdleTimeoutMs
        Phase.CLOSED -> Long.MAX_VALUE
    }

    private fun rearmTimer() {
        if (phase == Phase.CLOSED) return
        var next = lastActivity + idleLimit()
        if (ownerDeadline != 0L && ownerDeadline < next) next = ownerDeadline
        if (connectDeadline != 0L && connectDeadline < next) next = connectDeadline
        if (rtoDeadline != 0L && rtoDeadline < next) next = rtoDeadline
        if (persistDeadline != 0L && persistDeadline < next) next = persistDeadline
        core.loop.timers.schedule(this, next)
    }

    private fun armTimer(deadline: Long) = core.loop.timers.scheduleNoLaterThan(this, deadline)

    // ── Inspection results ───────────────────────────────────────────────────

    override fun onTlsClientHello(info: TlsClientHelloInfo) {
        record.sni = info.sni?.lowercase()
        record.alpn = info.alpn
        record.tlsVersion = info.tlsVersion
        record.hasEch = info.hasEch
        if (record.appProtocol == AppProtocol.UNKNOWN) record.appProtocol = AppProtocol.TLS
        markDirty()
        if (record.sni != null) recheckPolicy()
    }

    override fun onHttpRequest(info: HttpRequestInfo, body: ByteArray?, bodyLength: Int) {
        val host = info.host?.let { hostWithoutPort(it) }
        if (record.appProtocol == AppProtocol.UNKNOWN) record.appProtocol = AppProtocol.HTTP
        val firstHost = record.httpHost == null && host != null
        if (firstHost) record.httpHost = host
        markDirty()
        val findings = try {
            SensitiveDataScanner.scan(info, body, 0, bodyLength)
        } catch (e: Exception) {
            EngineLog.warn("PII scan failed", e)
            emptyList()
        }
        core.reporter.onHttpRequest(
            HttpRequestEvent(
                connectionId = record.id,
                timestamp = core.wallNow,
                uid = record.uid,
                method = info.method,
                host = host,
                path = info.target.take(MAX_PATH_LENGTH),
                userAgent = info.userAgent,
                contentType = info.contentType,
                contentLength = info.contentLength,
                headerNames = info.headers.map { it.first },
                findings = findings,
            ),
        )
        if (firstHost) recheckPolicy()
    }

    private fun recheckPolicy() {
        if (phase == Phase.CLOSED) return
        if (core.checkConnection(record) == Verdict.BLOCK) {
            core.reporter.blockedConnections++
            abort(ConnectionState.BLOCKED, REASON_POLICY)
        }
    }

    // ── Teardown ─────────────────────────────────────────────────────────────

    /** Resets both sides, e.g. on policy block, timeout, eviction or engine stop. */
    fun abort(state: ConnectionState, reason: String) {
        if (phase == Phase.CLOSED) return
        sendResetToApp()
        finish(state = state, reason = reason, resetUpstream = true)
    }

    /** Ends a session whose app side is already closed (port reuse) without sending anything. */
    fun closeQuietly() = finish(state = ConnectionState.CLOSED, reason = REASON_FIN, resetUpstream = false)

    /** Rejects the connection before the handshake completed: RST to the app. */
    private fun refuse(state: ConnectionState, reason: String) = abort(state, reason)

    private fun maybeFinish() {
        if (phase != Phase.ESTABLISHED) return
        if (appFinReceived && upstreamOutputShut && upstreamEof && finAcked) {
            // Acknowledge the app's FIN before the session disappears.
            if (lastAckSent != rcvNxt) sendPureAck()
            finish(state = ConnectionState.CLOSED, reason = REASON_FIN, resetUpstream = false)
        }
    }

    private fun finish(state: ConnectionState, reason: String, resetUpstream: Boolean) {
        if (phase == Phase.CLOSED) return
        phase = Phase.CLOSED
        core.loop.timers.cancel(this)
        selectionKey?.cancel()
        channel?.let { ch ->
            if (resetUpstream) {
                try {
                    if (ch.isConnected) ch.socket().setSoLinger(true, 0)
                } catch (_: Exception) {
                }
            }
            try {
                ch.close()
            } catch (_: IOException) {
            }
        }
        channel = null
        selectionKey = null
        toApp.clear()
        toUpstream.clear()
        inspector = null
        record.state = state
        record.closeReason = reason
        record.endTime = core.wallNow
        markDirty()
        engine.remove(this)
        EngineLog.debug { "tcp ${record.id} closed: $reason" }
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private fun updateInterest() {
        if (phase == Phase.CLOSED) return
        val ops = if (phase == Phase.CONNECTING) {
            SelectionKey.OP_CONNECT
        } else {
            var o = 0
            if (!upstreamEof && toApp.size < tuning.tcpSendBufferBytes) o = o or SelectionKey.OP_READ
            if (!toUpstream.isEmpty()) o = o or SelectionKey.OP_WRITE
            o
        }
        core.loop.interest(selectionKey, ops)
    }

    private fun receiveWindow(): Int = (tuning.tcpReceiveBufferBytes - toUpstream.size).coerceAtLeast(0)

    private fun windowField(): Int = minOf(receiveWindow() ushr ourShift, 0xFFFF)

    private fun hasUnacked(): Boolean = Seq.gt(sndNxt + (if (finSent) 1 else 0), sndUna)

    private fun touch() {
        lastActivity = core.now
        record.lastActivity = core.wallNow
        engine.touch(this)
    }

    private fun markDirty() = core.reporter.markDirty(record)

    private fun defaultMss(): Int = if (v6) DEFAULT_MSS_V6 else DEFAULT_MSS_V4

    companion object {
        const val DOT_PORT = 853
        const val DNS_PORT = 53

        const val REASON_FIN = "fin"
        const val REASON_RST_APP = "rst_app"
        const val REASON_RST_REMOTE = "rst_remote"
        const val REASON_TIMEOUT = "timeout"
        const val REASON_POLICY = "policy"
        const val REASON_DOT_BLOCKED = "dot_blocked"
        const val REASON_CONNECT_FAILED = "connect_failed"
        const val REASON_CONNECT_TIMEOUT = "connect_timeout"
        const val REASON_EVICTED = "evicted"
        const val REASON_STOPPED = "stopped"
        const val REASON_ERROR = "error"
        const val REASON_NO_DNS_SERVER = "no_dns_server"

        private const val FAST_RETRANSMIT_THRESHOLD = 3
        private const val DEFAULT_MSS_V4 = 536
        private const val DEFAULT_MSS_V6 = 1_220
        private const val MIN_MSS = 64
        private const val MAX_PATH_LENGTH = 2_048

        /** Smallest window-scale shift that lets [bufferBytes] be advertised (RFC 7323 §2.3). */
        fun shiftFor(bufferBytes: Int): Int {
            var shift = 0
            while (shift < IpPacket.MAX_WINDOW_SCALE && (0xFFFFL shl shift) < bufferBytes) shift++
            return shift
        }
    }
}
