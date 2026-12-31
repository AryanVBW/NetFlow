package com.netflow.predict.engine.dpi

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Random

class QuicInitialInspectorTest {

    /** Expected ClientHello fields of the RFC 9001 / RFC 9369 sample (JA4 from an independent implementation). */
    private val rfcInfo = TlsClientHelloInfo(
        sni = "example.com",
        alpn = listOf("alpn"),
        tlsVersion = "1.3",
        hasEch = false,
        ja4 = "q13d0211an_62ed6f6ca7ad_4d634acda6c0",
    )

    // ── Key derivation (Appendix A.1 of each specification) ─────────────────

    @Test
    fun `derives RFC 9001 v1 client initial keys`() {
        val keys = keysFor(QuicVersion.V1)
        assertEquals("1f369613dd76d5467730efcbe3b1a22d", keys.key.toHexString())
        assertEquals("fa044b2f42a3fd3b46fb255c", keys.iv.toHexString())
        assertEquals("9f50449e04a0e810283a1e9933adedd2", keys.hp.toHexString())
    }

    @Test
    fun `derives RFC 9369 v2 client initial keys`() {
        val keys = keysFor(QuicVersion.V2)
        assertEquals("8b1a0bc121284290a29e0971b5cd045d", keys.key.toHexString())
        assertEquals("91f73e2351d8fa91660e909f", keys.iv.toHexString())
        assertEquals("45b95e15235d6f45a6b19cbcb0294ba9", keys.hp.toHexString())
    }

    @Test
    fun `derives draft-29 client initial keys`() {
        val keys = keysFor(QuicVersion.DRAFT_29)
        assertEquals("175257a31eb09dea9366d8bb79ad80ba", keys.key.toHexString())
        assertEquals("6b26114b9cba2b63a9e8dd4f", keys.iv.toHexString())
        assertEquals("9ddd12c994c0698b89374a9c077a3077", keys.hp.toHexString())
    }

    @Test
    fun `intermediate secrets match RFC 9001 appendix A1`() {
        val mac = QuicKeyDerivation.newMac()
        val dcid = QuicTestVectors.DCID
        val initial =
            QuicKeyDerivation.extract(mac = mac, salt = QuicVersion.V1.salt, ikm = dcid, offset = 0, length = dcid.size)
        assertEquals("7db5df06e7a69e432496adedb00851923595221596ae2ae9fb8115c1e9ed0a44", initial.toHexString())
        val client = QuicKeyDerivation.expandLabel(mac = mac, secret = initial, label = "client in", length = 32)
        assertEquals("c00cf151ca5be075ed0ebfb5c80323c42d6b7db67881289af4008f1f6c357aea", client.toHexString())
    }

    // ── Official sample client Initial packets ──────────────────────────────

    @Test
    fun `decrypts the RFC 9001 appendix A2 client initial`() {
        val result = QuicInitialInspector().feedUnguarded(QuicTestVectors.V1_PACKET)
        assertEquals(QuicParseResult.Parsed("v1", rfcInfo), result)
    }

    @Test
    fun `decrypts the RFC 9369 appendix A2 v2 client initial`() {
        val result = QuicInitialInspector().feedUnguarded(QuicTestVectors.V2_PACKET)
        assertEquals(QuicParseResult.Parsed("v2", rfcInfo), result)
    }

    @Test
    fun `decrypts the draft-29 appendix A2 client initial`() {
        val expected = TlsClientHelloInfo(
            sni = "server",
            alpn = emptyList(),
            tlsVersion = "1.3",
            hasEch = false,
            ja4 = "q13d030900_55b375c5d22e_59cd3dafc54d",
        )
        val result = QuicInitialInspector().feedUnguarded(QuicTestVectors.DRAFT29_PACKET)
        assertEquals(QuicParseResult.Parsed("draft-29", expected), result)
    }

    @Test
    fun `test packet builder reproduces the sample packets byte for byte`() {
        val samples = listOf(
            Triple(QuicVersion.V1, QuicTestVectors.V1_CRYPTO_FRAME, QuicTestVectors.V1_PACKET),
            Triple(QuicVersion.V2, QuicTestVectors.V1_CRYPTO_FRAME, QuicTestVectors.V2_PACKET),
            Triple(QuicVersion.DRAFT_29, QuicTestVectors.DRAFT29_CRYPTO_FRAME, QuicTestVectors.DRAFT29_PACKET),
        )
        samples.forEach { (version, frame, expected) ->
            val built = protectInitial(
                version = version,
                dcid = QuicTestVectors.DCID,
                payload = padded(frame, 1162),
                packetNumber = 2,
            )
            assertArrayEquals(version.label, expected, built)
        }
    }

