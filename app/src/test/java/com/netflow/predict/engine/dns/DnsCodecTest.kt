package com.netflow.predict.engine.dns

import com.netflow.predict.engine.net.InetText
import com.netflow.predict.engine.net.readLong
import com.netflow.predict.engine.testing.DnsWire
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Random

class DnsCodecTest {

    @Test
    fun `parses a query header and question`() {
        val query = DnsWire.query(0x1234, "WWW.Example.COM", DnsType.HTTPS)
        val message = requireNotNull(DnsParser.parse(query, 0, query.size))
        assertEquals(0x1234, message.id)
        assertFalse(message.isResponse)
        assertEquals(1, message.questions.size)
        assertEquals("www.example.com", message.questions[0].name)
        assertEquals(DnsType.HTTPS, message.questions[0].type)
        assertEquals(query.size, message.questionEnd)
    }

    @Test
    fun `follows compression pointers through a CNAME chain`() {
        val wire = DnsWire(7, DnsWire.RESPONSE_FLAGS).question("www.example.com", DnsType.A)
        val records = ByteArrayOutputStream()
        // Answer 1: www.example.com (ptr 12) CNAME cdn.example.com ("cdn" + ptr to "example.com" at 16).
        val cnameRdata = byteArrayOf(3, 'c'.code.toByte(), 'd'.code.toByte(), 'n'.code.toByte(), 0xC0.toByte(), 16)
        records.write(byteArrayOf(0xC0.toByte(), 12, 0, 5, 0, 1, 0, 0, 0x0E, 0x10, 0, cnameRdata.size.toByte()))
        records.write(cnameRdata)
        // Answer 2: cdn.example.com (ptr to the CNAME target) A 192.0.2.7, TTL 60.
        val cnameTargetOffset = wire.size + 12
        records.write(byteArrayOf(0xC0.toByte(), cnameTargetOffset.toByte(), 0, 1, 0, 1, 0, 0, 0, 60, 0, 4, 192.toByte(), 0, 2, 7))
        val response = wire.raw(records.toByteArray(), answerCount = 2).build()

        val message = requireNotNull(DnsParser.parse(response, 0, response.size))
        assertTrue(message.isResponse)
        assertEquals(2, message.answers.size)
        assertEquals("www.example.com", message.answers[0].name)
        assertEquals("cdn.example.com", message.answers[0].target)
        assertEquals("cdn.example.com", message.answers[1].name)
        assertEquals("192.0.2.7", message.answers[1].text)

        val summary = DnsAnswers.summarize(message, DnsType.A)
        assertEquals("NOERROR", summary.responseCode)
        assertEquals(listOf("192.0.2.7"), summary.answers)
        assertEquals(listOf("cdn.example.com"), summary.cnames)
        assertEquals(60, summary.ttlSeconds)

        val cache = DnsNameCache()
        DnsAnswers.learn(message, "www.example.com", cache, now = 0)
        assertEquals("www.example.com", cache.lookup(false, 0, 0xC0000207L, now = 1_000))
    }

    @Test
    fun `rejects compression loops and forward pointers`() {
        val header = DnsWire(1, DnsWire.QUERY_FLAGS).build()
        DnsWire.put16(header, 4, 1)
        // Question name is a pointer to itself (offset 12).
        val selfLoop = header + byteArrayOf(0xC0.toByte(), 12, 0, 1, 0, 1)
        assertNull(DnsParser.parse(selfLoop, 0, selfLoop.size))
        // Pointer forward to offset 20.
        val forward = header + byteArrayOf(0xC0.toByte(), 20, 0, 1, 0, 1, 0, 0, 1, 'a'.code.toByte(), 0)
        assertNull(DnsParser.parse(forward, 0, forward.size))
        // Label loop: "a" then pointer back to the same label start (bounded by hop and length limits).
        val labelLoop = header + byteArrayOf(1, 'a'.code.toByte(), 0xC0.toByte(), 12, 0, 1, 0, 1)
        assertNull(DnsParser.parse(labelLoop, 0, labelLoop.size))
    }

