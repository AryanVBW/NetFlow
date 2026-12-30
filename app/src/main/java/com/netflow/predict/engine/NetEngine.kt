package com.netflow.predict.engine

import java.net.InetSocketAddress

/**
 * User-space network engine: reads IP packets from the TUN device, terminates TCP and relays
 * UDP through protected sockets, forwards DNS, inspects traffic and reports to [sink].
 * STUB: replaced by the engine implementation.
 */
class NetEngine(
    private val tun: TunDevice,
    private val config: EngineConfig,
    private val protector: SocketProtector,
    private val ownerResolver: ConnectionOwnerResolver,
    private val policy: TrafficPolicy,
    private val device: DeviceContext,
    private val sink: TrafficSink,
) {
    @Volatile
    var isRunning: Boolean = false
        private set

    /** Starts the engine threads and returns immediately. */
    fun start() {
        isRunning = true
    }

    /** Stops the engine, closes every session and releases sockets. Idempotent. */
    fun stop() {
        isRunning = false
    }

    /** Replaces the upstream resolvers (e.g. after the underlying network changed). Thread-safe. */
    fun updateUpstreamDns(servers: List<InetSocketAddress>) = Unit

    fun currentStats(): EngineStats = EngineStats()
}