    @Test
    fun `does not modify the caller's datagram`() {
        val packet = QuicTestVectors.V1_PACKET.copyOf()
        QuicInitialInspector().feed(packet)
        assertArrayEquals(QuicTestVectors.V1_PACKET, packet)
    }

    @Test
    fun `reads a packet at a non-zero offset`() {
        val buffer = ByteArray(37) + QuicTestVectors.V1_PACKET + ByteArray(5)
        val length = QuicTestVectors.V1_PACKET.size
        val result = QuicInitialInspector().inspect(datagram = buffer, offset = 37, length = length)
        assertEquals(QuicParseResult.Parsed("v1", rfcInfo), result)
    }

    // ── Reassembly across packets and datagrams ─────────────────────────────

    /** A post-quantum-sized ClientHello (≈ 1.5 KB key share) that cannot fit in one Initial packet. */
    private fun largeHello(): ByteArray = ClientHelloBuilder()
        .sni("www.google.com")
        .alpn("h3")
        .supportedVersions(0x0304)
        .signatureAlgorithms(0x0403, 0x0804)
        .extension(0x0033, ByteWriter().u16(1220).u16(0x11ec).u16(1216).bytes(ByteArray(1216) { 7 }).toByteArray())
        .build()

    @Test
    fun `reassembles a ClientHello split over two datagrams with out-of-order CRYPTO frames`() {
        val hello = largeHello()
        val dcid = hex("0011223344556677")
        val firstFrames = cryptoFrame(hello, 900 until 1100) + byteArrayOf(0x01) + cryptoFrame(hello, 0 until 300) +
            ByteArray(3) + cryptoFrame(hello, 1300 until hello.size)
        val first = protectInitial(
            version = QuicVersion.V1,
            dcid = dcid,
            payload = padded(firstFrames, 1162),
            packetNumber = 0,
        )
        val second = protectInitial(
            version = QuicVersion.V1,
            dcid = dcid,
            payload = padded(cryptoFrame(hello, 1100 until 1300) + cryptoFrame(hello, 300 until 900), 1162),
            packetNumber = 1,
            pnLength = 1,
        )
        val inspector = QuicInitialInspector()
        assertEquals(QuicParseResult.NeedMoreData, inspector.feed(first))
        val result = inspector.feed(second)
        val info = (result as QuicParseResult.Parsed).info
        assertEquals("v1", result.version)
        assertEquals("www.google.com", info.sni)
        assertEquals(listOf("h3"), info.alpn)
        val direct = TlsClientHelloParser.parseHandshake(data = hello, offset = 0, length = hello.size, quic = true)
        assertEquals((direct as TlsParseResult.Parsed).info, info)
    }

    @Test
    fun `reassembles two coalesced Initial packets in one datagram`() {
        val hello = largeHello()
        val dcid = hex("a1a2a3a4a5a6a7a8")
        val p1 = protectInitial(
            version = QuicVersion.V2,
            dcid = dcid,
            payload = cryptoFrame(hello, 700 until hello.size),
            packetNumber = 5,
        )
        val p2 = protectInitial(
            version = QuicVersion.V2,
            dcid = dcid,
            payload = padded(cryptoFrame(hello, 0 until 700), 200),
            packetNumber = 6,
            pnLength = 2,
        )
        val result = QuicInitialInspector().feed(p1 + p2)
        assertEquals("www.google.com", (result as QuicParseResult.Parsed).info.sni)
        assertEquals("v2", result.version)
    }

    @Test
    fun `skips coalesced 0-RTT and Handshake packets and trailing short header data`() {
        val handshake = ByteWriter().u8(0xe0).u32(1).u8(8).bytes(ByteArray(8)).u8(0).varint(30).bytes(ByteArray(30))
        val zeroRtt = ByteWriter().u8(0xd0).u32(1).u8(8).bytes(ByteArray(8)).u8(0).varint(25).bytes(ByteArray(25))
        val shortHeader = byteArrayOf(0x40) + ByteArray(40) { 3 }
        val datagram = handshake.toByteArray() + QuicTestVectors.V1_PACKET + zeroRtt.toByteArray() + shortHeader
        assertEquals(QuicParseResult.Parsed("v1", rfcInfo), QuicInitialInspector().feed(datagram))
    }

