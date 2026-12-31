package com.netflow.predict.engine.intel

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class DomainIntelTest {

    // ── Suffix matching ─────────────────────────────────────────────────────

    @Test
    fun `matches exact names and subdomains on label boundaries`() {
        val doubleClick =
            DomainIntelInfo(category = DomainCategory.ADVERTISING, organization = "Google", service = "DoubleClick")
        assertEquals(doubleClick, DomainIntel.classify("doubleclick.net"))
        assertEquals(DomainCategory.ADVERTISING, DomainIntel.classify("googleads.g.doubleclick.net").category)
        assertEquals(DomainIntelInfo.UNKNOWN, DomainIntel.classify("notdoubleclick.net"))
        assertEquals(DomainIntelInfo.UNKNOWN, DomainIntel.classify("doubleclick.net.example.org"))
        assertEquals(DomainIntelInfo.UNKNOWN, DomainIntel.classify("net"))
    }

    @Test
    fun `ignores case and one trailing dot`() {
        assertEquals(DomainCategory.ANALYTICS, DomainIntel.classify("SSL.Google-Analytics.COM.").category)
        assertEquals(DomainIntelInfo.UNKNOWN, DomainIntel.classify("google-analytics.com.."))
    }

    @Test
    fun `the longest suffix wins`() {
        val cases = mapOf(
            "connectivitycheck.gstatic.com" to DomainCategory.PLATFORM,
            "fonts.gstatic.com" to DomainCategory.CDN,
            "csi.gstatic.com" to DomainCategory.ANALYTICS,
            "tracking.intl.miui.com" to DomainCategory.ANALYTICS,
            "update.miui.com" to DomainCategory.PLATFORM,
            "graph.facebook.com" to DomainCategory.SOCIAL,
            "an.facebook.com" to DomainCategory.ADVERTISING,
            "www.facebook.com" to DomainCategory.SOCIAL,
            "cdn.oaistatic.com" to DomainCategory.CDN,
            "copilot-proxy.githubusercontent.com" to DomainCategory.AI,
            "raw.githubusercontent.com" to DomainCategory.CDN,
            "1.2.3.4.bc.googleusercontent.com" to DomainCategory.CLOUD,
            "lh3.googleusercontent.com" to DomainCategory.CDN,
            "dashscope.aliyuncs.com" to DomainCategory.AI,
            "oss-cn-hangzhou.aliyuncs.com" to DomainCategory.CLOUD,
            "myresource.openai.azure.com" to DomainCategory.AI,
            "metrics2.data.hicloud.com" to DomainCategory.ANALYTICS,
            "adx-dre.op.hicloud.com" to DomainCategory.ADVERTISING,
            "grs.hicloud.com" to DomainCategory.PLATFORM,
            "px.ads.linkedin.com" to DomainCategory.ADVERTISING,
            "www.linkedin.com" to DomainCategory.SOCIAL,
        )
        cases.forEach { (host, category) -> assertEquals(host, category, DomainIntel.classify(host).category) }
    }

    @Test
    fun `names specific AI services`() {
        val openAi = DomainIntelInfo(category = DomainCategory.AI, organization = "OpenAI", service = "OpenAI API")
        assertEquals(openAi, DomainIntel.classify("api.openai.com"))
        assertEquals("ChatGPT", DomainIntel.classify("chatgpt.com").service)
        assertEquals("Claude", DomainIntel.classify("claude.ai").service)
        assertEquals("Gemini API", DomainIntel.classify("generativelanguage.googleapis.com").service)
        assertEquals(DomainCategory.AI, DomainIntel.classify("firebasevertexai.googleapis.com").category)
        assertEquals("Vertex AI", DomainIntel.classify("europe-west4-aiplatform.googleapis.com").service)
        assertEquals("Vertex AI", DomainIntel.classify("us-central1-aiplatform.googleapis.com").service)
        assertEquals(DomainIntelInfo.UNKNOWN, DomainIntel.classify("maps.googleapis.com"))
        assertEquals(DomainIntelInfo.UNKNOWN, DomainIntel.classify("googleapis.com"))
    }

    @Test
    fun `classifies representative platform, tracker and DNS hosts`() {
        assertEquals(DomainCategory.PLATFORM, DomainIntel.classify("android.googleapis.com").category)
        assertEquals(DomainCategory.PLATFORM, DomainIntel.classify("alt3-mtalk.google.com").category)
        assertEquals(DomainCategory.ANALYTICS, DomainIntel.classify("o450.ingest.us.sentry.io").category)
        assertEquals(DomainCategory.ANALYTICS, DomainIntel.classify("launches.appsflyersdk.com").category)
        assertEquals(DomainCategory.ADVERTISING, DomainIntel.classify("aax-eu.amazon-adsystem.com").category)
        assertEquals(DomainCategory.DNS, DomainIntel.classify("dns.google").category)
        assertEquals(DomainCategory.DNS, DomainIntel.classify("mozilla.cloudflare-dns.com").category)
        assertEquals(DomainCategory.DNS, DomainIntel.classify("abc123.dns.nextdns.io").category)
        assertTrue(DomainIntel.classify("app-measurement.com").category.isTracker)
        assertFalse(DomainIntel.classify("cloudfront.net").category.isTracker)
    }

    // ── IP literals ─────────────────────────────────────────────────────────

    @Test
    fun `recognises public resolver addresses in any textual form`() {
        val google = DomainIntelInfo(
            category = DomainCategory.DNS,
            organization = "Google",
            service = "Google Public DNS",
        )
        assertEquals(google, DomainIntel.classify("8.8.8.8"))
        assertEquals(google, DomainIntel.classify("2001:4860:4860::8888"))
        assertEquals(google, DomainIntel.classify("2001:4860:4860:0:0:0:0:8888"))
        assertEquals(google, DomainIntel.classify("[2001:4860:4860::8844]"))
        assertEquals("Cloudflare DNS", DomainIntel.classify("[2606:4700:4700::1111]").service)
        assertEquals("Cloudflare DNS", DomainIntel.classify("::ffff:1.1.1.1").service)
        assertEquals("NextDNS", DomainIntel.classify("45.90.28.123").service)
        assertEquals("NextDNS", DomainIntel.classify("2a07:a8c1::ab:cdef").service)
        assertEquals("Quad9", DomainIntel.classify("2620:fe::fe").service)
        assertEquals("AdGuard DNS", DomainIntel.classify("2a10:50c0::ad1:ff").service)
    }

    @Test
    fun `other addresses and malformed literals are unknown`() {
        val unknown = listOf(
            "8.8.8.9", "1.2.3", "256.1.1.1", "1.2.3.4.5", "fe80::1%wlan0", "2001:4860:4860::8889", "::", "[::1",
            "1::2::3",
        )
        unknown.forEach {
            assertEquals(it, DomainIntelInfo.UNKNOWN, DomainIntel.classify(it))
        }
    }

    @Test
    fun `parses IPv6 text forms`() {
        val out = LongArray(2)
        assertTrue(parse6("::", out))
        assertArrayEquals(longArrayOf(0, 0), out)
        assertTrue(parse6("::1", out))
        assertArrayEquals(longArrayOf(0, 1), out)
        assertTrue(parse6("2001:db8::", out))
        assertArrayEquals(longArrayOf(0x20010db800000000L, 0), out)
        assertTrue(parse6("1:2:3:4:5:6:7:8", out))
        assertArrayEquals(longArrayOf(0x0001000200030004L, 0x0005000600070008L), out)
        assertTrue(parse6("64:ff9b::192.0.2.33", out))
        assertArrayEquals(longArrayOf(0x0064ff9b00000000L, 0xc0000221L), out)
        val invalid = listOf(
            ":::", "1::2::3", "12345::", "1:2:3:4:5:6:7:8:9", "1:2:3:4:5:6:7", ":1:2", "1:", "g::1", "::1.2.3",
        )
        invalid.forEach {
            assertFalse(it, parse6(it, out))
        }
    }

    private fun parse6(text: String, out: LongArray) =
        IpLiterals.parseIpv6(text = text, start = 0, end = text.length, out = out)

    // ── Robustness ──────────────────────────────────────────────────────────

    @Test
    fun `odd input is unknown and never throws`() {
        val odd = listOf(
            null, "", ".", "..", "a..doubleclick.net", "-", "x".repeat(300), "dóubleclick.net", "\u0000",
            " doubleclick.net", "[]",
        )
        odd.forEach {
            assertEquals(it.toString(), DomainIntelInfo.UNKNOWN, DomainIntel.classify(it))
        }
    }

    @Test
    fun `is safe to use from many threads`() {
        val pool = Executors.newFixedThreadPool(8)
        try {
            val results = (1..32).map {
                pool.submit(Callable { (1..2_000).map { DomainIntel.classify("api.openai.com").category }.toSet() })
            }.map { it.get() }
            results.forEach { assertEquals(setOf(DomainCategory.AI), it) }
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun `classifies 100 000 hosts in well under a second`() {
        val hosts = listOf(
            "googleads.g.doubleclick.net", "www.example.com", "api.openai.com", "e2.c10r.facebook.com",
            "connectivitycheck.gstatic.com", "8.8.8.8", "Some.Very.Long.Unknown.Hostname.example.co.uk.",
            "2001:4860:4860::8888", "o1.ingest.sentry.io", "r3---sn-ab5l6nzr.googlevideo.com",
        )
        repeat(20_000) { DomainIntel.classify(hosts[it % hosts.size]) } // warm-up
        val start = System.nanoTime()
        var trackers = 0
        repeat(100_000) { if (DomainIntel.classify(hosts[it % hosts.size]).category.isTracker) trackers++ }
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertEquals(20_000, trackers)
        assertTrue("took $elapsedMs ms", elapsedMs < 1_000)
    }

    // ── Catalogue integrity ─────────────────────────────────────────────────

    @Test
    fun `catalogue entries are well formed and unique`() {
        val entries = DomainIntelData.entries()
        val keys = entries.map { it.key }
        val duplicates = keys.groupBy { it }.filter { it.value.size > 1 }.keys
        assertEquals("duplicates: $duplicates", keys.size, keys.toSet().size)
        assertEquals(keys.size, DomainIntel.suffixCount)
        assertTrue("only ${keys.size} entries", keys.size in 400..900)
        entries.forEach { entry ->
            val key = entry.key
            assertTrue(key, key.isNotEmpty() && key.contains('.') && !key.startsWith('.') && !key.endsWith('.'))
            assertTrue(key, key.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' })
            assertTrue(key, entry.info.category != DomainCategory.UNKNOWN)
            assertFalse(key, entry.info.organization.isNullOrBlank() || entry.info.service.isNullOrBlank())
            assertEquals(key, entry.info, DomainIntel.classify(key))
        }
        DomainIntelData.addresses().forEach { entry ->
            val address = entry.key.substringBefore('/')
            assertEquals(entry.key, entry.info, DomainIntel.classify(address))
            assertEquals(DomainCategory.DNS, entry.info.category)
        }
    }
}
