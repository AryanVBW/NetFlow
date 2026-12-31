package com.netflow.predict.engine.net

/**
 * Compact identity of an app flow seen on the TUN interface. The app-side address is always the
 * TUN address, so only the app port and the remote endpoint are needed:
 * IPv4 addresses live in [low] (with [high] = 0), IPv6 addresses in [high] + [low].
 *
 * The event loop keeps one mutable probe instance for lookups ([set]) and stores immutable
 * copies ([copy]) as map keys, so lookups never allocate.
 */
internal class FlowKey(
    v6: Boolean = false,
    high: Long = 0,
    low: Long = 0,
    appPort: Int = 0,
    remotePort: Int = 0,
) {
    var v6: Boolean = v6
        private set
    var high: Long = high
        private set
    var low: Long = low
        private set
    var appPort: Int = appPort
        private set
    var remotePort: Int = remotePort
        private set

    /** Points this (probe) key at the flow of [packet]; returns this. */
    fun set(packet: IpPacket): FlowKey {
        v6 = packet.isV6
        if (v6) {
            high = packet.addressHigh(packet.dstAddressOffset)
            low = packet.addressLow(packet.dstAddressOffset)
        } else {
            high = 0
            low = packet.dstIpv4().toLong() and 0xFFFFFFFFL
        }
        appPort = packet.srcPort
        remotePort = packet.dstPort
        return this
    }

    fun copy(): FlowKey = FlowKey(v6 = v6, high = high, low = low, appPort = appPort, remotePort = remotePort)

    override fun equals(other: Any?): Boolean =
        other is FlowKey && other.low == low && other.high == high &&
            other.appPort == appPort && other.remotePort == remotePort && other.v6 == v6

    override fun hashCode(): Int {
        var h = (low xor (low ushr 32)).toInt()
        h = 31 * h + (high xor (high ushr 32)).toInt()
        h = 31 * h + ((appPort shl 16) or remotePort)
        return if (v6) h + 1 else h
    }

    override fun toString(): String = "FlowKey(v6=$v6, appPort=$appPort, remotePort=$remotePort)"
}
