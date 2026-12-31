package com.netflow.predict.engine.udp

import com.netflow.predict.engine.ConnectionState
import com.netflow.predict.engine.EngineConfig
import com.netflow.predict.engine.Transport
import com.netflow.predict.engine.net.IpPacket
import com.netflow.predict.engine.testing.EngineHarness
import com.netflow.predict.engine.testing.TestPackets
import com.netflow.predict.engine.testing.TestPackets.LOOPBACK_V4
import com.netflow.predict.engine.testing.TestPackets.LOOPBACK_V6
import com.netflow.predict.engine.testing.TestPackets.TUN_V4
import com.netflow.predict.engine.testing.TestPackets.TUN_V6
import com.netflow.predict.engine.testing.TestPolicy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketException
import kotlin.concurrent.thread

class UdpRelayTest {

    /** Loopback UDP echo server; closes when [block] returns. */
    private fun <T> withEchoServer(block: (DatagramSocket) -> T): T {
        val socket = DatagramSocket(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
        val worker = thread(isDaemon = true) {
            val buffer = ByteArray(65_535)
            try {
                while (true) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    socket.send(DatagramPacket(packet.data, packet.length, packet.socketAddress))
                }
            } catch (_: SocketException) {
                // closed
            }
        }
        try {
            return block(socket)
        } finally {
            socket.close()
            worker.join(1_000)
        }
    }

    @Test
    fun `relays datagrams to a loopback echo server and back`() = withEchoServer { echo ->
        EngineHarness().use { h ->
            val port = echo.localPort
            for (i in 0 until 3) {
                h.send(TestPackets.udp(TUN_V4, 41_000, LOOPBACK_V4, port, "datagram $i".toByteArray()))
            }
            for (i in 0 until 3) {
                val reply = h.await { it.protocol == IpPacket.PROTO_UDP && it.dstPort == 41_000 }
                assertEquals(port, reply.srcPort)
                assertTrue(reply.sourceEquals(LOOPBACK_V4))
                assertTrue(reply.destinationEquals(TUN_V4))
                val text = String(reply.data, reply.payloadOffset, reply.payloadLength)
                assertEquals("datagram $i", text)
            }
            val snapshot = h.sink.awaitConnection { it.transport == Transport.UDP && it.packetsIn == 3L }
            assertEquals(EngineHarness.TEST_UID, snapshot.uid)
            assertEquals(3L, snapshot.packetsOut)
            assertEquals(ConnectionState.OPEN, snapshot.state)
            assertEquals("datagram 0".length * 3L, snapshot.bytesOut)
        }
    }

    @Test
    fun `relays large datagrams up to the MTU`() = withEchoServer { echo ->
        EngineHarness().use { h ->
            val payload = ByteArray(9_000) { it.toByte() }
            h.send(TestPackets.udp(TUN_V4, 41_001, LOOPBACK_V4, echo.localPort, payload))
            val reply = h.await { it.protocol == IpPacket.PROTO_UDP && it.dstPort == 41_001 }
            assertArrayEquals(payload, reply.data.copyOfRange(reply.payloadOffset, reply.payloadOffset + reply.payloadLength))
        }
    }

    @Test
    fun `relays IPv6 datagrams when the loopback supports it`() {
        val socket = runCatching { DatagramSocket(InetSocketAddress(InetAddress.getByAddress(LOOPBACK_V6), 0)) }.getOrNull()
            ?: return
        socket.use { echo ->
            val worker = thread(isDaemon = true) {
                val buffer = ByteArray(2_048)
                runCatching {
                    val packet = DatagramPacket(buffer, buffer.size)
                    echo.receive(packet)
                    echo.send(DatagramPacket(packet.data, packet.length, packet.socketAddress))
                }
            }
            EngineHarness().use { h ->
                h.send(TestPackets.udp(TUN_V6, 41_002, LOOPBACK_V6, echo.localPort, "v6".toByteArray()))
                val reply = h.await { it.protocol == IpPacket.PROTO_UDP && it.dstPort == 41_002 }
                assertTrue(reply.isV6)
                assertEquals("v6", String(reply.data, reply.payloadOffset, reply.payloadLength))
            }
            worker.join(1_000)
        }
    }

    @Test
    fun `blocked QUIC is answered with ICMP port unreachable`() {
        EngineHarness(policy = TestPolicy(blockQuic = true)).use { h ->
            val datagram = TestPackets.udp(TUN_V4, 41_003, LOOPBACK_V4, 443, ByteArray(1_200))
            h.send(datagram)
            val icmp = h.await { it.version == 4 && it.data[9].toInt() == IpPacket.PROTO_ICMP }
            assertEquals(3, icmp.data[20].toInt())
            assertEquals(3, icmp.data[21].toInt())
            // The quoted header identifies the app socket (addresses and ports).
            assertArrayEquals(datagram.copyOfRange(12, 24), icmp.data.copyOfRange(28 + 12, 28 + 24))
            val blocked = h.sink.awaitConnection { it.isClosed }
            assertEquals(ConnectionState.BLOCKED, blocked.state)
            assertEquals("quic_blocked", blocked.closeReason)
            assertEquals(EngineHarness.TEST_UID, blocked.uid)
            // Retries are absorbed by the same flow and refused again.
            h.send(datagram)
            h.await { it.version == 4 && it.data[9].toInt() == IpPacket.PROTO_ICMP }
            Thread.sleep(1_200)
            assertEquals(1, h.sink.connections.count { it.isClosed })
        }
    }

    @Test
    fun `IPv6 datagrams are refused with ICMPv6 when IPv6 is disabled`() {
        EngineHarness(config = EngineConfig(ipv6Enabled = false)).use { h ->
            h.send(TestPackets.udp(TUN_V6, 41_004, LOOPBACK_V6, 443, ByteArray(100)))
            val icmp = h.await { it.version == 6 && it.data[6].toInt() == IpPacket.PROTO_ICMPV6 }
            assertEquals(1, icmp.data[40].toInt())
            assertEquals(4, icmp.data[41].toInt())
        }
    }

    @Test
    fun `ICMP errors from upstream are passed back to the app`() {
        val closedPort = DatagramSocket(InetSocketAddress(InetAddress.getLoopbackAddress(), 0)).use { it.localPort }
        EngineHarness().use { h ->
            // The first datagram triggers the ICMP error; later ones surface it on the socket.
            repeat(3) {
                h.send(TestPackets.udp(TUN_V4, 41_005, LOOPBACK_V4, closedPort, "x".toByteArray()))
                Thread.sleep(100)
            }
            val icmp = h.await(timeoutMs = 3_000) { it.version == 4 && it.data[9].toInt() == IpPacket.PROTO_ICMP }
            assertEquals(3, icmp.data[20].toInt())
            val closed = h.sink.awaitConnection { it.isClosed }
            assertEquals("unreachable", closed.closeReason)
        }
    }
}
