package com.netflow.predict.engine

import com.netflow.predict.engine.dpi.PiiFinding
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket

// ═════════════════════════════════════════════════════════════════════════════
//  Capture-engine contracts
//
//  Shared boundary between the packet engine (engine/**), the data layer that
//  records what it sees (data/**), and the VPN service that wires both together.
//  Keep this file stable: additive changes only.
// ═════════════════════════════════════════════════════════════════════════════

// ── Enums ────────────────────────────────────────────────────────────────────

enum class Transport { TCP, UDP, ICMP }

/** Application protocol detected on a connection. */
enum class AppProtocol { UNKNOWN, DNS, DOT, HTTP, TLS, QUIC }

enum class NetworkType { WIFI, CELLULAR, ETHERNET, OTHER, NONE }

enum class ConnectionState {
    /** SYN or first datagram seen; waiting for owner lookup / upstream connect. */
    CONNECTING,
    OPEN,
    CLOSED,
    /** Upstream connect failed or was reset. */
    FAILED,
    /** Rejected by [TrafficPolicy] (or by an engine rule such as QUIC blocking). */
    BLOCKED,
}

enum class Verdict { ALLOW, BLOCK }

// ── Platform abstractions (implemented on Android, faked in JVM tests) ──────

/** The VPN TUN interface. Lets the engine run against an in-memory device in unit tests. */
interface TunDevice {
    /** Blocking read of exactly one IP packet into [buffer]. Returns its length, or -1 once closed. */
    fun read(buffer: ByteArray): Int

    /** Writes one complete IP packet. The engine calls this from its event-loop thread only. */
    fun write(buffer: ByteArray, offset: Int, length: Int)

    fun close()
}

/** Exempts a socket from the VPN (VpnService.protect) so relayed traffic does not loop. */
interface SocketProtector {
    fun protect(socket: Socket): Boolean
    fun protect(socket: DatagramSocket): Boolean
}

/**
 * Finds the UID that owns a connection seen on the TUN interface.
 * May block for a few milliseconds (binder call / procfs read): never call it on the event loop.
 */
fun interface ConnectionOwnerResolver {
    /** @return the owning UID, or [UID_UNKNOWN]. [local] is the app-side endpoint (TUN address + port). */
    fun resolve(transport: Transport, local: InetSocketAddress, remote: InetSocketAddress): Int

    companion object {
        const val UID_UNKNOWN = -1
    }
}

/** Live device state, sampled when a connection starts. Must be cheap and thread-safe. */
interface DeviceContext {
    val isInteractive: Boolean
    val networkType: NetworkType
}

/** Input for a policy decision about a single connection. */
data class ConnectionCheck(
    val uid: Int,
    val transport: Transport,
    val dstIp: String,
    val dstPort: Int,
    /** Best hostname known so far (SNI, HTTP Host or reverse-DNS cache), or null. */
    val hostname: String?,
)

/**
 * Allow/deny rules. Called on the engine thread, so implementations must answer from
 * memory without blocking. The engine calls [checkConnection] once the owning UID is known
 * (before connecting upstream) and again whenever it learns a hostname (SNI / HTTP Host).
 */
interface TrafficPolicy {
    fun checkConnection(request: ConnectionCheck): Verdict

    /** [uid] may be [ConnectionOwnerResolver.UID_UNKNOWN]. */
    fun checkDns(uid: Int, domain: String): Verdict

    /** Reject UDP/443 so HTTP/3 clients fall back to TCP + TLS. */
    val blockQuic: Boolean

    /** Reject DNS-over-TLS (TCP/853) so the system resolver falls back to plain DNS we can read. */
    val blockPrivateDnsProbe: Boolean
}

/**
 * Receives everything the engine observes. All callbacks run on the engine thread:
 * implementations must only hand data off (queue / channel) and return immediately.
 */
interface TrafficSink {
    /** New, changed and closed connections, batched roughly every [EngineConfig.snapshotIntervalMs]. */
    fun onConnections(updates: List<ConnectionSnapshot>)

    fun onDnsQuery(event: DnsQueryEvent)

    fun onHttpRequest(event: HttpRequestEvent)

    /** Engine-wide counters, roughly once per second. */
    fun onStats(stats: EngineStats)
}

// ── Configuration ────────────────────────────────────────────────────────────

