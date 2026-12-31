package com.netflow.predict.engine.net

/**
 * Builds IPv4/IPv6 packets addressed to the app (source = remote endpoint, destination = TUN
 * address) into one reusable [buffer]. Callers place the transport payload at
 * [tcpPayloadOffset] / [udpPayloadOffset] first, then call [tcp] / [udp] to fill the headers in
 * front of it, and finally write `buffer[0 until returned length]` to the TUN device.
 *
 * Not thread-safe: owned by the event loop.
 */
internal class PacketWriter(
    bufferSize: Int,
    private val tunAddressV4: ByteArray,
    private val tunAddressV6: ByteArray,
) {
    val buffer = ByteArray(bufferSize)
    private var ipId = 0

    fun ipHeaderLength(v6: Boolean): Int = if (v6) IpPacket.IPV6_HEADER else IpPacket.IPV4_HEADER

    fun tcpPayloadOffset(v6: Boolean, optionsLength: Int = 0): Int =
        ipHeaderLength(v6) + IpPacket.TCP_MIN_HEADER + optionsLength

    fun udpPayloadOffset(v6: Boolean): Int = ipHeaderLength(v6) + IpPacket.UDP_HEADER

    /**
     * Writes IP + TCP headers for a segment whose [payloadLength] payload bytes are already at
     * [tcpPayloadOffset]. A non-negative [mss] / [windowScale] adds that option (SYN-ACK only).
     * @return the total packet length.
     */
    fun tcp(
        remote: ByteArray,
        remotePort: Int,
        appPort: Int,
        seq: Int,
        ack: Int,
        flags: Int,
        window: Int,
        payloadLength: Int,
        mss: Int = -1,
        windowScale: Int = -1,
    ): Int {
        val v6 = remote.size == 16
        val optionsLength = (if (mss >= 0) 4 else 0) + (if (windowScale >= 0) 4 else 0)
        val ipLength = ipHeaderLength(v6)
        val t = ipLength
        val tcpLength = IpPacket.TCP_MIN_HEADER + optionsLength + payloadLength
        val b = buffer
        b.putU16(t, remotePort)
        b.putU16(t + 2, appPort)
        b.putInt32(t + 4, seq)
        b.putInt32(t + 8, ack)
        b[t + 12] = (((IpPacket.TCP_MIN_HEADER + optionsLength) / 4) shl 4).toByte()
        b[t + 13] = flags.toByte()
        b.putU16(t + 14, window.coerceIn(0, 0xFFFF))
        b.putU16(t + 16, 0)
        b.putU16(t + 18, 0)
        var o = t + IpPacket.TCP_MIN_HEADER
        if (mss >= 0) {
            b[o] = 2
            b[o + 1] = 4
            b.putU16(o + 2, mss.coerceIn(0, 0xFFFF))
            o += 4
        }
        if (windowScale >= 0) {
            b[o] = 1
            b[o + 1] = 3
            b[o + 2] = 3
            b[o + 3] = windowScale.toByte()
        }
        writeIpHeader(v6 = v6, remote = remote, protocol = IpPacket.PROTO_TCP, transportLength = tcpLength)
        val sum = Checksum.pseudoHeaderSum(
            packet = b,
            srcOffset = srcOffset(v6),
            dstOffset = dstOffset(v6),
            addressLength = remote.size,
            protocol = IpPacket.PROTO_TCP,
            transportLength = tcpLength,
        )
        b.putU16(t + 16, Checksum.finish(Checksum.sum(data = b, offset = t, length = tcpLength, initial = sum)))
        return ipLength + tcpLength
    }

    /**
     * Writes IP + UDP headers for a datagram whose payload is already at [udpPayloadOffset].
     * @return the total packet length.
     */
    fun udp(remote: ByteArray, remotePort: Int, appPort: Int, payloadLength: Int): Int {
        val v6 = remote.size == 16
        val ipLength = ipHeaderLength(v6)
        val t = ipLength
        val udpLength = IpPacket.UDP_HEADER + payloadLength
        val b = buffer
        b.putU16(t, remotePort)
        b.putU16(t + 2, appPort)
        b.putU16(t + 4, udpLength)
        b.putU16(t + 6, 0)
        writeIpHeader(v6 = v6, remote = remote, protocol = IpPacket.PROTO_UDP, transportLength = udpLength)
        val sum = Checksum.pseudoHeaderSum(
            packet = b,
            srcOffset = srcOffset(v6),
            dstOffset = dstOffset(v6),
            addressLength = remote.size,
            protocol = IpPacket.PROTO_UDP,
            transportLength = udpLength,
        )
        var checksum = Checksum.finish(Checksum.sum(data = b, offset = t, length = udpLength, initial = sum))
        // A computed UDP checksum of zero is transmitted as all ones (RFC 768, RFC 8200 §8.1).
        if (checksum == 0) checksum = 0xFFFF
        b.putU16(t + 6, checksum)
        return ipLength + udpLength
    }

    /**
     * Builds an ICMP (type 3 code 3) or ICMPv6 (type 1 code 4) "port unreachable" error for the
     * offending packet `original[offset until offset + length]`, quoting as much of it as the
     * minimum MTU allows (RFC 1812 §4.3.2.3, RFC 4443 §3.1). The error appears to come from
     * the packet's destination ([remote]).
     * @return the total packet length.
     */
    fun icmpPortUnreachable(remote: ByteArray, original: ByteArray, offset: Int, length: Int): Int {
        val v6 = remote.size == 16
        val ipLength = ipHeaderLength(v6)
        val maxTotal = if (v6) IPV6_MIN_MTU else IPV4_ICMP_MAX
        val quoted = minOf(length, maxTotal - ipLength - ICMP_HEADER, buffer.size - ipLength - ICMP_HEADER)
        val t = ipLength
        val b = buffer
        val icmpLength = ICMP_HEADER + quoted
        b[t] = (if (v6) 1 else 3).toByte()
        b[t + 1] = (if (v6) 4 else 3).toByte()
        b.putU16(t + 2, 0)
        b.putInt32(t + 4, 0)
        System.arraycopy(original, offset, b, t + ICMP_HEADER, quoted)
        val protocol = if (v6) IpPacket.PROTO_ICMPV6 else IpPacket.PROTO_ICMP
        writeIpHeader(v6 = v6, remote = remote, protocol = protocol, transportLength = icmpLength)
        val initial = if (v6) {
            Checksum.pseudoHeaderSum(
                packet = b,
                srcOffset = srcOffset(true),
                dstOffset = dstOffset(true),
                addressLength = 16,
                protocol = protocol,
                transportLength = icmpLength,
            )
        } else {
            0
        }
        b.putU16(t + 2, Checksum.finish(Checksum.sum(data = b, offset = t, length = icmpLength, initial = initial)))
        return ipLength + icmpLength
    }

    // ── Internals ────────────────────────────────────────────────────────────

    private fun srcOffset(v6: Boolean) = if (v6) 8 else 12

    private fun dstOffset(v6: Boolean) = if (v6) 24 else 16

    private fun writeIpHeader(v6: Boolean, remote: ByteArray, protocol: Int, transportLength: Int) {
        val b = buffer
        if (v6) {
            b[0] = 0x60
            b[1] = 0
            b[2] = 0
            b[3] = 0
            b.putU16(4, transportLength)
            b[6] = protocol.toByte()
            b[7] = HOP_LIMIT.toByte()
            System.arraycopy(remote, 0, b, 8, 16)
            System.arraycopy(tunAddressV6, 0, b, 24, 16)
        } else {
            b[0] = 0x45
            b[1] = 0
            b.putU16(2, IpPacket.IPV4_HEADER + transportLength)
            ipId = (ipId + 1) and 0xFFFF
            b.putU16(4, ipId)
            b.putU16(6, IPV4_DONT_FRAGMENT)
            b[8] = HOP_LIMIT.toByte()
            b[9] = protocol.toByte()
            b.putU16(10, 0)
            System.arraycopy(remote, 0, b, 12, 4)
            System.arraycopy(tunAddressV4, 0, b, 16, 4)
            b.putU16(10, Checksum.finish(Checksum.sum(data = b, offset = 0, length = IpPacket.IPV4_HEADER)))
        }
    }

    private companion object {
        const val HOP_LIMIT = 64
        const val IPV4_DONT_FRAGMENT = 0x4000
        const val ICMP_HEADER = 8
        const val IPV4_ICMP_MAX = 576
        const val IPV6_MIN_MTU = 1280
    }
}
