package com.netflow.predict.engine.dpi

import java.security.GeneralSecurityException
import java.util.BitSet
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec

/**
 * Decrypts QUIC Initial packets (RFC 9001 §5) to read the TLS ClientHello they carry.
 * Stateful: create one per UDP flow and feed client→server datagrams until it returns
 * [QuicParseResult.Parsed] or [QuicParseResult.NotQuic]. Not thread-safe.
 *
 * Supports QUIC v1 (RFC 9000), v2 (RFC 9369) and draft-29. Handles coalesced packets, CRYPTO
 * frames split and reordered across packets and datagrams (Chrome's "chaos protection",
 * post-quantum ClientHellos spanning several packets) and Retry-induced connection ID changes.
 *
 * Never throws and never modifies [inspect]'s input. Gives up with [QuicParseResult.NotQuic]
 * after [MAX_DATAGRAMS] datagrams or [MAX_BYTES] bytes without a complete ClientHello. Once a
 * final result is returned, every later call returns the same result.
 */
class QuicInitialInspector {

    private var finalResult: QuicParseResult? = null
    private var datagrams = 0
    private var bytesSeen = 0L

    // ── Keys ──
    private var mac: Mac? = null
    private var headerCipher: Cipher? = null
    private var aead: Cipher? = null
    private var keys: QuicInitialKeys? = null
    private var keysVersion: QuicVersion? = null
    private var keysDcid: ByteArray? = null
    private var headerCipherKeys: QuicInitialKeys? = null

    // ── Packet state ──
    private var version: QuicVersion? = null
    private var largestPacketNumber = -1L
    private val packet = PacketView()
    private val mask = ByteArray(SAMPLE_LENGTH)
    private val nonce = ByteArray(NONCE_LENGTH)
    private var header = ByteArray(INITIAL_HEADER_CAPACITY)
    private var plaintext = ByteArray(INITIAL_PLAINTEXT_CAPACITY)
    private val headerReader = Reader()
    private val frameReader = Reader()

    // ── CRYPTO stream reassembly ──
    private var crypto = ByteArray(INITIAL_CRYPTO_CAPACITY)
    private val received = BitSet()
    private var helloLength = -1
    private var failed = false

    /**
     * Inspects one client→server UDP payload.
     *
     * @return [QuicParseResult.Parsed] once the ClientHello is complete,
     *   [QuicParseResult.NeedMoreData] while it is still being reassembled, or
     *   [QuicParseResult.NotQuic] if the flow is not decryptable QUIC.
     */
    fun inspect(datagram: ByteArray, offset: Int, length: Int): QuicParseResult {
        finalResult?.let { return it }
        val result = try {
            inspectDatagram(datagram = datagram, offset = offset, length = length)
        } catch (_: RuntimeException) {
            QuicParseResult.NotQuic
        }
        if (result != QuicParseResult.NeedMoreData) finalResult = result
        return result
    }

    // ── Datagram ────────────────────────────────────────────────────────────

    /** [inspect] without the exception guard or result latch; unit tests call this directly. */
    internal fun inspectDatagram(datagram: ByteArray, offset: Int, length: Int): QuicParseResult {
        if (!datagram.hasRange(offset, length)) return QuicParseResult.NotQuic
        datagrams++
        bytesSeen += length
        if (!ensureCrypto()) return QuicParseResult.NotQuic

        val end = offset + length
        var pos = offset
        var reservedVersionOnly = false
        while (end - pos >= MIN_LONG_HEADER && !failed) {
            val first = datagram.u8(pos)
            if (first and HEADER_FORM_LONG == 0) break // short header: occupies the rest of the datagram
            val wireVersion = datagram.u32(pos + 1)
            val packetVersion = QuicVersion.fromWire(wireVersion)
            if (packetVersion == null) {
                reservedVersionOnly = pos == offset && QuicVersion.isReserved(wireVersion)
                break
            }
            if (!packet.parse(datagram = datagram, at = pos, limit = end, packetVersion = packetVersion)) break
            if (packet.isInitial) decryptInitial()
            pos = packet.end
        }

        val hello = completedHello()
        return when {
            failed -> QuicParseResult.NotQuic
            hello != null -> hello
            version == null && !reservedVersionOnly -> QuicParseResult.NotQuic
            datagrams >= MAX_DATAGRAMS || bytesSeen > MAX_BYTES -> QuicParseResult.NotQuic
            else -> QuicParseResult.NeedMoreData
        }
    }