    @Test
    fun `decodes HTTPS records with alpn, hints and ech`() {
        val rdata = ByteArrayOutputStream().apply {
            write(byteArrayOf(0, 1, 0)) // priority 1, target "."
            write(byteArrayOf(0, 1, 0, 6, 2, 'h'.code.toByte(), '3'.code.toByte(), 2, 'h'.code.toByte(), '2'.code.toByte()))
            write(byteArrayOf(0, 4, 0, 4, 1, 2, 3, 4))
            write(byteArrayOf(0, 5, 0, 3, 9, 9, 9))
            write(byteArrayOf(0, 6, 0, 16))
            write(requireNotNull(InetText.parseLiteral("2001:db8::1")))
        }.toByteArray()
        val response = DnsWire(2, DnsWire.RESPONSE_FLAGS)
            .question("example.com", DnsType.HTTPS)
            .answer("example.com", DnsType.HTTPS, ttl = 300, rdata = rdata)
            .build()
        val message = requireNotNull(DnsParser.parse(response, 0, response.size))
        val record = message.answers.single()
        val svcb = requireNotNull(record.svcb)
        assertEquals(1, svcb.priority)
        assertEquals("", svcb.target)
        assertEquals(listOf("h3", "h2"), svcb.alpn)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), svcb.ipv4Hints.single())
        assertEquals("2001:db8::1", InetText.format(svcb.ipv6Hints.single()))
        assertTrue(svcb.hasEch)
        assertEquals("1 . alpn=h3,h2 ipv4hint=1.2.3.4 ech ipv6hint=2001:db8::1", record.text)

        val cache = DnsNameCache()
        DnsAnswers.learn(message, "example.com", cache, now = 0)
        assertEquals("example.com", cache.lookup(false, 0, 0x01020304L, now = 0))
    }

    @Test
    fun `presents TXT, MX, AAAA and PTR records`() {
        val response = DnsWire(3, DnsWire.RESPONSE_FLAGS)
            .question("example.com", DnsType.TXT)
            .answer("example.com", DnsType.TXT, 60, byteArrayOf(5) + "v=a\"b".toByteArray() + byteArrayOf(2, 'h'.code.toByte(), 'i'.code.toByte()))
            .answer("example.com", DnsType.MX, 60, byteArrayOf(0, 10) + DnsWire.encodeName("mail.example.com"))
            .answer("example.com", DnsType.AAAA, 60, requireNotNull(InetText.parseLiteral("2001:db8::5")))
            .answer("4.3.2.1.in-addr.arpa", DnsType.PTR, 60, DnsWire.encodeName("host.example.net"))
            .build()
        val message = requireNotNull(DnsParser.parse(response, 0, response.size))
        assertEquals("\"v=a\\\"b\" \"hi\"", message.answers[0].text)
        assertEquals("10 mail.example.com", message.answers[1].text)
        assertEquals("2001:db8::5", message.answers[2].text)
        assertEquals("host.example.net", message.answers[3].text)
    }

    @Test
    fun `truncated and random input never throws`() {
        val response = DnsWire(4, DnsWire.RESPONSE_FLAGS)
            .question("a.example.com", DnsType.A)
            .answer("a.example.com", DnsType.A, 60, byteArrayOf(1, 2, 3, 4))
            .build()
        for (length in 0..response.size) {
            val message = DnsParser.parse(response, 0, length)
            if (length < 12) assertNull(message)
        }
        val random = Random(9)
        repeat(20_000) {
            val data = ByteArray(random.nextInt(200)).also(random::nextBytes)
            DnsParser.parse(data, 0, data.size)
        }
    }

    @Test
    fun `blocked responses answer A and AAAA with unspecified addresses`() {
        for ((type, expected) in listOf(DnsType.A to "0.0.0.0", DnsType.AAAA to "::")) {
            val query = DnsWire.query(0x55, "ads.example.com", type)
            val message = requireNotNull(DnsParser.parse(query, 0, query.size))
            val out = ByteArray(512)
            val length = DnsResponses.blocked(query, 0, message, out, 0)
            val response = requireNotNull(DnsParser.parse(out, 0, length))
            assertTrue(response.isResponse)
            assertEquals(0x55, response.id)
            assertEquals(DnsRcode.NOERROR, response.rcode)
            assertEquals("ads.example.com", response.questions.single().name)
            val answer = response.answers.single()
            assertEquals(expected, answer.text)
            assertEquals(60L, answer.ttl)
            assertEquals("ads.example.com", answer.name)
        }
        val txt = DnsWire.query(0x56, "ads.example.com", DnsType.TXT)
        val out = ByteArray(512)
        val length = DnsResponses.blocked(txt, 0, requireNotNull(DnsParser.parse(txt, 0, txt.size)), out, 0)
        val response = requireNotNull(DnsParser.parse(out, 0, length))
        assertEquals(DnsRcode.NXDOMAIN, response.rcode)
        assertTrue(response.answers.isEmpty())
    }

    @Test
    fun `error responses echo the question or only the header`() {
        val query = DnsWire.query(0x77, "x.example.com", DnsType.A)
        val out = ByteArray(512)
        val parsed = DnsParser.parse(query, 0, query.size)
        val length = DnsResponses.error(query, 0, query.size, parsed, DnsRcode.SERVFAIL, out, 0)
        val response = requireNotNull(DnsParser.parse(out, 0, length))
        assertEquals(DnsRcode.SERVFAIL, response.rcode)
        assertEquals("x.example.com", response.questions.single().name)

        val truncated = DnsResponses.error(query, 0, query.size, parsed, DnsRcode.NOERROR, out, 0, truncated = true)
        assertTrue(requireNotNull(DnsParser.parse(out, 0, truncated)).isTruncated)

        val headerOnly = DnsResponses.error(query, 0, query.size, null, DnsRcode.FORMERR, out, 0)
        assertEquals(12, headerOnly)
        val formErr = requireNotNull(DnsParser.parse(out, 0, headerOnly))
        assertEquals(DnsRcode.FORMERR, formErr.rcode)
        assertTrue(formErr.questions.isEmpty())
    }

    @Test
    fun `name cache clamps TTLs and evicts least recently used entries`() {
        val cache = DnsNameCache(maxEntries = 2)
        cache.put(byteArrayOf(1, 1, 1, 1), "one.example", ttlSeconds = 1, now = 0)
        // A 1 s TTL is clamped to 60 s.
        assertEquals("one.example", cache.lookup(false, 0, 0x01010101L, now = 59_000))
        assertNull(cache.lookup(false, 0, 0x01010101L, now = 60_000))
        cache.put(byteArrayOf(2, 2, 2, 2), "two.example", 3_600, now = 0)
        cache.put(byteArrayOf(3, 3, 3, 3), "three.example", 3_600, now = 0)
        cache.lookup(false, 0, 0x02020202L, now = 1)
        cache.put(byteArrayOf(4, 4, 4, 4), "four.example", 3_600, now = 2)
        assertNull(cache.lookup(false, 0, 0x03030303L, now = 3))
        assertEquals("two.example", cache.lookup(false, 0, 0x02020202L, now = 3))
        // TTLs above 6 h are clamped.
        val ipv6 = requireNotNull(InetText.parseLiteral("2001:db8::9"))
        cache.put(ipv6, "six.example", 7 * 24 * 3600L, now = 0)
        val high = readLong(ipv6, 0)
        val low = readLong(ipv6, 8)
        assertEquals("six.example", cache.lookup(true, high, low, now = DnsNameCache.MAX_TTL_MS - 1))
        assertNull(cache.lookup(true, high, low, now = DnsNameCache.MAX_TTL_MS))
    }
}
