package com.netflow.predict.engine.dns

import com.netflow.predict.engine.ConnectionOwnerResolver
import com.netflow.predict.engine.DeviceContext
import com.netflow.predict.engine.EngineConfig
import com.netflow.predict.engine.NetworkType
import com.netflow.predict.engine.SocketProtector
import com.netflow.predict.engine.Transport
import com.netflow.predict.engine.core.EngineCore
import com.netflow.predict.engine.core.EngineTuning
import com.netflow.predict.engine.loop.EngineClock
import com.netflow.predict.engine.loop.EventLoop
import com.netflow.predict.engine.loop.PacketRing
import com.netflow.predict.engine.report.ActiveCounts
import com.netflow.predict.engine.testing.DnsWire
import com.netflow.predict.engine.testing.FakeTun
import com.netflow.predict.engine.testing.RecordingSink
import com.netflow.predict.engine.testing.TestPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.DatagramSocket
import java.net.Socket

class DirectDnsObserverTest {

    private val sink = RecordingSink()
    private val loop = EventLoop(PacketRing(2, 64), EngineClock.SYSTEM)
    private val core = EngineCore(
        config = EngineConfig(),
        tuning = EngineTuning(),
        tun = FakeTun(),
        protector = object : SocketProtector {
            override fun protect(socket: Socket) = true
            override fun protect(socket: DatagramSocket) = true
        },
        policy = TestPolicy(),
        device = object : DeviceContext {
            override val isInteractive = false
            override val networkType = NetworkType.CELLULAR
        },
        sink = sink,
        loop = loop,
        ownerResolver = ConnectionOwnerResolver { _, _, _ -> ConnectionOwnerResolver.UID_UNKNOWN },
        counts = object : ActiveCounts {
            override fun activeTcp() = 0
            override fun activeUdp() = 0
        },
    )

    @After
    fun tearDown() {
        core.owners.shutdown()
        loop.close()
    }

    @Test
    fun `pairs queries with responses from a hardcoded server`() {
        val record = core.newRecord(Transport.UDP, v6 = false, appPort = 5_000, remote = byteArrayOf(8, 8, 8, 8), remotePort = 53, dnsName = null)
        record.uid = 10_555
        val observer = DirectDnsObserver(core, record)
        val query = DnsWire.query(0x0A0B, "bypass.example.org", DnsType.A)
        observer.onQuery(query, 0, query.size)
        val response = DnsWire(0x0A0B, DnsWire.RESPONSE_FLAGS)
            .question("bypass.example.org", DnsType.A)
            .answer("bypass.example.org", DnsType.A, ttl = 120, rdata = byteArrayOf(203.toByte(), 0, 113, 9))
            .build()
        observer.onResponse(response, 0, response.size)

        val event = sink.dns.single()
        assertEquals("bypass.example.org", event.domain)
        assertEquals(10_555, event.uid)
        assertEquals("8.8.8.8", event.server)
        assertFalse(event.viaVirtualDns)
        assertEquals(listOf("203.0.113.9"), event.answers)
        assertEquals("bypass.example.org", core.dnsCache.lookup(false, 0, 0xCB007109L, core.now))
        assertEquals(1L, core.reporter.dnsQueries)
        assertFalse(record.screenOnAtStart)
        assertEquals(NetworkType.CELLULAR, record.networkType)
    }

    @Test
    fun `reports unanswered queries when the flow ends`() {
        val record = core.newRecord(Transport.UDP, v6 = false, appPort = 5_001, remote = byteArrayOf(1, 1, 1, 1), remotePort = 53, dnsName = null)
        val observer = DirectDnsObserver(core, record)
        val query = DnsWire.query(7, "lost.example.org", DnsType.AAAA)
        observer.onQuery(query, 0, query.size)
        observer.flush()
        val event = sink.dns.single()
        assertEquals("AAAA", event.queryType)
        assertNull(event.responseCode)
        assertNull(event.latencyMs)
    }
}
