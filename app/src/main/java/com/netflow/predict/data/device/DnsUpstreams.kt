package com.netflow.predict.data.device

import com.netflow.predict.engine.EngineConfig
import com.netflow.predict.ui.state.DnsUpstream
import java.net.InetAddress
import java.net.InetSocketAddress

/** Upstream resolvers for the engine's virtual DNS server. */
object DnsUpstreams {
    private const val DNS_PORT = 53

    private val CLOUDFLARE = listOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001")
    private val GOOGLE = listOf("8.8.8.8", "8.8.4.4", "2001:4860:4860::8888", "2001:4860:4860::8844")
    private val QUAD9 = listOf("9.9.9.9", "149.112.112.112", "2620:fe::fe", "2620:fe::9")

    /**
     * Resolvers for [choice] in priority order (IPv4 first for public resolvers). NETWORK uses the
     * underlying network's servers and falls back to Cloudflare and Google when it has none.
     */
    fun servers(choice: DnsUpstream, networkServers: List<InetAddress>): List<InetSocketAddress> = when (choice) {
        DnsUpstream.NETWORK ->
            networkServers
                .filterNot { it in ownAddresses }
                .map { InetSocketAddress(it, DNS_PORT) }
                .ifEmpty { literals(CLOUDFLARE.take(2) + GOOGLE.take(2)) }
        DnsUpstream.CLOUDFLARE -> literals(CLOUDFLARE)
        DnsUpstream.GOOGLE -> literals(GOOGLE)
        DnsUpstream.QUAD9 -> literals(QUAD9)
    }

    /**
     * NetFlow's own TUN and virtual-DNS addresses. Forwarding to them would loop back into the
     * engine, so they are never used as upstream resolvers even if a VPN network leaks through.
     */
    private val ownAddresses: Set<InetAddress> = EngineConfig().let { config ->
        listOf(config.virtualDnsV4, config.virtualDnsV6, config.tunAddressV4, config.tunAddressV6)
            .mapTo(HashSet()) { InetAddress.getByName(it) }
    }

    /** Numeric literals are parsed locally: InetAddress.getByName never performs a lookup for them. */
    private fun literals(addresses: List<String>): List<InetSocketAddress> =
        addresses.map { InetSocketAddress(InetAddress.getByName(it), DNS_PORT) }
}
