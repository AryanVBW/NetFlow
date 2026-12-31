package com.netflow.predict.engine.tcp

import com.netflow.predict.engine.AppProtocol
import com.netflow.predict.engine.ConnectionOwnerResolver
import com.netflow.predict.engine.ConnectionState
import com.netflow.predict.engine.EngineConfig
import com.netflow.predict.engine.Transport
import com.netflow.predict.engine.Verdict
import com.netflow.predict.engine.net.TcpFlags
import com.netflow.predict.engine.testing.AppTcp
import com.netflow.predict.engine.testing.EngineHarness
import com.netflow.predict.engine.testing.TestPackets
import com.netflow.predict.engine.testing.TestPackets.LOOPBACK_V4
import com.netflow.predict.engine.testing.TestPackets.LOOPBACK_V6
import com.netflow.predict.engine.testing.TestPolicy
import com.netflow.predict.engine.testing.awaitValue
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.random.Random

class TcpRelayTest {

    private fun loopbackServer(): ServerSocket = ServerSocket(0, 50, InetAddress.getLoopbackAddress()).apply { soTimeout = 5_000 }

    @Test
    fun `handshake completes after the upstream connect with MSS and window scaling`() {
        loopbackServer().use { server ->
            EngineHarness().use { h ->
                val app = AppTcp(h, LOOPBACK_V4, server.localPort, windowScale = 7)
                val synAck = app.connect()
                assertEquals(EngineConfig.DEFAULT_MTU - 40, synAck.mss)
                assertEquals(3, synAck.windowScale)
                server.accept().use { upstream ->
                    assertTrue(upstream.isConnected)
                }
                val open = h.sink.awaitConnection { it.state == ConnectionState.OPEN }
                assertEquals(EngineHarness.TEST_UID, open.uid)
                assertEquals(Transport.TCP, open.transport)
                assertEquals("127.0.0.1", open.dstIp)
                assertEquals(server.localPort, open.dstPort)
                assertEquals(app.srcPort, open.srcPort)
                assertEquals(4, open.ipVersion)
            }
        }
    }

    @Test
    fun `no window scaling is offered when the app does not offer it`() {
        loopbackServer().use { server ->
            EngineHarness().use { h ->
                val synAck = AppTcp(h, LOOPBACK_V4, server.localPort).connect()
                assertEquals(-1, synAck.windowScale)
                assertEquals(65_535, synAck.window)
            }
        }
    }

    @Test
    fun `refused upstream connection is reported to the app as RST`() {
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        EngineHarness().use { h ->
            val app = AppTcp(h, LOOPBACK_V4, port)
            app.sendSyn()
            val reply = app.awaitSegment()
            assertTrue(reply.isRst)
            assertEquals(app.isn + 1, reply.ack)
            val closed = h.sink.awaitConnection { it.isClosed }
            assertEquals(ConnectionState.FAILED, closed.state)
            assertEquals("connect_failed", closed.closeReason)
        }
    }

    @Test
    fun `retransmitted SYNs are absorbed and answered with the same SYN-ACK`() {
        loopbackServer().use { server ->
            EngineHarness().use { h ->
                val app = AppTcp(h, LOOPBACK_V4, server.localPort)
                app.sendSyn()
                val first = app.awaitSegment()
                assertTrue(first.isSyn && first.isAck)
                app.sendSyn()
                val second = app.awaitSegment()
                assertTrue(second.isSyn && second.isAck)
                assertEquals(first.seq, second.seq)
                server.accept().close()
            }
        }
    }

    @Test
    fun `relays data larger than the window in both directions and closes with FIN`() {
        loopbackServer().use { server ->
            EngineHarness().use { h ->
                val app = AppTcp(h, LOOPBACK_V4, server.localPort, window = 8_192)
                exchange(h, app, server, up = Random(1).nextBytes(200_000), down = Random(2).nextBytes(300_000), appWindowBytes = 8_192)
            }
        }
    }

    @Test
    fun `sequence numbers wrap around 2^32 in both directions with window scaling`() {
        val tuning = EngineHarness.FAST_TUNING.copy(tcpIsnSource = { -40_000 })
        loopbackServer().use { server ->
            EngineHarness(tuning = tuning).use { h ->
                val app = AppTcp(h, LOOPBACK_V4, server.localPort, window = 1_024, windowScale = 6, isn = -30_000)
                exchange(h, app, server, up = Random(6).nextBytes(150_000), down = Random(7).nextBytes(150_000), appWindowBytes = 1_024 shl 6)
            }
        }
    }

