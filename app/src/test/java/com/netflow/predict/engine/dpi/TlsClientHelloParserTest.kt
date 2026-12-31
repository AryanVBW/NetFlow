package com.netflow.predict.engine.dpi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Random

class TlsClientHelloParserTest {

    /** ClientHello matching the example in the FoxIO JA4 specification (technical_details/JA4.md). */
    private fun ja4SpecHello(): ClientHelloBuilder = ClientHelloBuilder().apply {
        ciphers = intArrayOf(
            0x2a2a, // GREASE: ignored
            0x1301, 0x1302, 0x1303, 0xc02b, 0xc02f, 0xc02c, 0xc030,
            0xcca9, 0xcca8, 0xc013, 0xc014, 0x009c, 0x009d, 0x002f, 0x0035,
        )
        extension(0x3a3a) // GREASE: ignored
        extension(0x001b, hex("020002"))
        sni("www.example.com")
        extension(0x0033, hex("0026" + "0024" + "001d" + "0020" + "11".repeat(32)))
        alpn("h2", "http/1.1")
        extension(0x4469, hex("0003026832"))
        extension(0x0017)
        extension(0x002d, hex("0101"))
        signatureAlgorithms(0x0403, 0x0804, 0x0401, 0x0503, 0x0805, 0x0501, 0x0806, 0x0601)
        extension(0x0005, hex("0100000000"))
        extension(0x0023)
        extension(0x0012)
        supportedVersions(0x5a5a, 0x0304, 0x0303)
        extension(0xff01, hex("00"))
        extension(0x000b, hex("0100"))
        extension(0x000a, hex("0008" + "6a6a001d00170018"))
        extension(0x0015, ByteArray(20))
        extension(0x4a4a, hex("00")) // GREASE: ignored
    }

    // ── JA4 ─────────────────────────────────────────────────────────────────

    @Test
    fun `computes the JA4 example from the FoxIO specification`() {
        val info = parsedInfo(tlsRecords(ja4SpecHello().build()))
        assertEquals("t13d1516h2_8daaf6152771_e5627efa2ab1", info.ja4)
        assertEquals("www.example.com", info.sni)
        assertEquals(listOf("h2", "http/1.1"), info.alpn)
        assertEquals("1.3", info.tlsVersion)
        assertFalse(info.hasEch)
    }

    @Test
    fun `computes JA4 of the RFC 9001 sample ClientHello`() {
        // CRYPTO frame header is 4 bytes (type, offset 0, 2-byte length); expected values were
        // computed with an independent Python implementation of the JA4 specification.
        val hello = QuicTestVectors.V1_CRYPTO_FRAME.copyOfRange(4, QuicTestVectors.V1_CRYPTO_FRAME.size)
        val tcp = parsedInfo(tlsRecords(hello))
        assertEquals("t13d0211an_62ed6f6ca7ad_4d634acda6c0", tcp.ja4)
        val quic = handshake(hello, quic = true)
        assertEquals("q13d0211an_62ed6f6ca7ad_4d634acda6c0", (quic as TlsParseResult.Parsed).info.ja4)
    }

    @Test
    fun `JA4 without SNI uses i and without ALPN uses 00`() {
        val info = parsedInfo(
            tlsRecords(ClientHelloBuilder().supportedVersions(0x0304).signatureAlgorithms(0x0403).build()),
        )
        assertNull(info.sni)
        assertTrue(info.ja4.orEmpty(), info.ja4.orEmpty().startsWith("t13i030200_"))
    }

    @Test
    fun `JA4 ALPN falls back to hex when first or last byte is not alphanumeric`() {
        val cases = mapOf(
            byteArrayOf(0xab.toByte()) to "ab",
            byteArrayOf(0x20) to "20",
            byteArrayOf(0xab.toByte(), 0xcd.toByte()) to "ad",
            byteArrayOf(0x20, 0x61) to "21",
            byteArrayOf(0x30, 0xab.toByte()) to "3b",
            byteArrayOf(0x61, 0x20) to "60",
            byteArrayOf(0x30, 0x31, 0xab.toByte(), 0xcd.toByte()) to "3d",
            byteArrayOf(0x30, 0xab.toByte(), 0xcd.toByte(), 0x31) to "01",
            "h".toByteArray() to "hh",
        )
        cases.forEach { (alpn, expected) ->
            val info = parsedInfo(tlsRecords(ClientHelloBuilder().alpn(alpn).build()))
            assertEquals(expected, info.ja4.orEmpty().substring(8, 10))
        }
    }