    // ── Packet protection ───────────────────────────────────────────────────

    /** Removes header protection and AEAD-decrypts the Initial in [packet], then reads its frames. */
    private fun decryptInitial() {
        if (packet.end - packet.pnOffset < MAX_PN_LENGTH + SAMPLE_LENGTH) return
        var length = -1
        val cached = keys
        if (cached != null && keysVersion == packet.version) length = decryptWith(cached)
        if (length < 0 && !isCachedDcid()) {
            // First Initial of the flow, or the client restarted with a new DCID after a Retry.
            val derived = deriveKeys() ?: return
            length = decryptWith(derived)
            if (length >= 0) {
                keys = derived
                keysVersion = packet.version
                keysDcid = packet.data.copyOfRange(packet.dcidOffset, packet.dcidOffset + packet.dcidLength)
            }
        }
        if (length < 0) return
        if (version == null) version = packet.version
        readFrames(length)
    }

    private fun isCachedDcid(): Boolean {
        val dcid = keysDcid ?: return false
        if (keysVersion != packet.version || dcid.size != packet.dcidLength) return false
        for (i in dcid.indices) {
            if (dcid[i] != packet.data[packet.dcidOffset + i]) return false
        }
        return true
    }

    /** @return the plaintext length in [plaintext], or -1 if the packet does not authenticate with [k]. */
    private fun decryptWith(k: QuicInitialKeys): Int {
        val hpCipher = headerCipher ?: return -1
        val gcm = aead ?: return -1
        val data = packet.data
        val start = packet.start
        val pnOffset = packet.pnOffset
        return try {
            if (headerCipherKeys !== k) {
                hpCipher.init(Cipher.ENCRYPT_MODE, k.headerKey)
                headerCipherKeys = k
            }
            hpCipher.doFinal(data, pnOffset + MAX_PN_LENGTH, SAMPLE_LENGTH, mask, 0)

            val firstByte = data.u8(start) xor (mask[0].toInt() and 0x0f)
            val pnLength = (firstByte and 0x03) + 1
            val headerLength = pnOffset - start + pnLength
            if (header.size < headerLength) header = ByteArray(headerLength)
            System.arraycopy(data, start, header, 0, headerLength)
            header[0] = firstByte.toByte()
            var truncated = 0L
            for (i in 0 until pnLength) {
                val b = data.u8(pnOffset + i) xor (mask[1 + i].toInt() and 0xff)
                header[pnOffset - start + i] = b.toByte()
                truncated = (truncated shl 8) or b.toLong()
            }
            val packetNumber = decodePacketNumber(truncated, pnLength)

            System.arraycopy(k.iv, 0, nonce, 0, NONCE_LENGTH)
            for (i in 0 until 8) {
                val index = NONCE_LENGTH - 1 - i
                nonce[index] = (nonce[index].toInt() xor (packetNumber ushr (8 * i)).toInt()).toByte()
            }

            val ciphertextOffset = pnOffset + pnLength
            val ciphertextLength = packet.end - ciphertextOffset
            if (ciphertextLength < AEAD_TAG_LENGTH) return -1
            if (plaintext.size < ciphertextLength) plaintext = ByteArray(ciphertextLength)
            gcm.init(Cipher.DECRYPT_MODE, k.aeadKey, GCMParameterSpec(AEAD_TAG_LENGTH * 8, nonce))
            gcm.updateAAD(header, 0, headerLength)
            val n = gcm.doFinal(data, ciphertextOffset, ciphertextLength, plaintext, 0)
            if (packetNumber > largestPacketNumber) largestPacketNumber = packetNumber
            n
        } catch (_: GeneralSecurityException) {
            -1
        } catch (_: IllegalStateException) {
            -1
        }
    }

