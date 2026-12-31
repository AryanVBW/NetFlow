package com.netflow.predict.data.capture

import com.netflow.predict.engine.AppProtocol
import com.netflow.predict.engine.ConnectionState
import com.netflow.predict.engine.Transport
import com.netflow.predict.engine.intel.DomainCategory
import com.netflow.predict.ui.state.ConnectionFlag

/**
 * Connection flag bitmask stored in `connections.flags`: bit `n` is [ConnectionFlag] ordinal `n`.
 * Bits from [SYSTEM_APP] upwards are internal (never shown) and let list filters run on the index.
 */
object ConnectionFlags {

    /** Internal: the connection belongs to a system app (Activity filter SYSTEM). */
    const val SYSTEM_APP = 1 shl 30

    /** All bits that map to [ConnectionFlag] values. */
    val PUBLIC_MASK: Int = (1 shl ConnectionFlag.entries.size) - 1

    /** Flags assigned by later observations (HTTP findings, upload bursts) rather than by [compute]. */
    val STICKY_MASK: Int = bit(ConnectionFlag.PII) or bit(ConnectionFlag.LARGE_UPLOAD)

    fun bit(flag: ConnectionFlag): Int = 1 shl flag.ordinal

    fun of(vararg flags: ConnectionFlag): Int = flags.fold(0) { acc, flag -> acc or bit(flag) }

    fun has(bits: Int, flag: ConnectionFlag): Boolean = bits and bit(flag) != 0

    fun toSet(bits: Int): Set<ConnectionFlag> =
        ConnectionFlag.entries.filterTo(LinkedHashSet()) { bits and bit(it) != 0 }

    /** What [compute] needs to know about a connection. */
    data class Input(
        val uid: Int,
        val transport: Transport,
        val dstIp: String,
        val dstPort: Int,
        val appProtocol: AppProtocol,
        val sni: String?,
        val httpHost: String?,
        val dnsName: String?,
        val hasEch: Boolean,
        val state: ConnectionState,
        val screenOnAtStart: Boolean,
        /** Category of the best-known destination name (or of the IP literal). */
        val category: DomainCategory,
        val isSystemApp: Boolean,
        /** Strict Private DNS hides lookups from NetFlow, so "no DNS lookup" would be meaningless. */
        val privateDnsStrict: Boolean,
    )

    /** Computes the non-sticky flags of a connection from what the engine reported. */
    fun compute(input: Input): Int {
        var bits = 0
        if (input.category.isTracker) bits = bits or bit(ConnectionFlag.TRACKER)
        if (input.category == DomainCategory.AI) bits = bits or bit(ConnectionFlag.AI_SERVICE)

        val plainDns = input.dstPort == DNS_PORT || input.appProtocol == AppProtocol.DNS
        if (input.appProtocol == AppProtocol.HTTP || plainDns) bits = bits or bit(ConnectionFlag.CLEARTEXT)

        if (!input.screenOnAtStart) bits = bits or bit(ConnectionFlag.BACKGROUND)

        if (!isSystemUid(input.uid) && bypassesSystemDns(input, plainDns)) bits = bits or bit(ConnectionFlag.DNS_BYPASS)

        if (input.hasEch && hidesServerName(input.sni)) bits = bits or bit(ConnectionFlag.ECH)

        val named = input.dnsName != null || input.sni != null || input.httpHost != null
        if (!named && !plainDns && !input.privateDnsStrict && input.dstPort != DOT_PORT &&
            !isLocalAddress(input.dstIp)
        ) {
            bits = bits or bit(ConnectionFlag.DIRECT_IP)
        }

        if (input.state == ConnectionState.BLOCKED) bits = bits or bit(ConnectionFlag.BLOCKED)
        if (input.isSystemApp) bits = bits or SYSTEM_APP
        return bits
    }

    /** DNS-over-TLS, DNS-over-HTTPS/QUIC to a public resolver, or plain DNS to a hardcoded server. */
    private fun bypassesSystemDns(input: Input, plainDns: Boolean): Boolean = when {
        plainDns -> true
        input.appProtocol == AppProtocol.DOT -> true
        input.transport == Transport.TCP && input.dstPort == DOT_PORT -> true
        input.category == DomainCategory.DNS -> input.dstPort == HTTPS_PORT ||
            input.appProtocol == AppProtocol.TLS || input.appProtocol == AppProtocol.QUIC ||
            input.appProtocol == AppProtocol.HTTP
        else -> false
    }

    /**
     * Clients such as Chrome send a decoy ("GREASE") encrypted_client_hello extension on almost
     * every connection, and it cannot be told apart from real ECH on the wire. Real ECH is visible
     * only through its outer SNI, which is then a provider's shared public name instead of the
     * site the app wanted, so flag only those.
     */
    private fun hidesServerName(sni: String?): Boolean {
        val name = sni?.lowercase() ?: return false
        return ECH_PUBLIC_NAMES.any { name == it || name.endsWith(".$it") }
    }

    /** Public names that front real ECH deployments. */
    private val ECH_PUBLIC_NAMES = listOf("cloudflare-ech.com")

    /** Private, loopback, link-local and unique-local addresses (LAN devices are reached by IP). */
    fun isLocalAddress(ip: String): Boolean {
        if (ip.contains(':')) {
            val lower = ip.lowercase()
            return lower == "::1" || lower.startsWith("fc") || lower.startsWith("fd") ||
                lower.startsWith("fe8") || lower.startsWith("fe9") || lower.startsWith("fea") || lower.startsWith("feb")
        }
        val octets = ip.split('.')
        if (octets.size != 4) return false
        val a = octets[0].toIntOrNull() ?: return false
        val b = octets[1].toIntOrNull() ?: return false
        return when (a) {
            10, 127 -> true
            172 -> b in 16..31
            192 -> b == 168
            169 -> b == 254
            else -> false
        }
    }

    private const val DNS_PORT = 53
    private const val DOT_PORT = 853
    private const val HTTPS_PORT = 443
}
