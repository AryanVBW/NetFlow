package com.netflow.predict.engine.dpi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Random

class HttpRequestParserTest {

    private val simple = "GET /search?q=netflow&lang=en HTTP/1.1\r\n" +
        "Host: Example.COM:8080\r\n" +
        "User-Agent: okhttp/4.12.0\r\n" +
        "Accept: */*\r\n" +
        "\r\n"

    // ── Valid requests ──────────────────────────────────────────────────────

    @Test
    fun `parses a simple request head`() {
        val info = parsed(simple)
        assertEquals("GET", info.method)
        assertEquals("/search?q=netflow&lang=en", info.target)
        assertEquals("HTTP/1.1", info.version)
        assertEquals("example.com", info.host)
        assertEquals("okhttp/4.12.0", info.userAgent)
        assertNull(info.contentType)
        assertNull(info.contentLength)
        assertFalse(info.isChunked)
        val expectedHeaders = listOf("Host" to "Example.COM:8080", "User-Agent" to "okhttp/4.12.0", "Accept" to "*/*")
        assertEquals(expectedHeaders, info.headers)
        assertEquals(simple.length, info.headerLength)
    }

    @Test
    fun `every strict prefix needs more data`() {
        val bytes = simple.toByteArray()
        for (n in 0 until bytes.size) {
            assertEquals("prefix $n", HttpParseResult.NeedMoreData, head(bytes, n))
        }
        assertTrue(head(bytes, bytes.size) is HttpParseResult.Parsed)
    }

    @Test
    fun `accepts bare LF line endings and folded header lines`() {
        val info = parsed(
            "POST /api HTTP/1.0\nHost: api.example.net\nX-Long: first\n  second part\n\tthird\n" +
                "Content-Length: 12\n\n",
        )
        assertEquals("HTTP/1.0", info.version)
        assertEquals("first second part third", info.header("x-long"))
        assertEquals(12L, info.contentLength)
    }

    @Test
    fun `looks up headers case-insensitively and trims values`() {
        val info = parsed(
            "PUT /x HTTP/1.1\r\nhost:  cdn.example.org.  \r\nUSER-AGENT:\tApp/1.0 \r\n" +
                "content-type: application/json\r\n\r\n",
        )
        assertEquals("cdn.example.org", info.host)
        assertEquals("App/1.0", info.userAgent)
        assertEquals("application/json", info.contentType)
        assertEquals("application/json", info.header("Content-Type"))
    }

    @Test
    fun `parses content length rules`() {
        assertEquals(5L, parsed(request("Content-Length: 5, 5")).contentLength)
        assertNull(parsed(request("Content-Length: 5", "Content-Length: 6")).contentLength)
        assertNull(parsed(request("Content-Length: -1")).contentLength)
        assertNull(parsed(request("Content-Length: 12a")).contentLength)
        assertNull(parsed(request("Content-Length: 1234567890123456789")).contentLength)
    }

    @Test
    fun `detects chunked transfer coding only as the final coding`() {
        assertTrue(parsed(request("Transfer-Encoding: gzip, Chunked")).isChunked)
        assertFalse(parsed(request("Transfer-Encoding: chunked, gzip")).isChunked)
    }

    @Test
    fun `takes the host from absolute-form and authority-form targets`() {
        assertEquals("proxy.example.com", parsed("GET http://user:pw@Proxy.Example.com:3128/a?b HTTP/1.1\r\n\r\n").host)
        assertEquals("tunnel.example.com", parsed("CONNECT tunnel.example.com:443 HTTP/1.1\r\n\r\n").host)
        assertNull(parsed("OPTIONS * HTTP/1.1\r\n\r\n").host)
        assertNull(parsed("GET / HTTP/1.0\r\n\r\n").host)
    }

    @Test
    fun `normalises host values`() {
        assertEquals("2001:db8::1", HttpRequestParser.normalizeHost("[2001:DB8::1]:443"))
        assertEquals("10.0.0.2", HttpRequestParser.normalizeHost("10.0.0.2:80"))
        assertNull(HttpRequestParser.normalizeHost("bad host"))
        assertNull(HttpRequestParser.normalizeHost("[::1"))
        assertNull(HttpRequestParser.normalizeHost(""))
    }

    @Test
    fun `accepts WebDAV methods`() {
        assertEquals("PROPFIND", parsed("PROPFIND /dav/ HTTP/1.1\r\nHost: dav.example\r\nDepth: 1\r\n\r\n").method)
        assertEquals("VERSION-CONTROL", parsed("VERSION-CONTROL /f HTTP/1.1\r\n\r\n").method)
        assertEquals(HttpParseResult.NeedMoreData, head("UPDATEREDIR".toByteArray(), 11))
    }

    @Test
    fun `truncates header values to 512 characters`() {
        val info = parsed(request("Cookie: " + "a".repeat(2000)))
        assertEquals(HttpRequestParser.MAX_HEADER_VALUE_LENGTH, info.header("cookie")?.length)
    }