data class EngineConfig(
    val mtu: Int = DEFAULT_MTU,
    /** Address assigned to the TUN interface; app sockets use it as their source address. */
    val tunAddressV4: String = "10.215.173.1",
    val tunAddressV6: String = "fd66:6e66:6c77::1",
    /** Virtual DNS server announced to the system. Queries sent here are logged and forwarded upstream. */
    val virtualDnsV4: String = "10.215.173.2",
    val virtualDnsV6: String = "fd66:6e66:6c77::2",
    /** Real resolvers used for forwarding, in priority order. Updated at runtime with NetEngine.updateUpstreamDns. */
    val upstreamDns: List<InetSocketAddress> = emptyList(),
    /** When false, IPv6 flows are rejected immediately so apps fall back to IPv4 (they are never leaked). */
    val ipv6Enabled: Boolean = true,
    val snapshotIntervalMs: Long = 1_000L,
) {
    companion object {
        const val DEFAULT_MTU = 10_000
    }
}

// ── Events emitted to the sink ───────────────────────────────────────────────

/**
 * Point-in-time view of one connection (TCP session or UDP flow).
 * Byte and packet counters count application payload, cumulative since [startTime].
 */
data class ConnectionSnapshot(
    /** Unique within one NetEngine instance. */
    val id: Long,
    /** Owning UID; [ConnectionOwnerResolver.UID_UNKNOWN] until resolved (a later snapshot carries it). */
    val uid: Int,
    val transport: Transport,
    val ipVersion: Int,
    val srcPort: Int,
    val dstIp: String,
    val dstPort: Int,
    /** Name the app resolved to [dstIp] through DNS shortly before connecting, if any. */
    val dnsName: String?,
    /** TLS / QUIC Server Name Indication. */
    val sni: String?,
    /** Host header of the first cleartext HTTP request. */
    val httpHost: String?,
    val appProtocol: AppProtocol,
    val alpn: List<String>,
    /** Highest TLS version offered by the client, e.g. "1.3". */
    val tlsVersion: String?,
    /** TLS Encrypted Client Hello was offered: [sni] is only the outer (public) name. */
    val hasEch: Boolean,
    val startTime: Long,
    val lastActivity: Long,
    /** Set once the connection is finished; the final snapshot for this id. */
    val endTime: Long?,
    val bytesOut: Long,
    val bytesIn: Long,
    val packetsOut: Long,
    val packetsIn: Long,
    val state: ConnectionState,
    val screenOnAtStart: Boolean,
    val networkType: NetworkType,
    /** Short machine-friendly reason, e.g. "fin", "rst_app", "rst_remote", "timeout", "policy", "connect_failed". */
    val closeReason: String?,
) {
    /** Best-known destination name: SNI, then HTTP Host, then DNS. */
    val hostname: String? get() = sni ?: httpHost ?: dnsName
    val isClosed: Boolean get() = endTime != null
}

data class DnsQueryEvent(
    val timestamp: Long,
    val uid: Int,
    val domain: String,
    /** "A", "AAAA", "HTTPS", "TXT", … or "TYPE<n>". */
    val queryType: String,
    /** "NOERROR", "NXDOMAIN", "SERVFAIL", … or null when no answer arrived. */
    val responseCode: String?,
    /** Answer data as text: IP addresses for A/AAAA, names for CNAME/PTR, presentation form otherwise. */
    val answers: List<String>,
    val cnames: List<String>,
    val ttlSeconds: Int?,
    val latencyMs: Long?,
    val blocked: Boolean,
    /** Upstream resolver used, or the server the app contacted directly. */
    val server: String,
    /** False when the app bypassed the system resolver and sent DNS to a hardcoded server. */
    val viaVirtualDns: Boolean,
)

/** A cleartext HTTP/1.x request seen on a TCP connection. Never carries raw personal data. */
data class HttpRequestEvent(
    val connectionId: Long,
    val timestamp: Long,
    val uid: Int,
    val method: String,
    val host: String?,
    /** Request target (path + query), truncated to 2 048 chars. */
    val path: String,
    val userAgent: String?,
    val contentType: String?,
    val contentLength: Long?,
    val headerNames: List<String>,
    /** Personal data detected in the request; values are redacted. */
    val findings: List<PiiFinding>,
)

data class EngineStats(
    val uptimeMs: Long = 0,
    val activeTcp: Int = 0,
    val activeUdp: Int = 0,
    val totalConnections: Long = 0,
    val bytesIn: Long = 0,
    val bytesOut: Long = 0,
    val rateInBps: Long = 0,
    val rateOutBps: Long = 0,
    val dnsQueries: Long = 0,
    val blockedConnections: Long = 0,
    val droppedPackets: Long = 0,
)
