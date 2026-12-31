package com.netflow.predict.data.capture

import com.netflow.predict.engine.AppProtocol
import com.netflow.predict.engine.ConnectionState
import com.netflow.predict.engine.Transport
import com.netflow.predict.engine.intel.DomainCategory
import com.netflow.predict.ui.state.ConnectionFlag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionFlagsTest {

    private fun input(
        uid: Int = 10_123,
        transport: Transport = Transport.TCP,
        dstIp: String = "93.184.216.34",
        dstPort: Int = 443,
        appProtocol: AppProtocol = AppProtocol.TLS,
        sni: String? = "example.com",
        httpHost: String? = null,
        dnsName: String? = "example.com",
        hasEch: Boolean = false,
        state: ConnectionState = ConnectionState.OPEN,
        screenOnAtStart: Boolean = true,
        category: DomainCategory = DomainCategory.UNKNOWN,
        isSystemApp: Boolean = false,
        privateDnsStrict: Boolean = false,
    ) = ConnectionFlags.Input(
        uid = uid,
        transport = transport,
        dstIp = dstIp,
        dstPort = dstPort,
        appProtocol = appProtocol,
        sni = sni,
        httpHost = httpHost,
        dnsName = dnsName,
        hasEch = hasEch,
        state = state,
        screenOnAtStart = screenOnAtStart,
        category = category,
        isSystemApp = isSystemApp,
        privateDnsStrict = privateDnsStrict,
    )

    private fun flags(input: ConnectionFlags.Input) = ConnectionFlags.toSet(ConnectionFlags.compute(input))

    @Test
    fun `plain TLS connection to an unknown host has no flags`() {
        assertEquals(emptySet<ConnectionFlag>(), flags(input()))
    }

    @Test
    fun `advertising and analytics destinations are trackers`() {
        assertTrue(ConnectionFlag.TRACKER in flags(input(category = DomainCategory.ADVERTISING)))
        assertTrue(ConnectionFlag.TRACKER in flags(input(category = DomainCategory.ANALYTICS)))
        assertFalse(ConnectionFlag.TRACKER in flags(input(category = DomainCategory.CDN)))
    }

    @Test
    fun `AI category is flagged as AI service`() {
        assertEquals(setOf(ConnectionFlag.AI_SERVICE), flags(input(category = DomainCategory.AI)))
    }

    @Test
    fun `cleartext HTTP is flagged`() {
        val result = flags(input(dstPort = 80, appProtocol = AppProtocol.HTTP, sni = null, httpHost = "example.com"))
        assertEquals(setOf(ConnectionFlag.CLEARTEXT), result)
    }

    @Test
    fun `plain DNS to a hardcoded server is cleartext and bypasses system DNS`() {
        val result = flags(
            input(transport = Transport.UDP, dstIp = "8.8.8.8", dstPort = 53, appProtocol = AppProtocol.DNS, sni = null, dnsName = null)
        )
        assertEquals(setOf(ConnectionFlag.CLEARTEXT, ConnectionFlag.DNS_BYPASS), result)
    }

    @Test
    fun `DNS over TLS and DNS over HTTPS to public resolvers bypass system DNS`() {
        val dot = flags(input(dstIp = "1.1.1.1", dstPort = 853, appProtocol = AppProtocol.DOT, sni = null, dnsName = null))
        assertTrue(ConnectionFlag.DNS_BYPASS in dot)
        assertFalse(ConnectionFlag.DIRECT_IP in dot)
        val doh = flags(input(sni = "cloudflare-dns.com", category = DomainCategory.DNS))
        assertTrue(ConnectionFlag.DNS_BYPASS in doh)
    }

    @Test
    fun `system UIDs never get the DNS bypass flag`() {
        val result = flags(input(uid = 1051, dstIp = "1.1.1.1", dstPort = 853, appProtocol = AppProtocol.DOT, sni = null, dnsName = null))
        assertFalse(ConnectionFlag.DNS_BYPASS in result)
    }

    @Test
    fun `connections without any name are direct IP unless local or under strict private DNS`() {
        val direct = input(sni = null, dnsName = null, appProtocol = AppProtocol.UNKNOWN)
        assertTrue(ConnectionFlag.DIRECT_IP in flags(direct))
        assertFalse(ConnectionFlag.DIRECT_IP in flags(direct.copy(dstIp = "192.168.1.20")))
        assertFalse(ConnectionFlag.DIRECT_IP in flags(direct.copy(dstIp = "fd00::1")))
        assertFalse(ConnectionFlag.DIRECT_IP in flags(direct.copy(privateDnsStrict = true)))
        assertFalse(ConnectionFlag.DIRECT_IP in flags(direct.copy(dnsName = "example.com")))
    }

    @Test
    fun `background, ECH and blocked states are flagged`() {
        val result = flags(
            input(sni = "cloudflare-ech.com", screenOnAtStart = false, hasEch = true, state = ConnectionState.BLOCKED)
        )
        assertEquals(setOf(ConnectionFlag.BACKGROUND, ConnectionFlag.ECH, ConnectionFlag.BLOCKED), result)
    }

    @Test
    fun `decoy ECH with the real server name is not flagged`() {
        assertFalse(ConnectionFlag.ECH in flags(input(sni = "www.youtube.com", hasEch = true)))
        assertFalse(ConnectionFlag.ECH in flags(input(sni = null, hasEch = true)))
    }

    @Test
    fun `system app bit is internal and not exposed as a flag`() {
        val bits = ConnectionFlags.compute(input(isSystemApp = true))
        assertTrue(bits and ConnectionFlags.SYSTEM_APP != 0)
        assertEquals(emptySet<ConnectionFlag>(), ConnectionFlags.toSet(bits))
    }

    @Test
    fun `flag bits round trip through sets`() {
        val all = ConnectionFlag.entries.toSet()
        assertEquals(all, ConnectionFlags.toSet(ConnectionFlags.of(*ConnectionFlag.entries.toTypedArray())))
        assertEquals(ConnectionFlags.PUBLIC_MASK, ConnectionFlags.of(*ConnectionFlag.entries.toTypedArray()))
        assertTrue(ConnectionFlags.has(ConnectionFlags.STICKY_MASK, ConnectionFlag.PII))
        assertTrue(ConnectionFlags.has(ConnectionFlags.STICKY_MASK, ConnectionFlag.LARGE_UPLOAD))
    }

    @Test
    fun `local address detection covers private ranges`() {
        listOf("10.0.0.1", "172.16.5.4", "172.31.255.255", "192.168.0.1", "169.254.1.1", "127.0.0.1", "fe80::1", "fc00::2", "::1")
            .forEach { assertTrue(it, ConnectionFlags.isLocalAddress(it)) }
        listOf("172.32.0.1", "8.8.8.8", "100.64.0.1", "2001:db8::1", "not-an-ip")
            .forEach { assertFalse(it, ConnectionFlags.isLocalAddress(it)) }
    }
}