    /** RFC 9000 Appendix A.3: reconstructs a full packet number from its truncated encoding. */
    private fun decodePacketNumber(truncated: Long, pnLength: Int): Long {
        val expected = largestPacketNumber + 1
        val window = 1L shl (pnLength * 8)
        val halfWindow = window / 2
        val candidate = (expected and (window - 1).inv()) or truncated
        return when {
            candidate <= expected - halfWindow && candidate < (1L shl 62) - window -> candidate + window
            candidate > expected + halfWindow && candidate >= window -> candidate - window
            else -> candidate
        }
    }

    private fun deriveKeys(): QuicInitialKeys? {
        val hmac = mac ?: return null
        return try {
            QuicKeyDerivation.clientInitialKeys(
                mac = hmac,
                version = packet.version,
                dcid = packet.data,
                dcidOffset = packet.dcidOffset,
                dcidLength = packet.dcidLength,
            )
        } catch (_: GeneralSecurityException) {
            null
        }
    }

    /**
     * Creates the crypto primitives once per inspector; false if the platform lacks them.
     * ECB is mandated by RFC 9001 §5.4.3: header protection encrypts a single 16-byte sample.
     */
    @Suppress("GetInstance")
    private fun ensureCrypto(): Boolean {
        if (aead != null) return true
        return try {
            mac = QuicKeyDerivation.newMac()
            headerCipher = Cipher.getInstance("AES/ECB/NoPadding")
            aead = Cipher.getInstance("AES/GCM/NoPadding")
            true
        } catch (_: GeneralSecurityException) {
            false
        }
    }

    // ── Frames ──────────────────────────────────────────────────────────────

    /** Walks the decrypted payload; stops at the first frame that cannot be parsed. */
    private fun readFrames(length: Int) {
        val r = frameReader
        r.reset(data = plaintext, start = 0, limit = length)
        while (r.remaining() > 0 && !failed) {
            val type = r.varint()
            val ok = when (type) {
                FRAME_PADDING -> r.skipPadding()
                FRAME_PING, FRAME_HANDSHAKE_DONE -> true
                FRAME_ACK, FRAME_ACK_ECN -> skipAck(r, ecn = type == FRAME_ACK_ECN)
                FRAME_CRYPTO -> readCrypto(r)
                FRAME_CONNECTION_CLOSE -> r.skipVarints(2) && r.skipLengthPrefixed()
                FRAME_CONNECTION_CLOSE_APP -> r.skipVarints(1) && r.skipLengthPrefixed()
                else -> skipOtherFrame(r, type)
            }
            if (!ok) return
        }
    }

    private fun skipAck(r: Reader, ecn: Boolean): Boolean {
        if (!r.skipVarints(2)) return false // largest acknowledged, ack delay
        val rangeCount = r.varint()
        if (rangeCount < 0 || rangeCount > r.remaining()) return false
        if (!r.skipVarints(1)) return false // first ack range
        for (i in 0 until rangeCount) {
            if (!r.skipVarints(2)) return false // gap, range length
        }
        return !ecn || r.skipVarints(3)
    }

    private fun readCrypto(r: Reader): Boolean {
        val offset = r.varint()
        val length = r.varint()
        if (offset < 0 || length < 0 || length > r.remaining()) return false
        addCrypto(offset = offset, source = r.buffer, sourceOffset = r.position, length = length.toInt())
        r.skip(length.toInt())
        return true
    }

