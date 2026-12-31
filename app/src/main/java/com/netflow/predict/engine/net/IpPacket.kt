package com.netflow.predict.engine.net

/** Outcome of [IpPacket.parse]. */
internal enum class ParseStatus {
    /** TCP or UDP over IPv4/IPv6 with a consistent header chain. */
    OK,
    /** Truncated or self-inconsistent headers. */
    MALFORMED,
    /** IPv4/IPv6 fragment (the engine does not reassemble; local stacks rarely fragment). */
    FRAGMENT,
    /** ICMP, ESP, AH or any other transport the engine cannot relay. */
    UNSUPPORTED,
}

/**
 * Mutable, allocation-free view of one IP packet. A single instance is re-pointed at every
 * packet the event loop processes; all offsets are absolute indices into [data].
 *
 * IPv6 hop-by-hop, routing and destination-options extension headers are skipped; fragments,
 * ESP and AH are reported so the caller can drop and count them.
 */
internal class IpPacket {
    var data: ByteArray = EMPTY
        private set
    var start = 0
        private set
    /** End index (exclusive) of the IP packet; trailing bytes beyond the IP length are ignored. */
    var end = 0
        private set

    var version = 0
        private set
    var protocol = 0
        private set
    var srcAddressOffset = 0
        private set
    var dstAddressOffset = 0
        private set
    var transportOffset = 0
        private set

    // ── Transport (TCP and UDP) ──────────────────────────────────────────────
    var srcPort = 0
        private set
    var dstPort = 0
        private set
    var payloadOffset = 0
        private set
    var payloadLength = 0
        private set

    // ── TCP only ─────────────────────────────────────────────────────────────
    var seq = 0
        private set
    var ack = 0
        private set
    var tcpFlags = 0
        private set
    var window = 0
        private set
    var tcpHeaderLength = 0
        private set

    // ── TCP options (parsed by [parseTcpOptions], meaningful on SYN only) ────
    /** Advertised MSS, or -1 when absent. */
    var mss = -1
        private set
    /** Window-scale shift (clamped to 14), or -1 when the option is absent. */
    var windowScale = -1
        private set
    var sackPermitted = false
        private set

    val isV6: Boolean get() = version == 6
    val addressLength: Int get() = if (version == 6) 16 else 4
    val length: Int get() = end - start

    val isSyn: Boolean get() = tcpFlags and TcpFlags.SYN != 0
    val isAck: Boolean get() = tcpFlags and TcpFlags.ACK != 0
    val isFin: Boolean get() = tcpFlags and TcpFlags.FIN != 0
    val isRst: Boolean get() = tcpFlags and TcpFlags.RST != 0

    /** Parses the IP and transport headers of `data[offset until offset + length]`. */
    fun parse(data: ByteArray, offset: Int, length: Int): ParseStatus {
        this.data = data
        start = offset
        end = offset
        protocol = 0
        payloadLength = 0
        if (length < 1 || offset < 0 || offset + length > data.size) return ParseStatus.MALFORMED
        version = (data[offset].toInt() ushr 4) and 0x0F
        val status = when (version) {
            4 -> parseIpv4(length)
            6 -> parseIpv6(length)
            else -> ParseStatus.MALFORMED
        }
        if (status != ParseStatus.OK) return status
        return when (protocol) {
            PROTO_TCP -> parseTcp()
            PROTO_UDP -> parseUdp()
            else -> ParseStatus.UNSUPPORTED
        }
    }

    /** IPv4 destination as a 32-bit value (valid for IPv4 packets). */
    fun dstIpv4(): Int = readInt(data, dstAddressOffset)

    /** High / low 64 bits of an IPv6 address at [addressOffset]. */
    fun addressHigh(addressOffset: Int): Long = readLong(data, addressOffset)

    fun addressLow(addressOffset: Int): Long = readLong(data, addressOffset + 8)

    /** True when the source address equals [address] (4 or 16 bytes). */
    fun sourceEquals(address: ByteArray): Boolean = rangeEquals(srcAddressOffset, address)

    fun destinationEquals(address: ByteArray): Boolean = rangeEquals(dstAddressOffset, address)

    /** Parses MSS, window-scale and SACK-permitted options of the current TCP segment. */
    fun parseTcpOptions() {
        mss = -1
        windowScale = -1
        sackPermitted = false
        var i = transportOffset + TCP_MIN_HEADER
        val optionsEnd = transportOffset + tcpHeaderLength
        while (i < optionsEnd) {
            val kind = data[i].toInt() and 0xFF
            if (kind == OPT_END) return
            if (kind == OPT_NOP) {
                i++
                continue
            }
            if (i + 1 >= optionsEnd) return
            val len = data[i + 1].toInt() and 0xFF
            if (len < 2 || i + len > optionsEnd) return
            when (kind) {
                OPT_MSS -> if (len == 4) mss = readU16(data, i + 2)
                OPT_WINDOW_SCALE -> if (len == 3) windowScale = minOf(data[i + 2].toInt() and 0xFF, MAX_WINDOW_SCALE)
                OPT_SACK_PERMITTED -> if (len == 2) sackPermitted = true
            }
            i += len
        }
    }

    // ── Internals ────────────────────────────────────────────────────────────

    private fun parseIpv4(length: Int): ParseStatus {
        if (length < IPV4_HEADER) return ParseStatus.MALFORMED
        val ihl = (data[start].toInt() and 0x0F) * 4
        if (ihl < IPV4_HEADER || ihl > length) return ParseStatus.MALFORMED
        val totalLength = readU16(data, start + 2)
        if (totalLength < ihl || totalLength > length) return ParseStatus.MALFORMED
        end = start + totalLength
        protocol = data[start + 9].toInt() and 0xFF
        srcAddressOffset = start + 12
        dstAddressOffset = start + 16
        transportOffset = start + ihl
        val fragment = readU16(data, start + 6)
        if (fragment and (IPV4_MORE_FRAGMENTS or IPV4_FRAGMENT_OFFSET_MASK) != 0) return ParseStatus.FRAGMENT
        return ParseStatus.OK
    }

