package com.netflow.predict.engine.dns

import com.netflow.predict.engine.EngineConfig
import com.netflow.predict.engine.Verdict
import com.netflow.predict.engine.net.IpPacket
import com.netflow.predict.engine.testing.AppTcp
import com.netflow.predict.engine.testing.DnsWire
import com.netflow.predict.engine.testing.EngineHarness
import com.netflow.predict.engine.testing.TestPackets
import com.netflow.predict.engine.testing.TestPackets.TUN_V4
import com.netflow.predict.engine.testing.TestPackets.VIRTUAL_DNS_V4
import com.netflow.predict.engine.testing.TestPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class VirtualDnsTest {

    /** Fake resolver answering every A query with [address]; counts the queries it saw. */
    private class FakeResolver(private val address: ByteArray, private val silent: Boolean = false) : AutoCloseable {
        val socket = DatagramSocket(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
        val queries = AtomicInteger()
        val endpoint: InetSocketAddress get() = InetSocketAddress(InetAddress.getLoopbackAddress(), socket.localPort)
        private val worker = thread(isDaemon = true) {
            val buffer = ByteArray(4_096)
            try {
                while (true) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    queries.incrementAndGet()
                    if (silent) continue
                    val query = requireNotNull(DnsParser.parse(packet.data, 0, packet.length))
                    val question = query.questions.single()
                    val response = DnsWire(query.id, DnsWire.RESPONSE_FLAGS)
                        .question(question.name, question.type)
                        .answer(question.name, DnsType.A, ttl = 300, rdata = address)
                        .build()
                    socket.send(DatagramPacket(response, response.size, packet.socketAddress))
                }
            } catch (_: SocketException) {
                // closed
            }
        }

        override fun close() {
            socket.close()
            worker.join(1_000)
        }
    }

    private fun query(h: EngineHarness, id: Int, name: String, port: Int = 45_000) =
        h.send(TestPackets.udp(TUN_V4, port, VIRTUAL_DNS_V4, 53, DnsWire.query(id, name, DnsType.A)))

    private fun awaitAnswer(h: EngineHarness, port: Int = 45_000, timeoutMs: Long = 3_000): DnsMessage {
        val reply = h.await(timeoutMs) { it.protocol == IpPacket.PROTO_UDP && it.dstPort == port }
        assertEquals(53, reply.srcPort)
        assertTrue(reply.sourceEquals(VIRTUAL_DNS_V4))
        return requireNotNull(DnsParser.parse(reply.data, reply.payloadOffset, reply.payloadLength))
    }

    @Test
    fun `forwards queries upstream, relays the answer and reports the event`() {
        FakeResolver(byteArrayOf(127, 0, 0, 1)).use { resolver ->
            EngineHarness(config = EngineConfig(upstreamDns = listOf(resolver.endpoint))).use { h ->
                query(h, 0x1111, "api.example.com")
                val answer = awaitAnswer(h)
                assertEquals(0x1111, answer.id)
                assertEquals("127.0.0.1", answer.answers.single().text)

                val event = h.sink.awaitDns { it.domain == "api.example.com" }
                assertEquals("A", event.queryType)
                assertEquals("NOERROR", event.responseCode)
                assertEquals(listOf("127.0.0.1"), event.answers)
                assertEquals(300, event.ttlSeconds)
                assertEquals(EngineHarness.TEST_UID, event.uid)
                assertEquals("127.0.0.1", event.server)
                assertTrue(event.viaVirtualDns)
                assertFalse(event.blocked)
                assertTrue(requireNotNull(event.latencyMs) >= 0)

                // A later connection to the answered address is labelled with the queried name.
                ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { server ->
                    AppTcp(h, TestPackets.LOOPBACK_V4, server.localPort).connect()
                    val snapshot = h.sink.awaitConnection { it.dstPort == server.localPort }
                    assertEquals("api.example.com", snapshot.dnsName)
                    assertEquals("api.example.com", h.policy.checks.last().hostname)
                    server.accept().close()
                }
            }
        }
    }

    @Test
    fun `fails over to the next resolver after the timeout`() {
        FakeResolver(byteArrayOf(1, 2, 3, 4), silent = true).use { silent ->
            FakeResolver(byteArrayOf(5, 6, 7, 8)).use { backup ->
                val config = EngineConfig(upstreamDns = listOf(silent.endpoint, backup.endpoint))
                EngineHarness(config = config).use { h ->
                    val started = System.nanoTime()
                    query(h, 0x2222, "slow.example.com")
                    val answer = awaitAnswer(h)
                    val elapsedMs = (System.nanoTime() - started) / 1_000_000
                    assertEquals("5.6.7.8", answer.answers.single().text)
                    assertTrue("failover after $elapsedMs ms", elapsedMs >= 250)
                    assertEquals(1, silent.queries.get())
                    assertEquals(1, backup.queries.get())
                    assertEquals("127.0.0.1", h.sink.awaitDns { it.domain == "slow.example.com" }.server)
                }
            }
        }
    }

    @Test
    fun `answers SERVFAIL when every resolver fails`() {
        FakeResolver(byteArrayOf(1, 2, 3, 4), silent = true).use { silent ->
            EngineHarness(config = EngineConfig(upstreamDns = listOf(silent.endpoint))).use { h ->
                query(h, 0x3333, "down.example.com")
                val answer = awaitAnswer(h)
                assertEquals(DnsRcode.SERVFAIL, answer.rcode)
                val event = h.sink.awaitDns { it.domain == "down.example.com" }
                assertNull(event.responseCode)
                assertNull(event.latencyMs)
            }
        }
    }

    @Test
    fun `blocked names are answered locally`() {
        FakeResolver(byteArrayOf(1, 2, 3, 4)).use { resolver ->
            val policy = TestPolicy(dnsVerdict = { _, name -> if (name.endsWith("tracker.example")) Verdict.BLOCK else Verdict.ALLOW })
            EngineHarness(config = EngineConfig(upstreamDns = listOf(resolver.endpoint)), policy = policy).use { h ->
                query(h, 0x4444, "pixel.tracker.example")
                val answer = awaitAnswer(h)
                assertEquals(DnsRcode.NOERROR, answer.rcode)
                assertEquals("0.0.0.0", answer.answers.single().text)
                val event = h.sink.awaitDns { it.domain == "pixel.tracker.example" }
                assertTrue(event.blocked)
                assertEquals(listOf("0.0.0.0"), event.answers)
                assertEquals(0, resolver.queries.get())
            }
        }
    }

    @Test
    fun `updated upstream servers are used for new queries`() {
        FakeResolver(byteArrayOf(9, 9, 9, 9)).use { resolver ->
            EngineHarness(config = EngineConfig(upstreamDns = emptyList())).use { h ->
                query(h, 0x5555, "first.example.com", port = 45_001)
                assertEquals(DnsRcode.SERVFAIL, awaitAnswer(h, port = 45_001).rcode)
                h.engine.updateUpstreamDns(listOf(resolver.endpoint))
                Thread.sleep(100)
                query(h, 0x5556, "second.example.com", port = 45_002)
                assertEquals("9.9.9.9", awaitAnswer(h, port = 45_002).answers.single().text)
            }
        }
    }

    @Test
    fun `AAAA lookups get an empty answer when the network has no IPv6`() {
        FakeResolver(byteArrayOf(9, 9, 9, 9)).use { resolver ->
            EngineHarness(config = EngineConfig(upstreamDns = listOf(resolver.endpoint))).use { h ->
                h.engine.setIpv6Reachable(false)
                Thread.sleep(100)
                h.send(TestPackets.udp(TUN_V4, 45_010, VIRTUAL_DNS_V4, 53, DnsWire.query(0x6001, "v6.example.com", DnsType.AAAA)))
                val answer = awaitAnswer(h, port = 45_010)
                assertEquals(DnsRcode.NOERROR, answer.rcode)
                assertTrue(answer.answers.isEmpty())

                // A lookups are still forwarded, and AAAA is forwarded again once IPv6 is back.
                query(h, 0x6002, "v4.example.com", port = 45_011)
                assertEquals("9.9.9.9", awaitAnswer(h, port = 45_011).answers.single().text)
                h.engine.setIpv6Reachable(true)
                Thread.sleep(100)
                h.send(TestPackets.udp(TUN_V4, 45_012, VIRTUAL_DNS_V4, 53, DnsWire.query(0x6003, "v6.example.com", DnsType.AAAA)))
                awaitAnswer(h, port = 45_012)
                assertEquals(2, resolver.queries.get())
            }
        }
    }

    @Test
    fun `malformed queries get FORMERR`() {
        EngineHarness().use { h ->
            val garbage = ByteArray(14) { 0x7F }
            h.send(TestPackets.udp(TUN_V4, 45_003, VIRTUAL_DNS_V4, 53, garbage))
            val reply = h.await { it.protocol == IpPacket.PROTO_UDP && it.dstPort == 45_003 }
            val message = requireNotNull(DnsParser.parse(reply.data, reply.payloadOffset, reply.payloadLength))
            assertEquals(DnsRcode.FORMERR, message.rcode)
        }
    }
}