    /** Frames that are not allowed in Initial packets but have a self-describing length (RFC 9000 §19). */
    private fun skipOtherFrame(r: Reader, type: Long): Boolean = when (type) {
        0x04L -> r.skipVarints(3) // RESET_STREAM
        0x05L -> r.skipVarints(2) // STOP_SENDING
        0x07L -> r.skipLengthPrefixed() // NEW_TOKEN
        in 0x08L..0x0fL -> skipStream(r, type)
        0x10L, 0x12L, 0x13L, 0x14L, 0x16L, 0x17L, 0x19L -> r.skipVarints(1)
        0x11L, 0x15L -> r.skipVarints(2)
        0x18L -> skipNewConnectionId(r)
        0x1aL, 0x1bL -> r.skipBytes(8) // PATH_CHALLENGE, PATH_RESPONSE
        0x30L -> r.skipBytes(r.remaining()) // DATAGRAM without length: rest of packet
        0x31L -> r.skipLengthPrefixed()
        else -> false
    }

    private fun skipStream(r: Reader, type: Long): Boolean {
        if (!r.skipVarints(1)) return false // stream id
        if (type and 0x04L != 0L && !r.skipVarints(1)) return false // offset
        return if (type and 0x02L != 0L) r.skipLengthPrefixed() else r.skipBytes(r.remaining())
    }

    private fun skipNewConnectionId(r: Reader): Boolean {
        if (!r.skipVarints(2)) return false
        if (r.remaining() < 1) return false
        val cidLength = r.buffer.u8(r.position)
        r.skip(1)
        return r.skipBytes(cidLength + STATELESS_RESET_TOKEN_LENGTH)
    }

    // ── CRYPTO reassembly ───────────────────────────────────────────────────

    private fun addCrypto(offset: Long, source: ByteArray, sourceOffset: Int, length: Int) {
        if (length == 0) return
        val limit = TlsClientHelloParser.MAX_HANDSHAKE_LENGTH
        val endOffset = offset + length
        if (helloLength > 0) {
            // Data past the end of a known ClientHello belongs to a later flight: ignore it.
            if (offset >= helloLength) return
        } else if (endOffset > limit) {
            // The ClientHello would exceed the reassembly cap.
            failed = true
            return
        }
        val from = offset.toInt()
        val to = (if (helloLength > 0) minOf(endOffset, helloLength.toLong()) else endOffset).toInt()
        if (crypto.size < to) crypto = crypto.copyOf(maxOf(to, minOf(crypto.size * 2, limit)))
        System.arraycopy(source, sourceOffset, crypto, from, to - from)
        received.set(from, to)
        if (helloLength < 0 && received.nextClearBit(0) >= HANDSHAKE_HEADER_LENGTH) {
            val total = HANDSHAKE_HEADER_LENGTH + crypto.u24(1)
            if (crypto.u8(0) != HANDSHAKE_CLIENT_HELLO || total > limit) {
                failed = true
            } else {
                helloLength = total
            }
        }
    }

    private fun completedHello(): QuicParseResult? {
        val packetVersion = version ?: return null
        if (helloLength <= 0 || received.nextClearBit(0) < helloLength) return null
        val tls =
            TlsClientHelloParser.parseHandshakeMessage(data = crypto, offset = 0, length = helloLength, quic = true)
        return when (tls) {
            is TlsParseResult.Parsed -> QuicParseResult.Parsed(packetVersion.label, tls.info)
            TlsParseResult.NeedMoreData, TlsParseResult.NotTls -> QuicParseResult.NotQuic
        }
    }

    // ── Long-header packet view ─────────────────────────────────────────────