    @Test
    fun `keeps the original keys when the client switches to the server's connection ID`() {
        val hello = largeHello()
        val originalDcid = hex("0102030405060708")
        val first = protectInitial(
            version = QuicVersion.V1,
            dcid = originalDcid,
            payload = padded(cryptoFrame(hello, 0 until 1000), 1162),
            packetNumber = 0,
        )
        val second = protectInitial(
            version = QuicVersion.V1,
            dcid = hex("f0f1f2f3"),
            payload = padded(cryptoFrame(hello, 1000 until hello.size), 1162),
            packetNumber = 1,
            keyDcid = originalDcid,
        )
        val inspector = QuicInitialInspector()
        assertEquals(QuicParseResult.NeedMoreData, inspector.feed(first))
        assertTrue(inspector.feed(second) is QuicParseResult.Parsed)
    }

    @Test
    fun `derives new keys after a Retry changes the connection ID`() {
        val hello = largeHello()
        val first = protectInitial(
            version = QuicVersion.V1,
            dcid = hex("0102030405060708"),
            payload = padded(cryptoFrame(hello, 0 until 600), 1162),
            packetNumber = 0,
        )
        val second = protectInitial(
            version = QuicVersion.V1,
            dcid = hex("99887766554433221100"),
            payload = padded(cryptoFrame(hello, 0 until hello.size), 1700),
            packetNumber = 1,
            token = ByteArray(40) { 9 },
        )
        val inspector = QuicInitialInspector()
        assertEquals(QuicParseResult.NeedMoreData, inspector.feed(first))
        assertTrue(inspector.feed(second) is QuicParseResult.Parsed)
    }

    @Test
    fun `waits for a real Initial after a reserved-version probe`() {
        val probe = ByteWriter().u8(0xc0).u32(0x1a2a3a4aL).u8(8).bytes(ByteArray(8)).u8(0).bytes(ByteArray(1180))
        val inspector = QuicInitialInspector()
        assertEquals(QuicParseResult.NeedMoreData, inspector.feed(probe.toByteArray()))
        assertEquals(QuicParseResult.Parsed("v1", rfcInfo), inspector.feed(QuicTestVectors.V1_PACKET))
    }

    @Test
    fun `latches the final result`() {
        val inspector = QuicInitialInspector()
        val parsed = inspector.feed(QuicTestVectors.V1_PACKET)
        assertEquals(parsed, inspector.feed(ByteArray(10)))
        val rejected = QuicInitialInspector()
        assertEquals(QuicParseResult.NotQuic, rejected.feed(ByteArray(10)))
        assertEquals(QuicParseResult.NotQuic, rejected.feed(QuicTestVectors.V1_PACKET))
    }

    // ── Rejection and limits ────────────────────────────────────────────────

    @Test
    fun `rejects datagrams that are not decryptable QUIC Initials`() {
        val tampered = QuicTestVectors.V1_PACKET.copyOf().also { it[600] = (it[600].toInt() xor 1).toByte() }
        val wrongVersion = QuicTestVectors.V1_PACKET.copyOf().also { it[4] = 2 }
        val gquic = ByteWriter().u8(0xc3).bytes("Q050".toByteArray()).u8(8).bytes(ByteArray(8)).bytes(ByteArray(1100))
        val shortHeader = byteArrayOf(0x43) + ByteArray(1199)
        val dns = hex("12340100000100000000000003777777076578616d706c6503636f6d0000010001")
        val inputs = listOf(
            tampered, wrongVersion, gquic.toByteArray(), shortHeader, dns, ByteArray(0), byteArrayOf(-64),
        )
        inputs.forEach { assertEquals(it.size.toString(), QuicParseResult.NotQuic, QuicInitialInspector().feed(it)) }
    }

    @Test
    fun `gives up after the datagram limit without a complete ClientHello`() {
        val hello = largeHello()
        val dcid = hex("0807060504030201")
        val inspector = QuicInitialInspector()
        for (i in 0 until QuicInitialInspector.MAX_DATAGRAMS) {
            val frames = if (i == 0) cryptoFrame(hello, 0 until 100) else byteArrayOf(0x01)
            val packet = protectInitial(
                version = QuicVersion.V1,
                dcid = dcid,
                payload = padded(frames, 1162),
                packetNumber = i.toLong(),
            )
            val last = i == QuicInitialInspector.MAX_DATAGRAMS - 1
            val expected = if (last) QuicParseResult.NotQuic else QuicParseResult.NeedMoreData
            assertEquals("datagram $i", expected, inspector.feed(packet))
        }
    }

