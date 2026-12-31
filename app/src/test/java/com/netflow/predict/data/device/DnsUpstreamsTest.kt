package com.netflow.predict.data.device

import com.netflow.predict.ui.state.DnsUpstream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class DnsUpstreamsTest {

    private fun hosts(choice: DnsUpstream, network: List<InetAddress> = emptyList()) =
        DnsUpstreams.servers(choice, network).map { it.address.hostAddress to it.port }

    @Test
    fun `network choice uses the network's resolvers on port 53`() {
        val network = listOf(InetAddress.getByName("192.168.1.1"), InetAddress.getByName("fe80::1"))
        val servers = hosts(DnsUpstream.NETWORK, network)
        assertEquals("192.168.1.1" to 53, servers[0])
        assertEquals(2, servers.size)
    }

    @Test
    fun `network choice falls back to public resolvers when the network has none`() {
        assertEquals(listOf("1.1.1.1", "1.0.0.1", "8.8.8.8", "8.8.4.4"), hosts(DnsUpstream.NETWORK).map { it.first })
    }

    @Test
    fun `public resolvers list IPv4 before IPv6`() {
        val cloudflare = hosts(DnsUpstream.CLOUDFLARE)
        assertEquals(listOf("1.1.1.1", "1.0.0.1"), cloudflare.take(2).map { it.first })
        assertTrue(cloudflare.drop(2).all { it.first?.contains(':') == true })
        assertEquals("8.8.8.8", hosts(DnsUpstream.GOOGLE).first().first)
        assertEquals("9.9.9.9", hosts(DnsUpstream.QUAD9).first().first)
        assertTrue(DnsUpstream.entries.all { choice -> hosts(choice).all { it.second == 53 } })
    }
}
