package com.netflow.predict.engine.testing

import com.netflow.predict.engine.ConnectionCheck
import com.netflow.predict.engine.ConnectionOwnerResolver
import com.netflow.predict.engine.ConnectionSnapshot
import com.netflow.predict.engine.DeviceContext
import com.netflow.predict.engine.DnsQueryEvent
import com.netflow.predict.engine.EngineConfig
import com.netflow.predict.engine.EngineStats
import com.netflow.predict.engine.HttpRequestEvent
import com.netflow.predict.engine.NetEngine
import com.netflow.predict.engine.NetworkType
import com.netflow.predict.engine.SocketProtector
import com.netflow.predict.engine.TrafficPolicy
import com.netflow.predict.engine.TrafficSink
import com.netflow.predict.engine.TunDevice
import com.netflow.predict.engine.Verdict
import com.netflow.predict.engine.core.EngineTuning
import com.netflow.predict.engine.net.IpPacket
import java.net.DatagramSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** In-memory TUN device: tests inject app packets and read what the engine writes back. */
internal class FakeTun : TunDevice {
    private val inbound = LinkedBlockingQueue<ByteArray>()
    val outbound = LinkedBlockingQueue<ByteArray>()

    @Volatile
    var closed = false
        private set

    fun inject(packet: ByteArray) = inbound.put(packet)

    override fun read(buffer: ByteArray): Int {
        val packet = inbound.take()
        if (packet === CLOSE || closed) return -1
        System.arraycopy(packet, 0, buffer, 0, packet.size)
        return packet.size
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        outbound.put(buffer.copyOfRange(offset, offset + length))
    }

    override fun close() {
        closed = true
        inbound.put(CLOSE)
    }

    private companion object {
        val CLOSE = ByteArray(0)
    }
}

internal class RecordingSink : TrafficSink {
    val connections = CopyOnWriteArrayList<ConnectionSnapshot>()
    val dns = CopyOnWriteArrayList<DnsQueryEvent>()
    val http = CopyOnWriteArrayList<HttpRequestEvent>()
    val stats = CopyOnWriteArrayList<EngineStats>()

    override fun onConnections(updates: List<ConnectionSnapshot>) {
        connections.addAll(updates)
    }

    override fun onDnsQuery(event: DnsQueryEvent) {
        dns.add(event)
    }

    override fun onHttpRequest(event: HttpRequestEvent) {
        http.add(event)
    }

    override fun onStats(stats: EngineStats) {
        this.stats.add(stats)
    }

    /** Waits until a snapshot matches [predicate]. */
    fun awaitConnection(timeoutMs: Long = 3_000, predicate: (ConnectionSnapshot) -> Boolean): ConnectionSnapshot =
        awaitValue(timeoutMs) { connections.firstOrNull(predicate) }

    fun awaitDns(timeoutMs: Long = 3_000, predicate: (DnsQueryEvent) -> Boolean): DnsQueryEvent =
        awaitValue(timeoutMs) { dns.firstOrNull(predicate) }
}

/** Policy with overridable decisions; allows everything by default. */
internal class TestPolicy(
    var connectionVerdict: (ConnectionCheck) -> Verdict = { Verdict.ALLOW },
    var dnsVerdict: (Int, String) -> Verdict = { _, _ -> Verdict.ALLOW },
    override var blockQuic: Boolean = false,
    override var blockPrivateDnsProbe: Boolean = false,
) : TrafficPolicy {
    val checks = CopyOnWriteArrayList<ConnectionCheck>()

    override fun checkConnection(request: ConnectionCheck): Verdict {
        checks.add(request)
        return connectionVerdict(request)
    }

    override fun checkDns(uid: Int, domain: String): Verdict = dnsVerdict(uid, domain)
}

/**
 * Runs a real [NetEngine] against a [FakeTun] with loopback upstreams. Sockets are "protected"
 * trivially (the JVM has no VPN); the owner resolver answers [uid] for every connection.
 */
internal class EngineHarness(
    config: EngineConfig = EngineConfig(),
    tuning: EngineTuning = FAST_TUNING,
    val policy: TestPolicy = TestPolicy(),
    val uid: Int = TEST_UID,
    ownerResolver: ConnectionOwnerResolver = ConnectionOwnerResolver { _, _, _ -> uid },
) : AutoCloseable {
    val tun = FakeTun()
    val sink = RecordingSink()
    val engine = NetEngine(
        tun = tun,
        config = config,
        protector = object : SocketProtector {
            override fun protect(socket: Socket) = true
            override fun protect(socket: DatagramSocket) = true
        },
        ownerResolver = ownerResolver,
        policy = policy,
        device = object : DeviceContext {
            override val isInteractive = true
            override val networkType = NetworkType.WIFI
        },
        sink = sink,
        tuning = tuning,
    )

    init {
        engine.start()
    }

    fun send(packet: ByteArray) = tun.inject(packet)

    /** Next packet written by the engine that matches [predicate]; others are skipped. */
    fun await(timeoutMs: Long = 3_000, predicate: (IpPacket) -> Boolean): IpPacket {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) throw AssertionError("no matching packet within $timeoutMs ms")
            val bytes = tun.outbound.poll(remaining, TimeUnit.NANOSECONDS) ?: continue
            check(TestPackets.checksumsValid(bytes)) { "engine wrote a packet with a bad checksum" }
            val packet = TestPackets.parse(bytes)
            if (predicate(packet)) return packet
        }
    }

    /** Returns the next engine packet or null after [timeoutMs]. */
    fun poll(timeoutMs: Long): IpPacket? {
        val bytes = tun.outbound.poll(timeoutMs, TimeUnit.MILLISECONDS) ?: return null
        check(TestPackets.checksumsValid(bytes)) { "engine wrote a packet with a bad checksum" }
        return TestPackets.parse(bytes)
    }

    override fun close() {
        engine.stop()
        tun.close()
    }

    companion object {
        const val TEST_UID = 10_123

        val FAST_TUNING = EngineTuning(
            tcpInitialRtoMs = 100,
            tcpMaxRtoMs = 1_000,
            tcpConnectTimeoutMs = 2_000,
            dnsServerTimeoutMs = 300,
        )
    }
}

internal fun <T : Any> awaitValue(timeoutMs: Long, supplier: () -> T?): T {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        supplier()?.let { return it }
        Thread.sleep(10)
    }
    return supplier() ?: throw AssertionError("condition not met within $timeoutMs ms")
}