    @Test
    fun `parses at an offset and leaves pipelined requests for the next call`() {
        val second = "GET /two HTTP/1.1\r\nHost: b.example\r\n\r\n"
        val bytes = ("xx" + simple + second).toByteArray()
        val first = HttpRequestParser.parse(data = bytes, offset = 2, length = bytes.size - 2) as HttpParseResult.Parsed
        val next = 2 + first.info.headerLength
        val parsedSecond = HttpRequestParser.parse(data = bytes, offset = next, length = bytes.size - next)
        parsedSecond as HttpParseResult.Parsed
        assertEquals("/two", parsedSecond.info.target)
        assertEquals("b.example", parsedSecond.info.host)
    }

    @Test
    fun `ignores malformed field lines and keeps at most 128 fields`() {
        val fields = (1..200).map { "X-$it: v" } + listOf("no colon here", ": empty name")
        val info = parsed(request(*fields.toTypedArray()))
        assertEquals(128, info.headers.size)
    }

    @Test
    fun `decodes raw UTF-8 in the target`() {
        assertEquals("/caf\u00e9", parsed("GET /café HTTP/1.1\r\n\r\n").target)
    }

    // ── Rejection ───────────────────────────────────────────────────────────

    @Test
    fun `rejects input that is not an HTTP 1 request`() {
        val inputs = listOf(
            "get / HTTP/1.1\r\n\r\n",
            "GETX / HTTP/1.1\r\n\r\n",
            "GET  / HTTP/1.1\r\n\r\n",
            "GET / HTTP/2.0\r\n\r\n",
            "PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n",
            "GET /\r\n",
            "GET / HTTP/1.1\rX\r\n\r\n",
            "GET / HTTP/1.1\r\nHost: a\u0001b\r\n\r\n",
            "SSH-2.0-OpenSSH_9.6\r\n",
            "HTTP/1.1 200 OK\r\n\r\n",
            "UPDATEREDIRECTREFX / HTTP/1.1\r\n",
        ).map { it.toByteArray() } + listOf(hex("160301020001"), hex("00000000"), hex("474554ff"))
        inputs.forEach {
            assertEquals(String(it, Charsets.ISO_8859_1), HttpParseResult.NotHttp, head(it, it.size))
        }
    }

    @Test
    fun `gives up when the head exceeds 32 KB`() {
        val head = "GET / HTTP/1.1\r\nX-Pad: " + "p".repeat(HttpRequestParser.MAX_HEAD_LENGTH)
        val bytes = head.toByteArray()
        assertEquals(HttpParseResult.NotHttp, guardedParse(bytes, bytes.size))
        assertEquals(HttpParseResult.NeedMoreData, guardedParse(bytes, HttpRequestParser.MAX_HEAD_LENGTH - 1))
        val complete = (simple + "x".repeat(HttpRequestParser.MAX_HEAD_LENGTH)).toByteArray()
        assertTrue(guardedParse(complete, complete.size) is HttpParseResult.Parsed)
    }

    @Test
    fun `out of range arguments are rejected`() {
        assertEquals(HttpParseResult.NotHttp, HttpRequestParser.parse(data = ByteArray(4), offset = 3, length = 2))
        assertEquals(HttpParseResult.NotHttp, HttpRequestParser.parse(data = ByteArray(4), offset = -2, length = 1))
    }

    // ── Robustness ──────────────────────────────────────────────────────────

    @Test
    fun `random and mutated input never throws`() {
        val random = Random(17)
        val extraFields = "Content-Length: 10\r\nTransfer-Encoding: chunked\r\n X: y\r\n\r\n"
        val base = (simple.dropLast(2) + extraFields).toByteArray()
        repeat(30_000) {
            val data = if (it % 2 == 0) {
                ByteArray(random.nextInt(300)).also { b -> random.nextBytes(b) }
            } else {
                base.copyOf(random.nextInt(base.size + 1)).also { b ->
                    if (b.isNotEmpty()) {
                        repeat(1 + random.nextInt(3)) { b[random.nextInt(b.size)] = random.nextInt(256).toByte() }
                    }
                }
            }
            try {
                head(data, data.size)
            } catch (e: RuntimeException) {
                fail("threw $e for ${data.toHexString()}")
            }
        }
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    private fun head(bytes: ByteArray, length: Int) =
        HttpRequestParser.parseHead(data = bytes, offset = 0, length = length)

    private fun guardedParse(bytes: ByteArray, length: Int) =
        HttpRequestParser.parse(data = bytes, offset = 0, length = length)

    private fun request(vararg fields: String): String =
        "POST /submit HTTP/1.1\r\nHost: example.com\r\n" + fields.joinToString("") { "$it\r\n" } + "\r\n"

    private fun parsed(text: String): HttpRequestInfo {
        val bytes = text.toByteArray(Charsets.UTF_8)
        return when (val result = head(bytes, bytes.size)) {
            is HttpParseResult.Parsed -> result.info
            else -> throw AssertionError("expected Parsed but was $result for $text")
        }
    }
}