    /**
     * Uploads [up] and downloads [down] concurrently through [app], respecting both windows,
     * closes with FIN from both sides and checks integrity and the final snapshot.
     */
    private fun exchange(h: EngineHarness, app: AppTcp, server: ServerSocket, up: ByteArray, down: ByteArray, appWindowBytes: Int) {
        val synAck = app.connect()
        val upstream = server.accept()
        val receivedUp = AtomicReference<ByteArray>()
        val reader = thread { receivedUp.set(upstream.getInputStream().readBytes()) }
        val writer = thread {
            upstream.getOutputStream().write(down)
            upstream.shutdownOutput()
        }
        var engineAck = app.sndNxt
        var engineWindow = app.windowOf(synAck)
        var uploaded = 0
        var finSent = false
        var acknowledged = app.rcvNxt
        val deadline = System.currentTimeMillis() + 20_000
        while (!(finSent && app.finReceived && engineAck == app.sndNxt) && System.currentTimeMillis() < deadline) {
            while (uploaded < up.size) {
                val n = minOf(1_400, up.size - uploaded)
                if ((app.sndNxt - engineAck) + n > engineWindow) break
                app.send(up.copyOfRange(uploaded, uploaded + n))
                uploaded += n
            }
            if (uploaded == up.size && !finSent) {
                app.fin()
                finSent = true
            }
            val p = app.pollSegment(200) ?: continue
            if (p.isAck && Seq.gt(p.ack, engineAck)) engineAck = p.ack
            engineWindow = app.windowOf(p)
            if (p.payloadLength > 0) {
                assertTrue("segment beyond the app window", Seq.le(p.seq + p.payloadLength, acknowledged + appWindowBytes))
                assertTrue(p.payloadLength <= 1_460)
            }
            if (app.accept(p)) {
                app.ack()
                acknowledged = app.rcvNxt
            }
        }
        reader.join(5_000)
        writer.join(5_000)
        upstream.close()
        assertArrayEquals(down, app.received.toByteArray())
        assertArrayEquals(up, receivedUp.get())
        val closed = h.sink.awaitConnection { it.isClosed }
        assertEquals("fin", closed.closeReason)
        assertEquals(ConnectionState.CLOSED, closed.state)
        assertEquals(up.size.toLong(), closed.bytesOut)
        assertEquals(down.size.toLong(), closed.bytesIn)
    }

    @Test
    fun `retransmits a dropped segment after the RTO`() {
        val data = Random(3).nextBytes(3_000)
        loopbackServer().use { server ->
            EngineHarness().use { h ->
                val app = AppTcp(h, LOOPBACK_V4, server.localPort)
                app.connect()
                server.accept().use { upstream ->
                    upstream.getOutputStream().write(data)
                    val dropped = app.awaitSegment()
                    assertTrue(dropped.payloadLength > 0)
                    val droppedAt = System.nanoTime()
                    // Everything after the dropped segment is out of order for the app: ignore it.
                    var retransmission = app.awaitSegment()
                    while (retransmission.seq != dropped.seq) retransmission = app.awaitSegment()
                    val elapsedMs = (System.nanoTime() - droppedAt) / 1_000_000
                    assertTrue("retransmitted after $elapsedMs ms", elapsedMs >= 80)
                    assertTrue(app.accept(retransmission))
                    app.ack()
                    val deadline = System.currentTimeMillis() + 5_000
                    while (app.received.size() < data.size && System.currentTimeMillis() < deadline) {
                        val p = app.pollSegment(500) ?: continue
                        if (app.accept(p)) app.ack()
                    }
                    assertArrayEquals(data, app.received.toByteArray())
                }
            }
        }
    }

    @Test
    fun `three duplicate ACKs trigger a fast retransmit`() {
        val data = Random(4).nextBytes(6 * 1_460)
        loopbackServer().use { server ->
            EngineHarness(tuning = EngineHarness.FAST_TUNING.copy(tcpInitialRtoMs = 5_000, tcpMaxRtoMs = 5_000)).use { h ->
                val app = AppTcp(h, LOOPBACK_V4, server.localPort)
                app.connect()
                server.accept().use { upstream ->
                    upstream.getOutputStream().write(data)
                    val first = app.awaitSegment()
                    assertTrue(app.accept(first))
                    app.ack()
                    val lost = app.awaitSegment()
                    var duplicateAcks = 0
                    var retransmitted = false
                    val started = System.currentTimeMillis()
                    while (!retransmitted && System.currentTimeMillis() - started < 3_000) {
                        val p = app.pollSegment(500) ?: break
                        if (p.seq == lost.seq) {
                            retransmitted = true
                        } else if (duplicateAcks < 3) {
                            app.ack()
                            duplicateAcks++
                        }
                    }
                    assertTrue("fast retransmit expected well before the 5 s RTO", retransmitted)
                    assertEquals(3, duplicateAcks)
                }
            }
        }
    }

