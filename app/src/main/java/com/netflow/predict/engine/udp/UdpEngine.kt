package com.netflow.predict.engine.udp

import com.netflow.predict.engine.AppProtocol
import com.netflow.predict.engine.ConnectionState
import com.netflow.predict.engine.Transport
import com.netflow.predict.engine.core.EngineCore
import com.netflow.predict.engine.dns.VirtualDnsServer
import com.netflow.predict.engine.loop.LruList
import com.netflow.predict.engine.net.FlowKey
import com.netflow.predict.engine.net.IpPacket
import java.nio.ByteBuffer

/**
 * Table of UDP flows with LRU eviction at `udpMaxFlows`. Datagrams to the virtual DNS address go
 * to the [VirtualDnsServer] (port 53) or are refused with ICMP; IPv6 is refused when disabled.
 */
internal class UdpEngine(private val core: EngineCore, private val dns: VirtualDnsServer) {

    private val flows = HashMap<FlowKey, UdpFlow>(INITIAL_CAPACITY)
    private val lru = LruList<UdpFlow>()
    private val probe = FlowKey()
    private val scratchV4 = ByteArray(4)
    private val scratchV6 = ByteArray(16)
    private val quoteV4 = ByteArray(IpPacket.IPV4_HEADER + IpPacket.UDP_HEADER)
    private val quoteV6 = ByteArray(IpPacket.IPV6_HEADER + IpPacket.UDP_HEADER)

    /** NIO view of the packet writer's buffer: upstream datagrams are read straight into place. */
    val receiveView: ByteBuffer = ByteBuffer.wrap(core.writer.buffer)

    val activeCount: Int get() = flows.size

    fun onPacket(p: IpPacket, view: ByteBuffer) {
        if (core.isVirtualDns(v6 = p.isV6, address = p.data, offset = p.dstAddressOffset)) {
            if (p.dstPort == VirtualDnsServer.DNS_PORT) dns.onQuery(p) else refuse(p)
            return
        }
        if (p.isV6 && !core.config.ipv6Enabled) {
            refuse(p)
            core.reporter.droppedPackets++
            return
        }
        val existing = flows[probe.set(p)]
        if (existing != null) {
            existing.onDatagram(p, view)
            return
        }
        if (flows.size >= core.tuning.udpMaxFlows) {
            lru.first()?.close(ConnectionState.CLOSED, UdpFlow.REASON_EVICTED)
        }
        val remote = p.data.copyOfRange(p.dstAddressOffset, p.dstAddressOffset + p.addressLength)
        val key = probe.copy()
        val record = core.newRecord(
            transport = Transport.UDP,
            v6 = p.isV6,
            appPort = p.srcPort,
            remote = remote,
            remotePort = p.dstPort,
            dnsName = core.dnsCache.lookup(v6 = key.v6, high = key.high, low = key.low, now = core.now),
        )
        if (p.dstPort == UdpFlow.DNS_PORT) record.appProtocol = AppProtocol.DNS
        val flow = UdpFlow(
            core = core,
            engine = this,
            key = key,
            remote = remote,
            remotePort = p.dstPort,
            appPort = p.srcPort,
            record = record,
        )
        flows[key] = flow
        lru.addLast(flow)
        flow.start()
        flow.onDatagram(p, view)
    }

    fun touch(flow: UdpFlow) = lru.moveToLast(flow)

    fun remove(flow: UdpFlow) {
        if (flows[flow.key] === flow) flows.remove(flow.key)
        lru.remove(flow)
    }

    /** Scratch buffer for the synthesized header quoted in ICMP errors (event loop only). */
    fun quoteScratch(v6: Boolean): ByteArray = if (v6) quoteV6 else quoteV4

    fun closeAll(reason: String) {
        for (flow in ArrayList(flows.values)) flow.close(ConnectionState.CLOSED, reason)
        flows.clear()
    }

    private fun refuse(p: IpPacket) {
        val remote = if (p.isV6) scratchV6 else scratchV4
        System.arraycopy(p.data, p.dstAddressOffset, remote, 0, remote.size)
        core.sendPortUnreachable(remote = remote, packet = p.data, offset = p.start, length = p.length)
    }

    private companion object {
        const val INITIAL_CAPACITY = 256
    }
}
