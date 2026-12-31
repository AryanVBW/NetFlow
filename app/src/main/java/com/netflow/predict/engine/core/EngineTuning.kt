package com.netflow.predict.engine.core

import com.netflow.predict.engine.loop.EngineClock
import java.util.Random

/**
 * Internal limits and timeouts of the engine. Production uses the defaults; unit tests shorten
 * timeouts or shrink buffers to exercise edge cases quickly.
 */
internal data class EngineTuning(
    val clock: EngineClock = EngineClock.SYSTEM,
    /** Packets buffered between the TUN reader and the loop (power of two). */
    val ringSlots: Int = 256,
    val maxPacketsPerIteration: Int = 256,

    // ── TCP ──────────────────────────────────────────────────────────────────
    val tcpMaxSessions: Int = 4_096,
    /** Upstream→app bytes held per session (unacknowledged + unsent); reading pauses beyond it. */
    val tcpSendBufferBytes: Int = 256 * 1024,
    /** App→upstream bytes held per session; this is the receive window offered to the app. */
    val tcpReceiveBufferBytes: Int = 256 * 1024,
    val tcpInitialRtoMs: Long = 250L,
    val tcpMaxRtoMs: Long = 60_000L,
    val tcpRetransmitGiveUpMs: Long = 120_000L,
    val tcpConnectTimeoutMs: Long = 20_000L,
    /** SYN-ACK sent but the app never completed the handshake. */
    val tcpHandshakeTimeoutMs: Long = 60_000L,
    /** Idle limit once either side has sent FIN. */
    val tcpHalfClosedTimeoutMs: Long = 120_000L,
    /** Idle limit of established sessions; long because push sockets idle for many minutes. */
    val tcpIdleTimeoutMs: Long = 2 * 60 * 60_000L,
    /** Source of our initial sequence numbers (random; fixed in tests to exercise wraparound). */
    val tcpIsnSource: () -> Int = randomIsnSource(),

    /** Longest wait for the connection owner before deciding with an unknown UID. */
    val ownerWaitMs: Long = 250L,

    // ── UDP ──────────────────────────────────────────────────────────────────
    val udpMaxFlows: Int = 1_024,
    val udpDnsIdleMs: Long = 15_000L,
    val udpQuicIdleMs: Long = 120_000L,
    val udpIdleMs: Long = 60_000L,
    /** Datagrams queued per flow while the owner lookup and policy check run. */
    val udpPendingDatagrams: Int = 16,
    val udpPendingBytes: Int = 64 * 1024,
    val quicInspectDatagrams: Int = 6,

    // ── DNS ──────────────────────────────────────────────────────────────────
    /** Time before a forwarded query fails over to the next upstream resolver. */
    val dnsServerTimeoutMs: Long = 2_500L,
    val dnsMaxPendingQueries: Int = 1_024,
    val dnsCacheEntries: Int = 50_000,

    val statsIntervalMs: Long = 1_000L,
)

private fun randomIsnSource(): () -> Int {
    val random = Random()
    return { random.nextInt() }
}
