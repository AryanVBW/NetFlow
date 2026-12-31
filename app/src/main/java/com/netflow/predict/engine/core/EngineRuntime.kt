package com.netflow.predict.engine.core

import com.netflow.predict.engine.ConnectionOwnerResolver
import com.netflow.predict.engine.DeviceContext
import com.netflow.predict.engine.EngineConfig
import com.netflow.predict.engine.SocketProtector
import com.netflow.predict.engine.TrafficPolicy
import com.netflow.predict.engine.TrafficSink
import com.netflow.predict.engine.TunDevice
import com.netflow.predict.engine.dns.VirtualDnsServer
import com.netflow.predict.engine.loop.EngineLog
import com.netflow.predict.engine.loop.EventLoop
import com.netflow.predict.engine.loop.LoopHandler
import com.netflow.predict.engine.loop.PacketRing
import com.netflow.predict.engine.net.IpPacket
import com.netflow.predict.engine.net.ParseStatus
import com.netflow.predict.engine.report.ActiveCounts
import com.netflow.predict.engine.tcp.TcpEngine
import com.netflow.predict.engine.tcp.TcpSession
import com.netflow.predict.engine.udp.UdpEngine
import com.netflow.predict.engine.udp.UdpFlow
import java.nio.ByteBuffer

/**
 * Everything that runs on the event-loop thread: parses each TUN packet in place, ignores
 * anything not sent from the TUN address, drops (and counts) fragments, ICMP and other
 * protocols, and dispatches TCP and UDP to their tables. Coalesced TCP output is flushed at the
 * end of every loop iteration. [shutdown] resets every session and releases all sockets.
 */
internal class EngineRuntime(
    config: EngineConfig,
    tuning: EngineTuning,
    tun: TunDevice,
    protector: SocketProtector,
    ownerResolver: ConnectionOwnerResolver,
    policy: TrafficPolicy,
    device: DeviceContext,
    sink: TrafficSink,
    val ring: PacketRing,
) : LoopHandler, ActiveCounts {

    val loop = EventLoop(ring = ring, clock = tuning.clock, maxPacketsPerIteration = tuning.maxPacketsPerIteration)
    val core = EngineCore(
        config = config,
        tuning = tuning,
        tun = tun,
        protector = protector,
        policy = policy,
        device = device,
        sink = sink,
        loop = loop,
        ownerResolver = ownerResolver,
        counts = this,
    )
    private val dns = VirtualDnsServer(core)
    private val tcp = TcpEngine(core)
    private val udp = UdpEngine(core, dns)
    private val packet = IpPacket()
    private var errorsLogged = 0

    /** Runs the loop until stopped, then tears everything down. Called on the loop thread. */
    fun run() {
        core.reporter.start()
        try {
            loop.run(this)
        } finally {
            shutdown()
        }
    }

    override fun onPacket(buffer: ByteArray, length: Int, view: ByteBuffer) {
        val status = packet.parse(data = buffer, offset = 0, length = length)
        if (status != ParseStatus.OK) {
            if (status == ParseStatus.MALFORMED || packet.sourceEquals(tunAddress(packet.isV6))) {
                core.reporter.droppedPackets++
            }
            return
        }
        if (!packet.sourceEquals(tunAddress(packet.isV6))) return
        when (packet.protocol) {
            IpPacket.PROTO_TCP -> tcp.onPacket(packet, view)
            IpPacket.PROTO_UDP -> udp.onPacket(packet, view)
        }
    }

    override fun onIterationEnd() = tcp.flush()

    override fun onError(where: String, error: Throwable) {
        // Bounded so a recurring failure cannot flood logcat.
        if (errorsLogged < MAX_LOGGED_ERRORS) {
            errorsLogged++
            EngineLog.warn("engine error in $where", error)
        }
    }

    override fun activeTcp(): Int = tcp.activeCount

    override fun activeUdp(): Int = udp.activeCount

    private fun tunAddress(v6: Boolean): ByteArray = if (v6) core.tunAddressV6 else core.tunAddressV4

    private fun shutdown() {
        try {
            // Tasks still queued (late owner results, DNS updates) are dropped: nothing may start now.
            loop.updateTime()
            tcp.closeAll(TcpSession.REASON_STOPPED)
            udp.closeAll(UdpFlow.REASON_STOPPED)
            dns.closeAll()
            core.reporter.flushSnapshots(loop.now, force = true)
            core.reporter.stop()
        } catch (e: Exception) {
            EngineLog.warn("engine shutdown failed", e)
        } finally {
            loop.timers.clear()
            core.owners.shutdown()
            loop.close()
        }
    }

    private companion object {
        const val MAX_LOGGED_ERRORS = 50
    }
}