    private fun parseIpv6(length: Int): ParseStatus {
        if (length < IPV6_HEADER) return ParseStatus.MALFORMED
        val payload = readU16(data, start + 4)
        if (IPV6_HEADER + payload > length) return ParseStatus.MALFORMED
        end = start + IPV6_HEADER + payload
        srcAddressOffset = start + 8
        dstAddressOffset = start + 24
        var next = data[start + 6].toInt() and 0xFF
        var pos = start + IPV6_HEADER
        var hops = 0
        while (true) {
            when (next) {
                PROTO_TCP, PROTO_UDP -> break
                EXT_HOP_BY_HOP, EXT_ROUTING, EXT_DEST_OPTIONS -> {
                    if (pos + 8 > end || ++hops > MAX_EXTENSION_HEADERS) return ParseStatus.MALFORMED
                    val headerLength = ((data[pos + 1].toInt() and 0xFF) + 1) * 8
                    if (pos + headerLength > end) return ParseStatus.MALFORMED
                    next = data[pos].toInt() and 0xFF
                    pos += headerLength
                }
                EXT_FRAGMENT -> return ParseStatus.FRAGMENT
                else -> {
                    protocol = next
                    return ParseStatus.UNSUPPORTED
                }
            }
        }
        protocol = next
        transportOffset = pos
        return ParseStatus.OK
    }

    private fun parseTcp(): ParseStatus {
        val t = transportOffset
        if (t + TCP_MIN_HEADER > end) return ParseStatus.MALFORMED
        val headerLength = ((data[t + 12].toInt() ushr 4) and 0x0F) * 4
        if (headerLength < TCP_MIN_HEADER || t + headerLength > end) return ParseStatus.MALFORMED
        srcPort = readU16(data, t)
        dstPort = readU16(data, t + 2)
        seq = readInt(data, t + 4)
        ack = readInt(data, t + 8)
        tcpFlags = data[t + 13].toInt() and 0xFF
        window = readU16(data, t + 14)
        tcpHeaderLength = headerLength
        payloadOffset = t + headerLength
        payloadLength = end - payloadOffset
        return ParseStatus.OK
    }

    private fun parseUdp(): ParseStatus {
        val t = transportOffset
        if (t + UDP_HEADER > end) return ParseStatus.MALFORMED
        val udpLength = readU16(data, t + 4)
        if (udpLength < UDP_HEADER || t + udpLength > end) return ParseStatus.MALFORMED
        srcPort = readU16(data, t)
        dstPort = readU16(data, t + 2)
        tcpFlags = 0
        payloadOffset = t + UDP_HEADER
        payloadLength = udpLength - UDP_HEADER
        return ParseStatus.OK
    }

    private fun rangeEquals(offset: Int, address: ByteArray): Boolean {
        if (address.size != addressLength) return false
        for (i in address.indices) if (data[offset + i] != address[i]) return false
        return true
    }

    companion object {
        const val PROTO_ICMP = 1
        const val PROTO_TCP = 6
        const val PROTO_UDP = 17
        const val PROTO_ICMPV6 = 58

        const val IPV4_HEADER = 20
        const val IPV6_HEADER = 40
        const val TCP_MIN_HEADER = 20
        const val UDP_HEADER = 8

        const val MAX_WINDOW_SCALE = 14

        private const val IPV4_MORE_FRAGMENTS = 0x2000
        private const val IPV4_FRAGMENT_OFFSET_MASK = 0x1FFF
        private const val EXT_HOP_BY_HOP = 0
        private const val EXT_ROUTING = 43
        private const val EXT_FRAGMENT = 44
        private const val EXT_DEST_OPTIONS = 60
        private const val MAX_EXTENSION_HEADERS = 8

        private const val OPT_END = 0
        private const val OPT_NOP = 1
        private const val OPT_MSS = 2
        private const val OPT_WINDOW_SCALE = 3
        private const val OPT_SACK_PERMITTED = 4

        private val EMPTY = ByteArray(0)
    }
}

/** TCP header flag bits. */
internal object TcpFlags {
    const val FIN = 0x01
    const val SYN = 0x02
    const val RST = 0x04
    const val PSH = 0x08
    const val ACK = 0x10
}

// ── Big-endian helpers ───────────────────────────────────────────────────────

internal fun readU16(data: ByteArray, offset: Int): Int =
    ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

internal fun readInt(data: ByteArray, offset: Int): Int =
    ((data[offset].toInt() and 0xFF) shl 24) or
        ((data[offset + 1].toInt() and 0xFF) shl 16) or
        ((data[offset + 2].toInt() and 0xFF) shl 8) or
        (data[offset + 3].toInt() and 0xFF)

internal fun readLong(data: ByteArray, offset: Int): Long =
    (readInt(data, offset).toLong() shl 32) or (readInt(data, offset + 4).toLong() and 0xFFFFFFFFL)

/** Stores the low 16 bits of [value] big-endian at [offset]. */
internal fun ByteArray.putU16(offset: Int, value: Int) {
    this[offset] = (value ushr 8).toByte()
    this[offset + 1] = value.toByte()
}

/** Stores [value] big-endian at [offset]. */
internal fun ByteArray.putInt32(offset: Int, value: Int) {
    this[offset] = (value ushr 24).toByte()
    this[offset + 1] = (value ushr 16).toByte()
    this[offset + 2] = (value ushr 8).toByte()
    this[offset + 3] = value.toByte()
}
