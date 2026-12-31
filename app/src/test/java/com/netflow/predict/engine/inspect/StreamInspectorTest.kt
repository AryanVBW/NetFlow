package com.netflow.predict.engine.inspect

import com.netflow.predict.engine.dpi.HttpParseResult
import com.netflow.predict.engine.dpi.HttpRequestInfo
import com.netflow.predict.engine.dpi.TlsClientHelloInfo
import com.netflow.predict.engine.dpi.TlsParseResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamInspectorTest {

    /** Simplified parsers with the same result contract as the DPI parsers. */
    private object FakeParsers : StreamParsers {
        override fun parseTls(data: ByteArray, offset: Int, length: Int): TlsParseResult {
            if (length == 0) return TlsParseResult.NeedMoreData
            if (data[offset].toInt() != 0x16) return TlsParseResult.NotTls
            if (length < 5) return TlsParseResult.NeedMoreData
            val recordLength = ((data[offset + 3].toInt() and 0xFF) shl 8) or (data[offset + 4].toInt() and 0xFF)
            if (length < 5 + recordLength) return TlsParseResult.NeedMoreData
            return TlsParseResult.Parsed(TlsClientHelloInfo("tls.example", listOf("h2"), "1.3", hasEch = false, ja4 = null))
        }

        override fun parseHttp(data: ByteArray, offset: Int, length: Int): HttpParseResult {
            val text = String(data, offset, length, Charsets.ISO_8859_1)
            if (!text.first().isUpperCase()) return HttpParseResult.NotHttp
            val end = text.indexOf("\r\n\r\n")
            if (end < 0) return HttpParseResult.NeedMoreData
            val lines = text.substring(0, end).split("\r\n")
            val (method, target, version) = lines[0].split(" ")
            val headers = lines.drop(1).map { it.substringBefore(":") to it.substringAfter(":").trim() }
            fun header(name: String) = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second
            return HttpParseResult.Parsed(
                HttpRequestInfo(
                    method = method,
                    target = target,
                    version = version,
                    host = header("Host"),
                    userAgent = header("User-Agent"),
                    contentType = header("Content-Type"),
                    contentLength = header("Content-Length")?.toLong(),
                    isChunked = header("Transfer-Encoding")?.contains("chunked") == true,
                    headers = headers,
                    headerLength = end + 4,
                ),
            )
        }
    }

    private class Recorder : StreamInspector.Listener {
        val tls = ArrayList<TlsClientHelloInfo>()
        val requests = ArrayList<Pair<HttpRequestInfo, String?>>()

        override fun onTlsClientHello(info: TlsClientHelloInfo) {
            tls.add(info)
        }

        override fun onHttpRequest(info: HttpRequestInfo, body: ByteArray?, bodyLength: Int) {
            requests.add(info to body?.let { String(it, 0, bodyLength, Charsets.ISO_8859_1) })
        }
    }

    private fun feed(inspector: StreamInspector, bytes: ByteArray, chunk: Int) {
        var offset = 0
        while (offset < bytes.size) {
            val n = minOf(chunk, bytes.size - offset)
            inspector.onClientData(bytes, offset, n)
            offset += n
        }
    }

    @Test
    fun `reports a ClientHello split across segments once`() {
        val recorder = Recorder()
        val inspector = StreamInspector(recorder, parsers = FakeParsers)
        val hello = byteArrayOf(0x16, 3, 1, 0, 100) + ByteArray(100)
        feed(inspector, hello, chunk = 7)
        assertEquals(1, recorder.tls.size)
        assertEquals("tls.example", recorder.tls[0].sni)
        assertTrue(inspector.isDone)
        inspector.onClientData(hello, 0, hello.size)
        assertEquals(1, recorder.tls.size)
    }

    @Test
    fun `gives up on streams that are neither TLS nor HTTP`() {
        val recorder = Recorder()
        val inspector = StreamInspector(recorder, parsers = FakeParsers)
        inspector.onClientData(byteArrayOf(0, 1, 2, 3), 0, 4)
        assertTrue(inspector.isDone)
        assertTrue(recorder.tls.isEmpty() && recorder.requests.isEmpty())
    }

    @Test
    fun `follows keep-alive requests with bodies split across segments`() {
        val recorder = Recorder()
        val inspector = StreamInspector(recorder, parsers = FakeParsers)
        val stream = (
            "GET /a?x=1 HTTP/1.1\r\nHost: example.com\r\n\r\n" +
                "POST /b HTTP/1.1\r\nHost: example.com:8080\r\nContent-Length: 5\r\n\r\nhello" +
                "GET /c HTTP/1.1\r\nHost: example.com\r\n\r\n"
            ).toByteArray(Charsets.ISO_8859_1)
        feed(inspector, stream, chunk = 3)
        assertEquals(listOf("/a?x=1", "/b", "/c"), recorder.requests.map { it.first.target })
        assertNull(recorder.requests[0].second)
        assertEquals("hello", recorder.requests[1].second)
        assertFalse(inspector.isDone)
    }

    @Test
    fun `captures at most 16 KB of a large body and finds the next request`() {
        val recorder = Recorder()
        val inspector = StreamInspector(recorder, parsers = FakeParsers)
        val bodyLength = 100_000
        val head = "PUT /upload HTTP/1.1\r\nHost: h\r\nContent-Length: $bodyLength\r\n\r\n".toByteArray()
        val body = ByteArray(bodyLength) { 'z'.code.toByte() }
        val next = "GET /after HTTP/1.1\r\nHost: h\r\n\r\n".toByteArray()
        feed(inspector, head + body + next, chunk = 1_400)
        assertEquals(2, recorder.requests.size)
        assertEquals(StreamInspector.BODY_CAPTURE, recorder.requests[0].second?.length)
        assertEquals("/after", recorder.requests[1].first.target)
    }

    @Test
    fun `stops after a chunked body`() {
        val recorder = Recorder()
        val inspector = StreamInspector(recorder, parsers = FakeParsers)
        val stream = "POST /c HTTP/1.1\r\nHost: h\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n0\r\n\r\n".toByteArray()
        feed(inspector, stream, chunk = 10)
        assertEquals(1, recorder.requests.size)
        assertTrue(inspector.isDone)
    }

    @Test
    fun `follows at most 50 requests`() {
        val recorder = Recorder()
        val inspector = StreamInspector(recorder, parsers = FakeParsers)
        val one = "GET / HTTP/1.1\r\nHost: h\r\n\r\n".toByteArray()
        repeat(60) { inspector.onClientData(one, 0, one.size) }
        assertEquals(StreamInspector.MAX_REQUESTS, recorder.requests.size)
        assertTrue(inspector.isDone)
    }

    @Test
    fun `gives up when a request head exceeds the capture limit`() {
        val recorder = Recorder()
        val inspector = StreamInspector(recorder, parsers = FakeParsers)
        val huge = ("GET / HTTP/1.1\r\nX: " + "a".repeat(20_000)).toByteArray()
        feed(inspector, huge, chunk = 1_000)
        assertTrue(inspector.isDone)
        assertTrue(recorder.requests.isEmpty())
    }

    @Test
    fun `host names lose ports, brackets and case`() {
        assertEquals("example.com", hostWithoutPort("Example.COM:8080"))
        assertEquals("example.com", hostWithoutPort("example.com."))
        assertEquals("2001:db8::1", hostWithoutPort("[2001:db8::1]:443"))
        assertEquals("2001:db8::1", hostWithoutPort("2001:db8::1"))
        assertNull(hostWithoutPort(" "))
    }
}