    @Test
    fun `zero window is probed and transfer resumes when it opens`() {
        val data = Random(5).nextBytes(20_000)
        loopbackServer().use { server ->
            EngineHarness().use { h ->
                val app = AppTcp(h, LOOPBACK_V4, server.localPort, window = 4_000)
                app.connect()
                server.accept().use { upstream ->
                    upstream.getOutputStream().write(data)
                    // Take whatever fits in the window, then advertise a zero window.
                    val deadline = System.currentTimeMillis() + 1_000
                    while (System.currentTimeMillis() < deadline) {
                        val p = app.pollSegment(200) ?: break
                        app.accept(p)
                    }
                    app.ack(window = 0)
                    val probe = app.awaitSegment(2_000)
                    assertEquals(0, probe.payloadLength)
                    assertEquals(app.rcvNxt - 1, probe.seq)
                    app.ack(window = 65_535)
                    val end = System.currentTimeMillis() + 5_000
                    while (app.received.size() < data.size && System.currentTimeMillis() < end) {
                        val p = app.pollSegment(500) ?: continue
                        if (app.accept(p)) app.ack(window = 65_535)
                    }
                    assertArrayEquals(data, app.received.toByteArray())
                }
            }
        }
    }

    @Test
    fun `app FIN half-closes upstream while the server keeps sending`() {
        loopbackServer().use { server ->
            EngineHarness().use { h ->
                val app = AppTcp(h, LOOPBACK_V4, server.localPort)
                app.connect()
                server.accept().use { upstream ->
                    app.send("request".toByteArray())
                    app.fin()
                    val request = upstream.getInputStream().readBytes()
                    assertEquals("request", String(request))
                    upstream.getOutputStream().write("response after half-close".toByteArray())
                    upstream.shutdownOutput()
                    val deadline = System.currentTimeMillis() + 3_000
                    while (!app.finReceived && System.currentTimeMillis() < deadline) {
                        val p = app.pollSegment(300) ?: continue
                        if (app.accept(p)) app.ack()
                    }
                    assertEquals("response after half-close", String(app.received.toByteArray()))
                    assertTrue(app.finReceived)
                    val closed = h.sink.awaitConnection { it.isClosed }
                    assertEquals("fin", closed.closeReason)
                }
            }
        }
    }

    @Test
    fun `app RST resets the upstream connection`() {
        loopbackServer().use { server ->
            EngineHarness().use { h ->
                val app = AppTcp(h, LOOPBACK_V4, server.localPort)
                app.connect()
                server.accept().use { upstream ->
                    upstream.soTimeout = 3_000
                    app.rst()
                    val failure = runCatching { upstream.getInputStream().read() }
                    assertTrue(failure.isFailure || failure.getOrNull() == -1)
                    val closed = h.sink.awaitConnection { it.isClosed }
                    assertEquals("rst_app", closed.closeReason)
                }
            }
        }
    }

    @Test
    fun `upstream reset is passed to the app as RST`() {
        loopbackServer().use { server ->
            EngineHarness().use { h ->
                val app = AppTcp(h, LOOPBACK_V4, server.localPort)
                app.connect()
                val upstream = server.accept()
                upstream.setSoLinger(true, 0)
                upstream.close()
                val reset = app.awaitSegment()
                assertTrue(reset.isRst)
                val closed = h.sink.awaitConnection { it.isClosed }
                assertEquals("rst_remote", closed.closeReason)
            }
        }
    }

    @Test
    fun `policy block refuses the connection before connecting upstream`() {
        loopbackServer().use { server ->
            val policy = TestPolicy(connectionVerdict = { if (it.dstPort == server.localPort) Verdict.BLOCK else Verdict.ALLOW })
            EngineHarness(policy = policy).use { h ->
                val app = AppTcp(h, LOOPBACK_V4, server.localPort)
                app.sendSyn()
                val reply = app.awaitSegment()
                assertTrue(reply.isRst)
                val closed = h.sink.awaitConnection { it.isClosed }
                assertEquals(ConnectionState.BLOCKED, closed.state)
                assertEquals("policy", closed.closeReason)
                assertEquals(EngineHarness.TEST_UID, closed.uid)
                assertEquals(EngineHarness.TEST_UID, policy.checks.single().uid)
                server.soTimeout = 300
                assertTrue(runCatching { server.accept() }.isFailure)
                assertEquals(1L, h.engine.currentStatsWhenReady().blockedConnections)
            }
        }
    }

    @Test
    fun `private DNS probe on port 853 is reset when blocked`() {
        EngineHarness(policy = TestPolicy(blockPrivateDnsProbe = true)).use { h ->
            val app = AppTcp(h, byteArrayOf(8, 8, 8, 8), 853)
            app.sendSyn()
            assertTrue(app.awaitSegment().isRst)
            val closed = h.sink.awaitConnection { it.isClosed }
            assertEquals(ConnectionState.BLOCKED, closed.state)
            assertEquals("dot_blocked", closed.closeReason)
            assertEquals(AppProtocol.DOT, closed.appProtocol)
        }
    }

