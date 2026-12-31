package com.netflow.predict.engine.net

import com.netflow.predict.engine.testing.TestPackets
import com.netflow.predict.engine.testing.TestPackets.TUN_V4
import com.netflow.predict.engine.testing.TestPackets.TUN_V6
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class PacketCodecTest {

    private val remoteV4 = byteArrayOf(93.toByte(), 184.toByte(), 216.toByte(), 34)
    private val remoteV6 = requireNotNull(InetText.parseLiteral("2606:2800:220:1:248:1893:25c8:1946"))
    private val writer = PacketWriter(70_000, TUN_V4, TUN_V6)

    // ── Checksum ─────────────────────────────────────────────────────────────

    @Test
    fun `checksum matches the RFC 1071 example`() {
        val data = byteArrayOf(0x00, 0x01, 0xF2.toByte(), 0x03, 0xF4.toByte(), 0xF5.toByte(), 0xF6.toByte(), 0xF7.toByte())
        assertEquals(0x220D, Checksum.finish(Checksum.sum(data, 0, data.size)))
    }

    @Test
    fun `checksum handles odd lengths and large inputs`() {
        val random = Random(7)
        repeat(50) {
            val data = ByteArray(random.nextInt(70_000) + 1).also(random::nextBytes)
            val split = random.nextInt(data.size)
            val whole = Checksum.finish(Checksum.sum(data, 0, data.size))
            // Summing an even-length prefix and the rest separately must give the same result.
            val even = split and 1.inv()
            val combined = Checksum.finish(Checksum.sum(data, even, data.size - even, Checksum.sum(data, 0, even)))
            assertEquals(whole, combined)
        }
    }

    // ── Parsing ──────────────────────────────────────────────────────────────

    @Test
    fun `parses an IPv4 TCP SYN with options`() {
        val options = TestPackets.synOptions(mss = 1400, windowScale = 7, sackPermitted = true)
        val bytes = TestPackets.tcp(TUN_V4, 40_000, remoteV4, 443, seq = -5, ack = 0, flags = TcpFlags.SYN, window = 64_240, options = options)
        val p = IpPacket()
        assertEquals(ParseStatus.OK, p.parse(bytes, 0, bytes.size))
        assertEquals(4, p.version)
        assertEquals(IpPacket.PROTO_TCP, p.protocol)
        assertEquals(40_000, p.srcPort)
        assertEquals(443, p.dstPort)
        assertEquals(-5, p.seq)
        assertTrue(p.isSyn)
        assertFalse(p.isAck)
        assertEquals(64_240, p.window)
        assertEquals(0, p.payloadLength)
        assertTrue(p.sourceEquals(TUN_V4))
        assertTrue(p.destinationEquals(remoteV4))
        p.parseTcpOptions()
        assertEquals(1400, p.mss)
        assertEquals(7, p.windowScale)
        assertTrue(p.sackPermitted)
    }

    @Test
    fun `ignores trailing bytes beyond the IPv4 total length`() {
        val bytes = TestPackets.udp(TUN_V4, 5000, remoteV4, 53, byteArrayOf(1, 2, 3)) + ByteArray(10)
        val p = IpPacket()
        assertEquals(ParseStatus.OK, p.parse(bytes, 0, bytes.size))
        assertEquals(3, p.payloadLength)
        assertEquals(bytes.size - 10, p.length)
    }

    @Test
    fun `skips IPv6 extension headers before TCP`() {
        val segment = TestPackets.tcp(TUN_V6, 1234, remoteV6, 80, seq = 1, ack = 2, flags = TcpFlags.ACK, payload = byteArrayOf(9, 9))
        // Insert a hop-by-hop (8 bytes) and a destination-options header (16 bytes).
        val transport = segment.copyOfRange(40, segment.size)
        val ext = ByteArray(24)
        ext[0] = 60 // next: destination options
        ext[1] = 0 // 8 bytes
        ext[8] = 6 // next: TCP
        ext[9] = 1 // 16 bytes
        val packet = ByteArray(40 + ext.size + transport.size)
        System.arraycopy(segment, 0, packet, 0, 40)
        packet[6] = 0 // hop-by-hop
        packet.putU16(4, ext.size + transport.size)
        System.arraycopy(ext, 0, packet, 40, ext.size)
        System.arraycopy(transport, 0, packet, 64, transport.size)
        val p = IpPacket()
        assertEquals(ParseStatus.OK, p.parse(packet, 0, packet.size))
        assertEquals(IpPacket.PROTO_TCP, p.protocol)
        assertEquals(64, p.transportOffset)
        assertEquals(2, p.payloadLength)
        assertEquals(80, p.dstPort)
    }

    @Test
    fun `reports fragments and unsupported protocols`() {
        val udp = TestPackets.udp(TUN_V4, 5000, remoteV4, 53, ByteArray(4))
        val fragment = udp.copyOf().also { it.putU16(6, 0x2000) }
        assertEquals(ParseStatus.FRAGMENT, IpPacket().parse(fragment, 0, fragment.size))
        val offsetFragment = udp.copyOf().also { it.putU16(6, 0x0010) }
        assertEquals(ParseStatus.FRAGMENT, IpPacket().parse(offsetFragment, 0, offsetFragment.size))
        val icmp = udp.copyOf().also { it[9] = 1 }
        assertEquals(ParseStatus.UNSUPPORTED, IpPacket().parse(icmp, 0, icmp.size))

        val v6 = TestPackets.udp(TUN_V6, 5000, remoteV6, 53, ByteArray(4))
        val v6Fragment = v6.copyOf().also { it[6] = 44 }
        assertEquals(ParseStatus.FRAGMENT, IpPacket().parse(v6Fragment, 0, v6Fragment.size))
        val esp = v6.copyOf().also { it[6] = 50 }
        assertEquals(ParseStatus.UNSUPPORTED, IpPacket().parse(esp, 0, esp.size))
    }

    @Test
    fun `rejects truncated packets at every length without throwing`() {
        val packets = listOf(
            TestPackets.tcp(TUN_V4, 1, remoteV4, 2, 3, 4, TcpFlags.ACK, payload = ByteArray(5), options = TestPackets.synOptions()),
            TestPackets.udp(TUN_V6, 1, remoteV6, 2, ByteArray(7)),
        )
        for (packet in packets) {
            for (length in 0 until packet.size) {
                val status = IpPacket().parse(packet, 0, length)
                assertTrue("length $length", status == ParseStatus.MALFORMED)
            }
        }
    }

    @Test
    fun `random bytes never throw`() {
        val random = Random(42)
        val p = IpPacket()
        repeat(20_000) {
            val data = ByteArray(random.nextInt(120)).also(random::nextBytes)
            if (data.isNotEmpty()) data[0] = (if (random.nextBoolean()) 0x45 else 0x60).toByte()
            if (p.parse(data, 0, data.size) == ParseStatus.OK && p.protocol == IpPacket.PROTO_TCP) p.parseTcpOptions()
        }
    }

    // ── Building ─────────────────────────────────────────────────────────────

    @Test
    fun `builds valid IPv4 and IPv6 TCP segments`() {
        for (remote in listOf(remoteV4, remoteV6)) {
            val v6 = remote.size == 16
            val payload = ByteArray(1001) { it.toByte() }
            System.arraycopy(payload, 0, writer.buffer, writer.tcpPayloadOffset(v6), payload.size)
            val length = writer.tcp(remote, 443, 40_000, seq = 77, ack = -2, flags = TcpFlags.ACK or TcpFlags.PSH, window = 513, payloadLength = payload.size)
            val bytes = writer.buffer.copyOf(length)
            assertTrue(TestPackets.checksumsValid(bytes))
            val p = TestPackets.parse(bytes)
            assertEquals(443, p.srcPort)
            assertEquals(40_000, p.dstPort)
            assertEquals(77, p.seq)
            assertEquals(-2, p.ack)
            assertEquals(513, p.window)
            assertEquals(payload.size, p.payloadLength)
            assertArrayEquals(payload, bytes.copyOfRange(p.payloadOffset, p.payloadOffset + p.payloadLength))
            assertTrue(p.sourceEquals(remote))
            assertTrue(p.destinationEquals(if (v6) TUN_V6 else TUN_V4))
        }
    }

    @Test
    fun `SYN-ACK carries MSS and window-scale options`() {
        val length = writer.tcp(remoteV4, 443, 40_000, seq = 1, ack = 2, flags = TcpFlags.SYN or TcpFlags.ACK, window = 65_535, payloadLength = 0, mss = 9960, windowScale = 3)
        val bytes = writer.buffer.copyOf(length)
        assertTrue(TestPackets.checksumsValid(bytes))
        val p = TestPackets.parse(bytes)
        p.parseTcpOptions()
        assertEquals(9960, p.mss)
        assertEquals(3, p.windowScale)
        assertEquals(28, p.tcpHeaderLength)
    }

    @Test
    fun `builds valid UDP datagrams for both families`() {
        for (remote in listOf(remoteV4, remoteV6)) {
            val v6 = remote.size == 16
            val payload = "hello".toByteArray()
            System.arraycopy(payload, 0, writer.buffer, writer.udpPayloadOffset(v6), payload.size)
            val length = writer.udp(remote, 53, 5353, payload.size)
            val bytes = writer.buffer.copyOf(length)
            assertTrue(TestPackets.checksumsValid(bytes))
            val p = TestPackets.parse(bytes)
            assertEquals(53, p.srcPort)
            assertEquals(5353, p.dstPort)
            assertEquals(payload.size, p.payloadLength)
        }
    }

    @Test
    fun `ICMP port unreachable quotes the offending packet`() {
        val original = TestPackets.udp(TUN_V4, 5000, remoteV4, 443, ByteArray(1200))
        val length = writer.icmpPortUnreachable(remoteV4, original, 0, original.size)
        val bytes = writer.buffer.copyOf(length)
        assertTrue(length <= 576)
        assertTrue(TestPackets.checksumsValid(bytes))
        assertEquals(IpPacket.PROTO_ICMP, bytes[9].toInt())
        assertEquals(3, bytes[20].toInt())
        assertEquals(3, bytes[21].toInt())
        assertArrayEquals(original.copyOfRange(0, 28), bytes.copyOfRange(28, 56))

        val original6 = TestPackets.udp(TUN_V6, 5000, remoteV6, 443, ByteArray(2000))
        val length6 = writer.icmpPortUnreachable(remoteV6, original6, 0, original6.size)
        val bytes6 = writer.buffer.copyOf(length6)
        assertEquals(1280, length6)
        assertTrue(TestPackets.checksumsValid(bytes6))
        assertEquals(IpPacket.PROTO_ICMPV6, bytes6[6].toInt())
        assertEquals(1, bytes6[40].toInt())
        assertEquals(4, bytes6[41].toInt())
    }

    // ── Addresses and keys ───────────────────────────────────────────────────

    @Test
    fun `formats IPv6 addresses canonically`() {
        fun fmt(text: String) = InetText.format(requireNotNull(InetText.parseLiteral(text)))
        assertEquals("2001:db8::1", fmt("2001:0db8:0000:0000:0000:0000:0000:0001"))
        assertEquals("::1", fmt("::1"))
        assertEquals("::", fmt("::"))
        assertEquals("2001:db8:0:1:1:1:1:1", fmt("2001:db8:0:1:1:1:1:1"))
        assertEquals("2001:0:0:1::1", fmt("2001:0:0:1:0:0:0:1"))
        assertEquals("fd66:6e66:6c77::2", fmt("fd66:6e66:6c77::2"))
        assertEquals("93.184.216.34", InetText.format(remoteV4))
    }

    @Test
    fun `parseLiteral rejects host names`() {
        assertEquals(null, InetText.parseLiteral("example.com"))
        assertEquals(null, InetText.parseLiteral("1.2.3"))
        assertEquals(4, InetText.parseLiteral("1.2.3.4")?.size)
        assertEquals(16, InetText.parseLiteral("[::1]")?.size)
    }

    @Test
    fun `flow keys from packets match their copies`() {
        val a = TestPackets.parse(TestPackets.tcp(TUN_V6, 1000, remoteV6, 443, 0, 0, TcpFlags.SYN))
        val b = TestPackets.parse(TestPackets.tcp(TUN_V6, 1001, remoteV6, 443, 0, 0, TcpFlags.SYN))
        val probe = FlowKey()
        val keyA = probe.set(a).copy()
        assertEquals(keyA, probe.set(a))
        assertEquals(keyA.hashCode(), probe.set(a).hashCode())
        assertFalse(keyA == probe.set(b))
        val map = HashMap<FlowKey, String>()
        map[keyA] = "a"
        assertEquals("a", map[probe.set(a)])
        assertEquals(null, map[probe.set(b)])
    }
}