    @Test
    fun `JA4 uses legacy version without supported_versions and zero hash without extensions`() {
        val hello = ClientHelloBuilder().apply {
            legacyVersion = 0x0301
            ciphers = intArrayOf(0x002f)
            includeExtensionsBlock = false
        }.build()
        val info = parsedInfo(tlsRecords(hello))
        assertEquals("1.0", info.tlsVersion)
        assertEquals("t10i010000_", info.ja4.orEmpty().substring(0, 11))
        assertTrue(info.ja4.orEmpty().endsWith("_000000000000"))
    }

    // ── Field extraction ────────────────────────────────────────────────────

    @Test
    fun `normalises SNI to lower case without trailing dot`() {
        val info = parsedInfo(tlsRecords(ClientHelloBuilder().sni("Mail.Example.ORG.").build()))
        assertEquals("mail.example.org", info.sni)
    }

    @Test
    fun `rejects SNI values that are not host names`() {
        listOf("exa mple.com", "a..b", ".lead", "bad\u0000name", "", "x".repeat(254)).forEach { name ->
            val info = parsedInfo(tlsRecords(ClientHelloBuilder().sni(name).build()))
            assertNull(name, info.sni)
            assertEquals('d', info.ja4.orEmpty()[3]) // the extension is still present
        }
    }

    @Test
    fun `reports ECH and highest offered version ignoring GREASE`() {
        val info = parsedInfo(
            tlsRecords(
                ClientHelloBuilder()
                    .sni("public.example")
                    .supportedVersions(0x7a7a, 0x0303, 0x0304)
                    .extension(0xfe0d, hex("0000010001aa00200000"))
                    .build(),
            ),
        )
        assertTrue(info.hasEch)
        assertEquals("1.3", info.tlsVersion)
    }

    @Test
    fun `maps legacy versions`() {
        mapOf(0x0303 to "1.2", 0x0302 to "1.1", 0x0301 to "1.0", 0x0300 to "SSL 3.0").forEach { (version, label) ->
            val hello = ClientHelloBuilder().apply { legacyVersion = version }.build()
            assertEquals(label, parsedInfo(tlsRecords(hello, recordVersion = 0x0300)).tlsVersion)
        }
    }

    @Test
    fun `GREASE-only supported_versions falls back to legacy version`() {
        val info = parsedInfo(tlsRecords(ClientHelloBuilder().supportedVersions(0x1a1a).build()))
        assertEquals("1.2", info.tlsVersion)
        assertEquals("t12", info.ja4.orEmpty().substring(0, 3))
    }

    @Test
    fun `non-printable ALPN names are shown as hex`() {
        val hello = ClientHelloBuilder().alpn(byteArrayOf(0x01, 0x02), "h3".toByteArray()).build()
        val info = parsedInfo(tlsRecords(hello))
        assertEquals(listOf("0x0102", "h3"), info.alpn)
    }

    // ── Reassembly ──────────────────────────────────────────────────────────

    @Test
    fun `reassembles a ClientHello split across records`() {
        val hello = ja4SpecHello().build()
        listOf(intArrayOf(1), intArrayOf(3, 100), intArrayOf(200, 7), intArrayOf(4, 1)).forEach { sizes ->
            assertEquals("t13d1516h2_8daaf6152771_e5627efa2ab1", parsedInfo(tlsRecords(hello, sizes)).ja4)
        }
    }

    @Test
    fun `every strict prefix needs more data and the full stream parses`() {
        val hello = ja4SpecHello().build()
        listOf(tlsRecords(hello), tlsRecords(hello, intArrayOf(50, 3))).forEach { stream ->
            for (n in 0 until stream.size) {
                assertEquals("prefix $n", TlsParseResult.NeedMoreData, parsePrefix(stream, n))
            }
            assertTrue(parseAll(stream) is TlsParseResult.Parsed)
        }
    }

    @Test
    fun `parses at an offset and ignores bytes after the ClientHello`() {
        val stream = ByteArray(9) + tlsRecords(ja4SpecHello().build()) + hex("140303000101")
        val result = TlsClientHelloParser.parse(data = stream, offset = 9, length = stream.size - 9)
        assertEquals("www.example.com", (result as TlsParseResult.Parsed).info.sni)
    }

    @Test
    fun `bare handshake parsing needs the whole message`() {
        val hello = ja4SpecHello().build()
        for (n in 0 until hello.size) {
            assertEquals(TlsParseResult.NeedMoreData, handshake(hello.copyOf(n), quic = true))
        }
        val result = TlsClientHelloParser.parseHandshake(data = hello, offset = 0, length = hello.size, quic = true)
        val info = (result as TlsParseResult.Parsed).info
        assertEquals("q13d1516h2_8daaf6152771_e5627efa2ab1", info.ja4)
    }

