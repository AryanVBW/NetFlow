package com.netflow.predict.engine.dpi

import java.io.ByteArrayOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// ═════════════════════════════════════════════════════════════════════════════
//  Test-only builders for TLS ClientHellos, TLS records and protected QUIC
//  Initial packets. The QUIC builder is itself verified against the RFC 9001,
//  RFC 9369 and draft-29 sample packets (see QuicInitialInspectorTest).
// ═════════════════════════════════════════════════════════════════════════════

internal fun hex(text: String): ByteArray = hexToBytes(text.filter { !it.isWhitespace() })

internal fun ByteArray.toHexString(): String = toHex(0, size)

internal class ByteWriter {
    private val out = ByteArrayOutputStream()

    val size: Int get() = out.size()

    fun u8(value: Int) = apply { out.write(value and 0xff) }

    fun u16(value: Int) = apply {
        u8(value ushr 8)
        u8(value)
    }

    fun u24(value: Int) = apply {
        u8(value ushr 16)
        u16(value)
    }

    fun u32(value: Long) = apply {
        u16((value ushr 16).toInt())
        u16(value.toInt())
    }

    fun bytes(value: ByteArray) = apply { out.write(value) }

    /** QUIC variable-length integer using the shortest encoding. */
    fun varint(value: Long) = apply {
        when {
            value < 0x40 -> u8(value.toInt())
            value < 0x4000 -> u16(0x4000 or value.toInt())
            value < 0x40000000 -> u32(0x80000000L or value)
            else -> {
                u32(0xc0000000L or (value ushr 32))
                u32(value and 0xffffffffL)
            }
        }
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

/** Builds a ClientHello handshake message (4-byte header included). */
internal class ClientHelloBuilder {
    var legacyVersion = 0x0303
    var sessionId = ByteArray(32) { (0xe0 + it).toByte() }
    var ciphers = intArrayOf(0x1301, 0x1302, 0x1303)
    var compression = byteArrayOf(0)
    var includeExtensionsBlock = true
    private val extensions = ArrayList<Pair<Int, ByteArray>>()

    fun extension(type: Int, body: ByteArray = ByteArray(0)) = apply { extensions.add(type to body) }

    fun sni(host: String) = apply {
        val name = host.toByteArray(Charsets.ISO_8859_1)
        extension(0x0000, ByteWriter().u16(name.size + 3).u8(0).u16(name.size).bytes(name).toByteArray())
    }

    fun alpn(vararg protocols: ByteArray) = apply {
        val list = ByteWriter()
        protocols.forEach { list.u8(it.size).bytes(it) }
        val body = list.toByteArray()
        extension(0x0010, ByteWriter().u16(body.size).bytes(body).toByteArray())
    }

    fun alpn(vararg protocols: String) = alpn(*protocols.map { it.toByteArray(Charsets.ISO_8859_1) }.toTypedArray())

    fun supportedVersions(vararg versions: Int) = apply {
        val w = ByteWriter().u8(versions.size * 2)
        versions.forEach { w.u16(it) }
        extension(0x002b, w.toByteArray())
    }

    fun signatureAlgorithms(vararg algorithms: Int) = apply {
        val w = ByteWriter().u16(algorithms.size * 2)
        algorithms.forEach { w.u16(it) }
        extension(0x000d, w.toByteArray())
    }

    fun build(): ByteArray {
        val body = ByteWriter()
            .u16(legacyVersion)
            .bytes(ByteArray(32) { it.toByte() })
            .u8(sessionId.size).bytes(sessionId)
            .u16(ciphers.size * 2)
        ciphers.forEach { body.u16(it) }
        body.u8(compression.size).bytes(compression)
        if (includeExtensionsBlock) {
            val ext = ByteWriter()
            extensions.forEach { (type, data) -> ext.u16(type).u16(data.size).bytes(data) }
            val block = ext.toByteArray()
            body.u16(block.size).bytes(block)
        }
        val bodyBytes = body.toByteArray()
        return ByteWriter().u8(1).u24(bodyBytes.size).bytes(bodyBytes).toByteArray()
    }
}

/** Wraps [handshake] into TLS records whose fragment sizes follow [fragmentSizes] (the last size repeats). */
internal fun tlsRecords(
    handshake: ByteArray,
    fragmentSizes: IntArray = IntArray(0),
    recordVersion: Int = 0x0301,
): ByteArray {
    val out = ByteWriter()
    var offset = 0
    var index = 0
    while (offset < handshake.size) {
        val size = if (fragmentSizes.isEmpty()) handshake.size else fragmentSizes[minOf(index, fragmentSizes.size - 1)]
        val n = minOf(size, handshake.size - offset)
        out.u8(0x16).u16(recordVersion).u16(n).bytes(handshake.copyOfRange(offset, offset + n))
        offset += n
        index++
    }
    return out.toByteArray()
}

/** CRYPTO frame carrying `data[range]` at stream offset `range.first`. */
internal fun cryptoFrame(data: ByteArray, range: IntRange): ByteArray =
    ByteWriter()
        .u8(0x06)
        .varint(range.first.toLong())
        .varint((range.last + 1 - range.first).toLong())
        .bytes(data.copyOfRange(range.first, range.last + 1))
        .toByteArray()

/** Feeds a whole datagram through the public, guarded entry point. */
internal fun QuicInitialInspector.feed(datagram: ByteArray): QuicParseResult =
    inspect(datagram = datagram, offset = 0, length = datagram.size)

/** Feeds the first [length] bytes through the unguarded entry point so exceptions surface in tests. */
internal fun QuicInitialInspector.feedUnguarded(datagram: ByteArray, length: Int = datagram.size): QuicParseResult =
    inspectDatagram(datagram = datagram, offset = 0, length = length)

/** Builds a protected client Initial packet exactly as RFC 9001 §5 / Appendix A describe. */
internal fun protectInitial(
    version: QuicVersion,
    dcid: ByteArray,
    payload: ByteArray,
    packetNumber: Long,
    pnLength: Int = 4,
    scid: ByteArray = ByteArray(0),
    token: ByteArray = ByteArray(0),
    keyDcid: ByteArray = dcid,
): ByteArray {
    val keys = QuicKeyDerivation.clientInitialKeys(
        mac = QuicKeyDerivation.newMac(),
        version = version,
        dcid = keyDcid,
        dcidOffset = 0,
        dcidLength = keyDcid.size,
    )
    val first = 0xc0 or (version.initialType shl 4) or (pnLength - 1)
    val length = pnLength + payload.size + 16
    val header = ByteWriter()
        .u8(first)
        .u32(version.wireValue)
        .u8(dcid.size).bytes(dcid)
        .u8(scid.size).bytes(scid)
        .varint(token.size.toLong()).bytes(token)
        .u16(0x4000 or length)
    for (i in pnLength - 1 downTo 0) header.u8((packetNumber ushr (8 * i)).toInt())
    val headerBytes = header.toByteArray()

    val nonce = keys.iv.copyOf()
    for (i in 0 until 8) nonce[11 - i] = (nonce[11 - i].toInt() xor (packetNumber ushr (8 * i)).toInt()).toByte()
    val gcm = Cipher.getInstance("AES/GCM/NoPadding")
    gcm.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keys.key, "AES"), GCMParameterSpec(128, nonce))
    gcm.updateAAD(headerBytes)
    val ciphertext = gcm.doFinal(payload)

    val packet = headerBytes + ciphertext
    val pnOffset = headerBytes.size - pnLength
    val ecb = Cipher.getInstance("AES/ECB/NoPadding")
    ecb.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keys.hp, "AES"))
    val mask = ecb.doFinal(packet, pnOffset + 4, 16)
    packet[0] = (packet[0].toInt() xor (mask[0].toInt() and 0x0f)).toByte()
    for (i in 0 until pnLength) packet[pnOffset + i] = (packet[pnOffset + i].toInt() xor mask[1 + i].toInt()).toByte()
    return packet
}

/** Pads [frames] with PADDING frames up to [size] bytes. */
internal fun padded(frames: ByteArray, size: Int): ByteArray = frames + ByteArray(maxOf(0, size - frames.size))