    @Test
    fun `gives up once 64 KB of datagrams carried no complete ClientHello`() {
        val hello = largeHello()
        val dcid = hex("0807060504030202")
        val inspector = QuicInitialInspector()
        var fed = 0
        var i = 0
        while (fed <= QuicInitialInspector.MAX_BYTES) {
            val frames = if (i == 0) cryptoFrame(hello, 0 until 100) else byteArrayOf(0x01)
            val packet = protectInitial(
                version = QuicVersion.V1,
                dcid = dcid,
                payload = padded(frames, 12_000),
                packetNumber = i.toLong(),
            )
            fed += packet.size
            val expected = if (fed > QuicInitialInspector.MAX_BYTES) QuicParseResult.NotQuic else QuicParseResult.NeedMoreData
            assertEquals("after $fed bytes", expected, inspector.feed(packet))
            i++
        }
        assertTrue(i < QuicInitialInspector.MAX_DATAGRAMS)
    }

    @Test
    fun `rejects CRYPTO data that is not a ClientHello or exceeds the cap`() {
        val dcid = hex("1111111111111111")
        val serverHello = hex("020000280303") + ByteArray(40)
        val frames = listOf(
            cryptoFrame(serverHello, serverHello.indices), // not a ClientHello
            ByteWriter().u8(0x06).varint(40_000).varint(10).bytes(ByteArray(10)).toByteArray(), // beyond the cap
            cryptoFrame(hex("01010000"), 0 until 4), // announces a 64 KB ClientHello
        )
        frames.forEach { frame ->
            val packet = protectInitial(
                version = QuicVersion.V1,
                dcid = dcid,
                payload = padded(frame, 1162),
                packetNumber = 0,
            )
            assertEquals(QuicParseResult.NotQuic, QuicInitialInspector().feed(packet))
        }
    }

    @Test
    fun `out of range arguments are rejected`() {
        val data = ByteArray(10)
        assertEquals(QuicParseResult.NotQuic, QuicInitialInspector().inspect(datagram = data, offset = 5, length = 6))
        assertEquals(QuicParseResult.NotQuic, QuicInitialInspector().inspect(datagram = data, offset = -1, length = 2))
    }

    // ── Robustness ──────────────────────────────────────────────────────────

    @Test
    fun `truncated sample packets never throw`() {
        listOf(QuicTestVectors.V1_PACKET, QuicTestVectors.V2_PACKET, QuicTestVectors.DRAFT29_PACKET).forEach { packet ->
            for (n in 0 until packet.size) {
                val result = guarded(packet) { QuicInitialInspector().feedUnguarded(packet, n) }
                assertEquals("length $n", QuicParseResult.NotQuic, result)
            }
        }
    }

    @Test
    fun `random and mutated datagrams never throw`() {
        val random = Random(3)
        val inspector = QuicInitialInspector()
        repeat(3_000) {
            val data = if (random.nextBoolean()) {
                ByteArray(random.nextInt(1500)).also { random.nextBytes(it) }
            } else {
                QuicTestVectors.V1_PACKET.copyOf().also { packet ->
                    repeat(1 + random.nextInt(3)) { packet[random.nextInt(60)] = random.nextInt(256).toByte() }
                }
            }
            if (data.size > 5 && random.nextBoolean()) {
                data[0] = (data[0].toInt() or 0xc0).toByte()
                byteArrayOf(0, 0, 0, 1).copyInto(data, destinationOffset = 1)
            }
            guarded(data) { QuicInitialInspector().feedUnguarded(data) }
            guarded(data) { inspector.feedUnguarded(data) }
        }
    }

    @Test
    fun `random frames inside authentic packets never throw`() {
        val random = Random(5)
        val dcid = hex("5555555555555555")
        repeat(400) { i ->
            val frames = ByteArray(1162).also { random.nextBytes(it) }
            val packet = protectInitial(
                version = QuicVersion.V1,
                dcid = dcid,
                payload = frames,
                packetNumber = i.toLong(),
            )
            guarded(packet) { QuicInitialInspector().feedUnguarded(packet) }
        }
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    private fun keysFor(version: QuicVersion): QuicInitialKeys =
        QuicKeyDerivation.clientInitialKeys(
            mac = QuicKeyDerivation.newMac(),
            version = version,
            dcid = QuicTestVectors.DCID,
            dcidOffset = 0,
            dcidLength = QuicTestVectors.DCID.size,
        )

    private fun guarded(data: ByteArray, block: () -> QuicParseResult): QuicParseResult =
        try {
            block()
        } catch (e: RuntimeException) {
            fail("threw $e for ${data.toHexString()}")
            throw e
        }
}
