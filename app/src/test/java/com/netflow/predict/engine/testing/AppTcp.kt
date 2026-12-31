package com.netflow.predict.engine.testing

import com.netflow.predict.engine.net.IpPacket
import com.netflow.predict.engine.net.TcpFlags
import java.io.ByteArrayOutputStream
import kotlin.random.Random

/**
 * Plays the app's TCP stack in front of the engine: sends segments through the [EngineHarness]
 * and tracks sequence numbers. Tests decide when to ACK so they can exercise flow control,
 * loss and retransmission.
 */
internal class AppTcp(
    private val harness: EngineHarness,
    val dst: ByteArray,
    val dstPort: Int,
    val srcPort: Int = Random.nextInt(20_000, 60_000),
    val src: ByteArray = if (dst.size == 16) TestPackets.TUN_V6 else TestPackets.TUN_V4,
    var window: Int = 65_535,
    private val windowScale: Int? = null,
    private val mss: Int = 1_460,
    val isn: Int = Random.nextInt(),
) {
    var sndNxt: Int = isn
        private set
    var rcvNxt: Int = 0
        private set

    /** In-order payload received so far. */
    val received = ByteArrayOutputStream()
    var finReceived = false
        private set

    /** Shift the engine announced in its SYN-ACK (0 without window scaling). */
    var peerShift = 0
        private set
    var peerMss = 0
        private set

    fun sendSyn() {
        harness.send(segment(TcpFlags.SYN, seq = isn, ack = 0, options = TestPackets.synOptions(mss, windowScale)))
        sndNxt = isn + 1
    }

    /** Completes the three-way handshake and returns the SYN-ACK. */
    fun connect(timeoutMs: Long = 3_000): IpPacket {
        sendSyn()
        val synAck = awaitSegment(timeoutMs)
        check(synAck.isSyn && synAck.isAck) { "expected SYN-ACK, got flags ${synAck.tcpFlags}" }
        check(synAck.ack == isn + 1) { "SYN-ACK acknowledges ${synAck.ack}, expected ${isn + 1}" }
        synAck.parseTcpOptions()
        peerShift = maxOf(synAck.windowScale, 0)
        peerMss = synAck.mss
        rcvNxt = synAck.seq + 1
        ack()
        return synAck
    }

    fun ack(window: Int = this.window) {
        harness.send(segment(TcpFlags.ACK, seq = sndNxt, ack = rcvNxt, window = window))
    }

    fun ackAt(ackNumber: Int, window: Int = this.window) {
        harness.send(segment(TcpFlags.ACK, seq = sndNxt, ack = ackNumber, window = window))
    }

    fun send(data: ByteArray, flags: Int = TcpFlags.ACK or TcpFlags.PSH) {
        harness.send(segment(flags, seq = sndNxt, ack = rcvNxt, payload = data))
        sndNxt += data.size
        if (flags and TcpFlags.FIN != 0) sndNxt += 1
    }

    fun fin() {
        harness.send(segment(TcpFlags.FIN or TcpFlags.ACK, seq = sndNxt, ack = rcvNxt))
        sndNxt += 1
    }

    fun rst() {
        harness.send(segment(TcpFlags.RST or TcpFlags.ACK, seq = sndNxt, ack = rcvNxt))
    }

    /** Next segment from the engine for this connection (any flags). */
    fun awaitSegment(timeoutMs: Long = 3_000): IpPacket =
        harness.await(timeoutMs) { it.protocol == IpPacket.PROTO_TCP && it.dstPort == srcPort && it.srcPort == dstPort }

    fun pollSegment(timeoutMs: Long): IpPacket? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) return null
            val p = harness.poll(remaining) ?: return null
            if (p.protocol == IpPacket.PROTO_TCP && p.dstPort == srcPort && p.srcPort == dstPort) return p
        }
    }

    /**
     * Accepts [p] if it is the next in-order data / FIN (returns true) and records it;
     * out-of-order or duplicate data is ignored (returns false).
     */
    fun accept(p: IpPacket): Boolean {
        if (p.seq != rcvNxt) return false
        if (p.payloadLength > 0) {
            received.write(p.data, p.payloadOffset, p.payloadLength)
            rcvNxt += p.payloadLength
        }
        if (p.isFin) {
            rcvNxt += 1
            finReceived = true
        }
        return p.payloadLength > 0 || p.isFin
    }

    /** Engine window advertised in [p], in bytes. */
    fun windowOf(p: IpPacket): Int = p.window shl peerShift

    private fun segment(
        flags: Int,
        seq: Int,
        ack: Int,
        window: Int = this.window,
        payload: ByteArray = ByteArray(0),
        options: ByteArray = ByteArray(0),
    ): ByteArray = TestPackets.tcp(
        src = src,
        srcPort = srcPort,
        dst = dst,
        dstPort = dstPort,
        seq = seq,
        ack = ack,
        flags = flags,
        window = window,
        payload = payload,
        options = options,
    )
}