    @Test
    fun `segments of unknown connections are answered with RST`() {
        EngineHarness().use { h ->
            h.send(TestPackets.tcp(TestPackets.TUN_V4, 40_001, LOOPBACK_V4, 9, seq = 100, ack = 5_000, flags = TcpFlags.ACK))
            val reset = h.await { it.dstPort == 40_001 }
            assertTrue(reset.isRst)
            assertEquals(5_000, reset.seq)
            assertNull(h.sink.connections.firstOrNull())
        }
    }

    @Test
    fun `IPv6 is reset immediately when disabled`() {
        EngineHarness(config = EngineConfig(ipv6Enabled = false)).use { h ->
            val app = AppTcp(h, LOOPBACK_V6, 443)
            app.sendSyn()
            val reset = app.awaitSegment()
            assertTrue(reset.isRst)
            assertEquals(app.isn + 1, reset.ack)
            Thread.sleep(1_200)
            assertTrue(h.sink.connections.isEmpty())
        }
    }

    @Test
    fun `relays IPv6 connections`() {
        val server = try {
            ServerSocket().apply {
                bind(InetSocketAddress(InetAddress.getByAddress(LOOPBACK_V6), 0))
                soTimeout = 5_000
            }
        } catch (_: IOException) {
            null
        }
        assumeTrue("IPv6 loopback unavailable", server != null && server.inetAddress is Inet6Address)
        requireNotNull(server).use {
            EngineHarness().use { h ->
                val app = AppTcp(h, LOOPBACK_V6, server.localPort)
                val synAck = app.connect()
                assertEquals(EngineConfig.DEFAULT_MTU - 60, synAck.mss)
                server.accept().use { upstream ->
                    app.send("ping6".toByteArray())
                    val buffer = ByteArray(5)
                    var read = 0
                    while (read < 5) read += upstream.getInputStream().read(buffer, read, 5 - read)
                    assertEquals("ping6", String(buffer))
                }
                val open = h.sink.awaitConnection { it.ipVersion == 6 }
                assertEquals("::1", open.dstIp)
            }
        }
    }

    @Test
    fun `TCP to the virtual DNS address is relayed to the upstream resolver`() {
        loopbackServer().use { resolver ->
            val config = EngineConfig(upstreamDns = listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), resolver.localPort)))
            EngineHarness(config = config).use { h ->
                val app = AppTcp(h, TestPackets.VIRTUAL_DNS_V4, 53)
                app.connect()
                resolver.accept().use { upstream ->
                    app.send(byteArrayOf(0, 2, 1, 2))
                    val bytes = ByteArray(4)
                    var read = 0
                    while (read < 4) read += upstream.getInputStream().read(bytes, read, 4 - read)
                    assertArrayEquals(byteArrayOf(0, 2, 1, 2), bytes)
                }
                val snapshot = h.sink.awaitConnection { it.state == ConnectionState.OPEN }
                assertEquals(AppProtocol.DNS, snapshot.appProtocol)

                val probe = AppTcp(h, TestPackets.VIRTUAL_DNS_V4, 853)
                probe.sendSyn()
                assertTrue(probe.awaitSegment().isRst)
            }
        }
    }

    @Test
    fun `a late owner result never produces a second closing snapshot`() {
        // The lookup outlives the owner wait and the first snapshot batch after the close.
        val slowResolver = ConnectionOwnerResolver { _, _, _ ->
            Thread.sleep(2_500)
            10_999
        }
        EngineHarness(policy = TestPolicy(connectionVerdict = { Verdict.BLOCK }), ownerResolver = slowResolver).use { h ->
            val app = AppTcp(h, LOOPBACK_V4, 9)
            app.sendSyn()
            assertTrue(app.awaitSegment().isRst)
            val first = h.sink.awaitConnection { it.isClosed }
            assertEquals(ConnectionOwnerResolver.UID_UNKNOWN, first.uid)
            Thread.sleep(3_500)
            assertEquals(1, h.sink.connections.count { it.isClosed })
        }
    }

    @Test
    fun `stopping the engine resets open connections`() {
        loopbackServer().use { server ->
            val h = EngineHarness()
            val app = AppTcp(h, LOOPBACK_V4, server.localPort)
            app.connect()
            val upstream: Socket = server.accept()
            h.engine.stop()
            assertTrue(app.awaitSegment().isRst)
            val closed = h.sink.awaitConnection { it.isClosed }
            assertEquals("stopped", closed.closeReason)
            assertFalse(h.engine.isRunning)
            upstream.close()
            h.close()
        }
    }

    private fun com.netflow.predict.engine.NetEngine.currentStatsWhenReady() =
        awaitValue(3_000) { currentStats().takeIf { it.totalConnections > 0 } }
}
