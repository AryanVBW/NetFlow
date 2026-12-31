package com.netflow.predict.engine

import com.netflow.predict.engine.core.EngineCore
import com.netflow.predict.engine.core.EngineRuntime
import com.netflow.predict.engine.core.EngineTuning
import com.netflow.predict.engine.loop.EngineLog
import com.netflow.predict.engine.loop.PacketRing
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean

/**
 * User-space network engine: reads IP packets from the TUN device, terminates TCP and relays
 * UDP through protected sockets, forwards DNS, inspects traffic and reports to [sink].
 *
 * Threads:
 * 1. **TUN reader** — blocking [TunDevice.read] straight into the slots of a lock-free packet
 *    ring; parks when the ring is full (back-pressure) and wakes the loop only when it is about
 *    to block.
 * 2. **Event loop** — owns all session state, one `Selector` for every upstream socket, all
 *    timers and all TUN writes. It sleeps until the nearest timer deadline, so an idle device
 *    costs no CPU; [TrafficPolicy] and [TrafficSink] are called on this thread.
 * 3. **Owner lookups** — one thread calling [ConnectionOwnerResolver], posting results back.
 *
 * An engine instance runs once: [start], then [stop]. The TUN device is not closed by the
 * engine; close it after [stop] (closing also releases the reader thread). To restart capture,
 * stop this engine and create a new one, preferably with a freshly established TUN.
 */
class NetEngine internal constructor(
    private val tun: TunDevice,
    private val config: EngineConfig,
    private val protector: SocketProtector,
    private val ownerResolver: ConnectionOwnerResolver,
    private val policy: TrafficPolicy,
    private val device: DeviceContext,
    private val sink: TrafficSink,
    private val tuning: EngineTuning,
) {
    constructor(
        tun: TunDevice,
        config: EngineConfig,
        protector: SocketProtector,
        ownerResolver: ConnectionOwnerResolver,
        policy: TrafficPolicy,
        device: DeviceContext,
        sink: TrafficSink,
    ) : this(
        tun = tun,
        config = config,
        protector = protector,
        ownerResolver = ownerResolver,
        policy = policy,
        device = device,
        sink = sink,
        tuning = EngineTuning(),
    )

    @Volatile
    var isRunning: Boolean = false
        private set

    private val started = AtomicBoolean(false)
    private val stopped = AtomicBoolean(false)

    @Volatile
    private var runtime: EngineRuntime? = null

    @Volatile
    private var loopThread: Thread? = null

    /** Upstream resolvers set before [start]; applied when the loop starts. */
    @Volatile
    private var initialDns: List<InetSocketAddress> = config.upstreamDns

    /** IPv6 reachability set before [start]; applied when the loop starts. */
    @Volatile
    private var initialIpv6: Boolean = true

    /** Starts the engine threads and returns immediately. Subsequent calls do nothing. */
    fun start() {
        if (!started.compareAndSet(false, true) || stopped.get()) return
        val mtu = config.mtu.coerceIn(EngineCore.MIN_MTU, EngineCore.MAX_MTU)
        val ring = PacketRing(tuning.ringSlots, mtu)
        val rt = EngineRuntime(
            config = config,
            tuning = tuning,
            tun = tun,
            protector = protector,
            ownerResolver = ownerResolver,
            policy = policy,
            device = device,
            sink = sink,
            ring = ring,
        )
        rt.core.upstreamDns = initialDns
        rt.core.ipv6Reachable = config.ipv6Enabled && initialIpv6
        runtime = rt
        isRunning = true
        val loop = Thread({ runLoop(rt) }, "NetEngine-loop").apply { isDaemon = true }
        loopThread = loop
        loop.start()
        Thread({ readTun(rt) }, "NetEngine-tun").apply { isDaemon = true }.start()
        EngineLog.info("engine started (mtu $mtu, ipv6 ${config.ipv6Enabled})")
    }

    /**
     * Stops the engine, resets every session and releases sockets. Idempotent. Waits briefly for
     * the event loop to finish its teardown unless called from the loop itself.
     */
    fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        isRunning = false
        val rt = runtime ?: return
        rt.ring.close()
        rt.loop.requestStop()
        val loop = loopThread
        if (loop != null && loop !== Thread.currentThread()) {
            try {
                loop.join(STOP_JOIN_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        EngineLog.info("engine stopped")
    }

    /** Replaces the upstream resolvers (e.g. after the underlying network changed). Thread-safe. */
    fun updateUpstreamDns(servers: List<InetSocketAddress>) {
        val copy = servers.toList()
        initialDns = copy
        val rt = runtime ?: return
        rt.loop.post { rt.core.upstreamDns = copy }
    }

    /**
     * Tells the engine whether the underlying network has IPv6 connectivity (thread-safe). Without
     * it, AAAA lookups are answered with no addresses so apps use IPv4 immediately. IPv6 traffic is
     * still routed into the tunnel either way, so it never bypasses monitoring.
     */
    fun setIpv6Reachable(reachable: Boolean) {
        initialIpv6 = reachable
        val rt = runtime ?: return
        rt.loop.post { rt.core.ipv6Reachable = config.ipv6Enabled && reachable }
    }

    /** Latest engine-wide counters (refreshed once per second). Thread-safe. */
    fun currentStats(): EngineStats = runtime?.core?.reporter?.latestStats ?: EngineStats()

    // ── Threads ──────────────────────────────────────────────────────────────

    private fun runLoop(rt: EngineRuntime) {
        try {
            rt.run()
        } catch (e: Throwable) {
            EngineLog.warn("event loop terminated", e)
        } finally {
            isRunning = false
            rt.ring.close()
        }
    }

    private fun readTun(rt: EngineRuntime) {
        val ring = rt.ring
        while (true) {
            val slot = ring.acquire()
            if (slot < 0) return
            val length = try {
                tun.read(ring.buffer(slot))
            } catch (e: Exception) {
                EngineLog.warn("TUN read failed", e)
                -1
            }
            if (length < 0) {
                // The device was closed: nothing more can be relayed.
                if (!stopped.get()) {
                    isRunning = false
                    rt.loop.requestStop()
                }
                return
            }
            if (stopped.get()) return
            if (length == 0) continue
            ring.publish(slot, length)
            rt.loop.wakeIfSleeping()
        }
    }

    private companion object {
        const val STOP_JOIN_MS = 2_000L
    }
}