    /** Field offsets of the long-header packet being processed; reused for every packet. */
    private inner class PacketView {
        var data = ByteArray(0)
            private set
        var start = 0
            private set
        var dcidOffset = 0
            private set
        var dcidLength = 0
            private set
        var pnOffset = 0
            private set
        var end = 0
            private set
        var version = QuicVersion.V1
            private set
        var isInitial = false
            private set

        /** Reads the header at [at] (datagram ends at [limit]); false if malformed or a Retry (no Length). */
        fun parse(datagram: ByteArray, at: Int, limit: Int, packetVersion: QuicVersion): Boolean {
            val first = datagram.u8(at)
            var p = at + 5
            val dcidLen = datagram.u8(p)
            p += 1
            if (dcidLen > MAX_CID_LENGTH || limit - p < dcidLen + 1) return false
            val dcidAt = p
            p += dcidLen
            val scidLen = datagram.u8(p)
            p += 1
            if (scidLen > MAX_CID_LENGTH || limit - p < scidLen) return false
            p += scidLen

            val type = (first ushr 4) and 0x03
            if (type == packetVersion.retryType) return false // clients never send Retry
            val initial = type == packetVersion.initialType
            val r = headerReader
            r.reset(data = datagram, start = p, limit = limit)
            if (initial && !r.skipLengthPrefixed()) return false // token
            val payloadLength = r.varint()
            if (payloadLength < 0 || payloadLength > r.remaining()) return false

            data = datagram
            start = at
            dcidOffset = dcidAt
            dcidLength = dcidLen
            pnOffset = r.position
            end = r.position + payloadLength.toInt()
            version = packetVersion
            isInitial = initial
            return true
        }
    }

    // ── Reader ──────────────────────────────────────────────────────────────

    /** Bounds-checked cursor over a byte range; every read reports truncation instead of throwing. */
    private class Reader {
        var buffer: ByteArray = ByteArray(0)
            private set
        var position = 0
            private set
        private var end = 0

        fun reset(data: ByteArray, start: Int, limit: Int) {
            buffer = data
            position = start
            end = limit
        }

        fun remaining(): Int = end - position

        fun skip(n: Int) {
            position += n
        }

        fun skipBytes(n: Int): Boolean {
            if (n < 0 || n > remaining()) return false
            position += n
            return true
        }

        /** RFC 9000 §16 variable-length integer, or -1 if truncated. */
        fun varint(): Long {
            if (position >= end) return -1
            val first = buffer.u8(position)
            val size = 1 shl (first ushr 6)
            if (size > end - position) return -1
            var value = (first and 0x3f).toLong()
            for (i in 1 until size) value = (value shl 8) or buffer.u8(position + i).toLong()
            position += size
            return value
        }

        fun skipVarints(count: Int): Boolean {
            for (i in 0 until count) {
                if (varint() < 0) return false
            }
            return true
        }

        fun skipLengthPrefixed(): Boolean {
            val length = varint()
            return length >= 0 && length <= remaining() && skipBytes(length.toInt())
        }

        /** Consumes a run of PADDING (0x00) bytes following the first one. */
        fun skipPadding(): Boolean {
            while (position < end && buffer[position].toInt() == 0) position++
            return true
        }
    }

    // ── Constants ───────────────────────────────────────────────────────────

    companion object {
        /** Datagrams inspected per flow before giving up. */
        const val MAX_DATAGRAMS = 8

        /** Datagram bytes inspected per flow before giving up. */
        const val MAX_BYTES = 64 * 1024

        private const val HEADER_FORM_LONG = 0x80
        private const val MIN_LONG_HEADER = 7
        private const val MAX_CID_LENGTH = 20
        private const val MAX_PN_LENGTH = 4
        private const val SAMPLE_LENGTH = 16
        private const val NONCE_LENGTH = 12
        private const val AEAD_TAG_LENGTH = 16
        private const val STATELESS_RESET_TOKEN_LENGTH = 16
        private const val HANDSHAKE_HEADER_LENGTH = 4
        private const val HANDSHAKE_CLIENT_HELLO = 0x01

        private const val INITIAL_HEADER_CAPACITY = 64
        private const val INITIAL_PLAINTEXT_CAPACITY = 1_500
        private const val INITIAL_CRYPTO_CAPACITY = 2_048

        private const val FRAME_PADDING = 0x00L
        private const val FRAME_PING = 0x01L
        private const val FRAME_ACK = 0x02L
        private const val FRAME_ACK_ECN = 0x03L
        private const val FRAME_CRYPTO = 0x06L
        private const val FRAME_CONNECTION_CLOSE = 0x1cL
        private const val FRAME_CONNECTION_CLOSE_APP = 0x1dL
        private const val FRAME_HANDSHAKE_DONE = 0x1eL
    }
}