    // ── Rejection ───────────────────────────────────────────────────────────

    @Test
    fun `rejects non-TLS streams quickly`() {
        val streams = listOf(
            "GET / HTTP/1.1\r\nHost: a\r\n\r\n".toByteArray(),
            "SSH-2.0-OpenSSH_9.6\r\n".toByteArray(),
            hex("17030300100000"), // application data record
            hex("1604"), // bad major version byte
            hex("160305"), // version 3.5
            hex("1603010000"), // zero-length record
            hex("1603014801"), // record longer than 2^14 + 2048
            hex("16030100040200000000"), // ServerHello, not ClientHello
            hex("1603010004017fffff"), // ClientHello longer than the 32 KB cap
            hex("16030100080100000401020304"), // body shorter than any valid ClientHello
            hex("8001030100"), // SSLv2-compatible hello
        )
        streams.forEach { assertEquals(it.toHexString(), TlsParseResult.NotTls, parseAll(it)) }
    }

    @Test
    fun `rejects a non-handshake record in the middle of the ClientHello`() {
        val records = tlsRecords(ja4SpecHello().build(), intArrayOf(100))
        val broken = records.copyOf()
        broken[105] = 0x17 // second record's content type
        assertEquals(TlsParseResult.NotTls, parseAll(broken))
    }

    @Test
    fun `rejects structurally invalid ClientHellos`() {
        val good = ClientHelloBuilder().sni("a.example").build()
        val oddCiphers = good.copyOf().also { it[4 + 2 + 32 + 1 + 32 + 1] = 0x05 } // cipher length 5
        val badExtensionLength = ClientHelloBuilder().extension(0x0000, hex("00")).build().also {
            it[it.size - 2] = 0x7f // extension length beyond the message
        }
        listOf(oddCiphers, badExtensionLength).forEach {
            assertEquals(TlsParseResult.NotTls, handshake(it, quic = false))
        }
    }

    @Test
    fun `out of range arguments are rejected`() {
        val data = ByteArray(10)
        assertEquals(TlsParseResult.NotTls, TlsClientHelloParser.parse(data = data, offset = -1, length = 5))
        assertEquals(TlsParseResult.NotTls, TlsClientHelloParser.parse(data = data, offset = 8, length = 5))
        val tooLong = TlsClientHelloParser.parseHandshake(data = data, offset = 0, length = 11, quic = true)
        assertEquals(TlsParseResult.NotTls, tooLong)
    }

    // ── Robustness ──────────────────────────────────────────────────────────

    @Test
    fun `random bytes never throw`() {
        val random = Random(7)
        repeat(20_000) {
            val data = ByteArray(random.nextInt(600))
            random.nextBytes(data)
            if (data.isNotEmpty() && random.nextBoolean()) data[0] = 0x16
            if (data.size > 2 && random.nextBoolean()) {
                data[1] = 0x03
                data[2] = 0x01
            }
            runGuarded(data) { parseAll(data) }
            runGuarded(data) { handshake(data, quic = random.nextBoolean()) }
        }
    }

    @Test
    fun `mutated and truncated ClientHellos never throw`() {
        val random = Random(11)
        val base = tlsRecords(ja4SpecHello().build(), intArrayOf(120))
        repeat(20_000) {
            val data = base.copyOf(1 + random.nextInt(base.size))
            repeat(1 + random.nextInt(4)) { data[random.nextInt(data.size)] = random.nextInt(256).toByte() }
            runGuarded(data) { parseAll(data) }
            runGuarded(data) { handshake(data.copyOfRange(minOf(5, data.size), data.size), quic = false) }
        }
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    private fun parsedInfo(stream: ByteArray): TlsClientHelloInfo =
        when (val result = parseAll(stream)) {
            is TlsParseResult.Parsed -> result.info
            else -> throw AssertionError("expected Parsed but was $result")
        }

    private fun parseAll(stream: ByteArray) =
        TlsClientHelloParser.parseRecords(data = stream, offset = 0, length = stream.size)

    private fun parsePrefix(stream: ByteArray, n: Int) =
        TlsClientHelloParser.parseRecords(data = stream, offset = 0, length = n)

    private fun handshake(message: ByteArray, quic: Boolean) =
        TlsClientHelloParser.parseHandshakeMessage(data = message, offset = 0, length = message.size, quic = quic)

    private fun runGuarded(data: ByteArray, block: () -> TlsParseResult) {
        try {
            block()
        } catch (e: RuntimeException) {
            fail("threw $e for ${data.toHexString()}")
        }
    }
}
