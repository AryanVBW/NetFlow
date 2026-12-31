package com.netflow.predict.engine.testing

import com.netflow.predict.engine.net.Checksum
import com.netflow.predict.engine.net.InetText
import com.netflow.predict.engine.net.IpPacket
import com.netflow.predict.engine.net.readU16
import com.netflow.predict.engine.net.putInt32
import com.netflow.predict.engine.net.putU16

/** Builds packets as an app behind the TUN interface would send them (for JVM tests). */
internal object TestPackets {
    val TUN_V4: ByteArray = requireNotNull(InetText.parseLiteral("10.215.173.1"))
    val TUN_V6: ByteArray = requireNotNull(InetText.parseLiteral("fd66:6e66:6c77::1"))
    val VIRTUAL_DNS_V4: ByteArray = requireNotNull(InetText.parseLiteral("10.215.173.2"))
    val VIRTUAL_DNS_V6: ByteArray = requireNotNull(InetText.parseLiteral("fd66:6e66:6c77::2"))
    val LOOPBACK_V4: ByteArray = byteArrayOf(127, 0, 0, 1)
    val LOOPBACK_V6: ByteArray = ByteArray(16).also { it[15] = 1 }

    private val EMPTY = ByteArray(0)

    fun synOptions(mss: Int = 1460, windowScale: Int? = null, sackPermitted: Boolean = false): ByteArray {
        val out = ArrayList<Byte>()
        out.add(2)
        out.add(4)
        out.add((mss ushr 8).toByte())
        out.add(mss.toByte())
        if (sackPermitted) {
            out.add(4)
            out.add(2)
        }
        if (windowScale != null) {
            out.add(1)
            out.add(3)
            out.add(3)
            out.add(windowScale.toByte())
        }
        while (out.size % 4 != 0) out.add(1)
        return out.toByteArray()
    }

    fun tcp(
        src: ByteArray,
        srcPort: Int,
        dst: ByteArray,
        dstPort: Int,
        seq: Int,
        ack: Int,
        flags: Int,
        window: Int = 65_535,
        payload: ByteArray = EMPTY,
        options: ByteArray = EMPTY,
    ): ByteArray {
        val headerLength = 20 + options.size
        val segment = ByteArray(headerLength + payload.size)
        segment.putU16(0, srcPort)
        segment.putU16(2, dstPort)
        segment.putInt32(4, seq)
        segment.putInt32(8, ack)
        segment[12] = ((headerLength / 4) shl 4).toByte()
        segment[13] = flags.toByte()
        segment.putU16(14, window)
        System.arraycopy(options, 0, segment, 20, options.size)
        System.arraycopy(payload, 0, segment, headerLength, payload.size)
        return ip(IpPacket.PROTO_TCP, src, dst, segment, checksumOffset = 16)
    }

    fun udp(src: ByteArray, srcPort: Int, dst: ByteArray, dstPort: Int, payload: ByteArray): ByteArray {
        val datagram = ByteArray(8 + payload.size)
        datagram.putU16(0, srcPort)
        datagram.putU16(2, dstPort)
        datagram.putU16(4, datagram.size)
        System.arraycopy(payload, 0, datagram, 8, payload.size)
        return ip(IpPacket.PROTO_UDP, src, dst, datagram, checksumOffset = 6)
    }

    /** Wraps [transport] in an IPv4 or IPv6 header (by address size) and fills its checksum. */
    fun ip(protocol: Int, src: ByteArray, dst: ByteArray, transport: ByteArray, checksumOffset: Int): ByteArray {
        val v6 = src.size == 16
        val ipLength = if (v6) 40 else 20
        val packet = ByteArray(ipLength + transport.size)
        if (v6) {
            packet[0] = 0x60
            packet.putU16(4, transport.size)
            packet[6] = protocol.toByte()
            packet[7] = 64
            System.arraycopy(src, 0, packet, 8, 16)
            System.arraycopy(dst, 0, packet, 24, 16)
        } else {
            packet[0] = 0x45
            packet.putU16(2, packet.size)
            packet.putU16(6, 0x4000)
            packet[8] = 64
            packet[9] = protocol.toByte()
            System.arraycopy(src, 0, packet, 12, 4)
            System.arraycopy(dst, 0, packet, 16, 4)
            packet.putU16(10, Checksum.finish(Checksum.sum(packet, 0, 20)))
        }
        System.arraycopy(transport, 0, packet, ipLength, transport.size)
        val pseudo = Checksum.pseudoHeaderSum(
            packet = packet,
            srcOffset = if (v6) 8 else 12,
            dstOffset = if (v6) 24 else 16,
            addressLength = src.size,
            protocol = protocol,
            transportLength = transport.size,
        )
        var checksum = Checksum.finish(Checksum.sum(packet, ipLength, transport.size, pseudo))
        if (protocol == IpPacket.PROTO_UDP && checksum == 0) checksum = 0xFFFF
        packet.putU16(ipLength + checksumOffset, checksum)
        return packet
    }

    /** True when the IP header (IPv4) and TCP/UDP/ICMP checksums of [packet] verify. */
    fun checksumsValid(packet: ByteArray): Boolean {
        val v6 = (packet[0].toInt() ushr 4) == 6
        val ipLength = if (v6) 40 else (packet[0].toInt() and 0x0F) * 4
        if (!v6 && Checksum.finish(Checksum.sum(packet, 0, ipLength)) != 0) return false
        val protocol = if (v6) packet[6].toInt() and 0xFF else packet[9].toInt() and 0xFF
        val transportLength = if (v6) readU16(packet, 4) else readU16(packet, 2) - ipLength
        val pseudo = if (protocol == IpPacket.PROTO_ICMP) {
            0
        } else {
            Checksum.pseudoHeaderSum(
                packet = packet,
                srcOffset = if (v6) 8 else 12,
                dstOffset = if (v6) 24 else 16,
                addressLength = if (v6) 16 else 4,
                protocol = protocol,
                transportLength = transportLength,
            )
        }
        return Checksum.finish(Checksum.sum(packet, ipLength, transportLength, pseudo)) == 0
    }

    fun parse(packet: ByteArray): IpPacket = IpPacket().also { it.parse(packet, 0, packet.size) }
}
