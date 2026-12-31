package com.netflow.predict.engine.dpi

import java.security.GeneralSecurityException
import java.security.MessageDigest

/**
 * Parses TLS ClientHello messages (RFC 8446 §4.1.2, RFC 5246 §7.4.1.2) from untrusted bytes.
 *
 * Extracts the server name (SNI), the ALPN protocol list, the highest offered TLS version, whether
 * Encrypted Client Hello was offered and the JA4 client fingerprint (FoxIO JA4, BSD-3-Clause).
 * [TlsClientHelloInfo.tlsVersion] is "1.3", "1.2", "1.1", "1.0" or "SSL 3.0" (TLS 1.3 drafts
 * count as "1.3"). Chrome-style GREASE ECH cannot be told apart from real ECH, so
 * [TlsClientHelloInfo.hasEch] reports that the extension was offered.
 *
 * Stateless and thread-safe. Never throws: malformed or hostile input yields
 * [TlsParseResult.NotTls]. Work and memory are bounded by [MAX_HANDSHAKE_LENGTH].
 */
object TlsClientHelloParser {

    /** Largest ClientHello handshake message (4-byte header included) that is reassembled. */
    const val MAX_HANDSHAKE_LENGTH: Int = 32 * 1024

    // ── Wire constants ──────────────────────────────────────────────────────

    private const val CONTENT_TYPE_HANDSHAKE = 0x16
    private const val HANDSHAKE_CLIENT_HELLO = 0x01
    private const val RECORD_HEADER_LENGTH = 5
    private const val HANDSHAKE_HEADER_LENGTH = 4
    private const val RANDOM_LENGTH = 32
    private const val MAX_SESSION_ID_LENGTH = 32

    /** TLSPlaintext.length is at most 2^14; tolerate the 2^14 + 2048 ciphertext bound for leniency. */
    private const val MAX_RECORD_LENGTH = 16_384 + 2_048

    /** legacy_version(2) + random(32) + session id(1) + ciphers(2 + 2) + compression(1 + 1). */
    private const val MIN_CLIENT_HELLO_BODY = 41

    private const val EXT_SERVER_NAME = 0x0000
    private const val EXT_SIGNATURE_ALGORITHMS = 0x000d
    private const val EXT_ALPN = 0x0010
    private const val EXT_SUPPORTED_VERSIONS = 0x002b
    private const val EXT_ENCRYPTED_CLIENT_HELLO = 0xfe0d

    private const val SERVER_NAME_TYPE_HOST = 0
    private const val MAX_HOSTNAME_LENGTH = 253
    private const val MAX_ALPN_PROTOCOLS = 16

    /** Lists longer than this (ciphers, extensions, signature algorithms) make JA4 unavailable. */
    private const val MAX_JA4_ITEMS = 512
    private const val JA4_EMPTY_HASH = "000000000000"
    private const val JA4_HASH_BYTES = 6

    private val sha256 = ThreadLocal<MessageDigest?>()

    // ── Public API ──────────────────────────────────────────────────────────

    /**
     * Parses the first bytes a client sent on a TCP stream: one or more TLS records carrying a
     * ClientHello that may be split across records and segments.
     *
     * @return [TlsParseResult.NeedMoreData] while the bytes seen so far are a valid but
     *   incomplete ClientHello, [TlsParseResult.NotTls] as soon as they cannot be one.
     */
    fun parse(data: ByteArray, offset: Int, length: Int): TlsParseResult =
        try {
            parseRecords(data = data, offset = offset, length = length)
        } catch (_: RuntimeException) {
            TlsParseResult.NotTls
        }

    /**
     * Parses a bare handshake message starting at its 4-byte header (msg_type 1 = ClientHello),
     * as reassembled from QUIC CRYPTO frames. [quic] selects the JA4 transport prefix.
     */
    fun parseHandshake(data: ByteArray, offset: Int, length: Int, quic: Boolean): TlsParseResult =
        try {
            parseHandshakeMessage(data = data, offset = offset, length = length, quic = quic)
        } catch (_: RuntimeException) {
            TlsParseResult.NotTls
        }

    // ── Record layer ────────────────────────────────────────────────────────

    /** [parse] without the exception guard; unit tests call this so latent bugs surface. */
    internal fun parseRecords(data: ByteArray, offset: Int, length: Int): TlsParseResult {
        if (!data.hasRange(offset, length)) return TlsParseResult.NotTls
        val end = offset + length
        var pos = offset
        var header = 0
        var headerBytes = 0
        var messageLength = -1
        var available = 0
        var firstRecord = true
        while (true) {
            val remaining = end - pos
            if (remaining <= 0) return TlsParseResult.NeedMoreData
            if (data.u8(pos) != CONTENT_TYPE_HANDSHAKE) return TlsParseResult.NotTls
            if (remaining >= 2 && data.u8(pos + 1) != 3) return TlsParseResult.NotTls
            if (remaining >= 3 && data.u8(pos + 2) > 4) return TlsParseResult.NotTls
            if (remaining < RECORD_HEADER_LENGTH) return TlsParseResult.NeedMoreData
            val recordLength = data.u16(pos + 3)
            if (recordLength == 0 || recordLength > MAX_RECORD_LENGTH) return TlsParseResult.NotTls

            val fragment = pos + RECORD_HEADER_LENGTH
            val fragmentAvailable = minOf(recordLength, end - fragment)
            var i = 0
            while (headerBytes < HANDSHAKE_HEADER_LENGTH && i < fragmentAvailable) {
                header = (header shl 8) or data.u8(fragment + i)
                headerBytes++
                i++
                if (headerBytes == 1 && header != HANDSHAKE_CLIENT_HELLO) return TlsParseResult.NotTls
            }
            if (headerBytes == HANDSHAKE_HEADER_LENGTH && messageLength < 0) {
                messageLength = HANDSHAKE_HEADER_LENGTH + (header and 0xffffff)
                if (!isPlausibleMessageLength(messageLength)) return TlsParseResult.NotTls
            }
            if (messageLength > 0 && firstRecord && messageLength <= fragmentAvailable) {
                // Common case: the whole ClientHello sits in the first record, parse it in place.
                return parseClientHello(data = data, start = fragment, messageLength = messageLength, quic = false)
            }
            available += fragmentAvailable
            if (messageLength > 0 && available >= messageLength) {
                val assembled = assembleHandshake(data = data, offset = offset, messageLength = messageLength)
                return parseClientHello(data = assembled, start = 0, messageLength = messageLength, quic = false)
            }
            if (fragmentAvailable < recordLength) return TlsParseResult.NeedMoreData
            pos = fragment + recordLength
            firstRecord = false
        }
    }

    /** Concatenates handshake fragments of records already validated by [parseRecords]. */
    private fun assembleHandshake(data: ByteArray, offset: Int, messageLength: Int): ByteArray {
        val out = ByteArray(messageLength)
        var copied = 0
        var pos = offset
        while (copied < messageLength) {
            val recordLength = data.u16(pos + 3)
            val n = minOf(recordLength, messageLength - copied)
            System.arraycopy(data, pos + RECORD_HEADER_LENGTH, out, copied, n)
            copied += n
            pos += RECORD_HEADER_LENGTH + recordLength
        }
        return out
    }

    /** [parseHandshake] without the exception guard. */
    internal fun parseHandshakeMessage(data: ByteArray, offset: Int, length: Int, quic: Boolean): TlsParseResult {
        if (!data.hasRange(offset, length)) return TlsParseResult.NotTls
        if (length == 0) return TlsParseResult.NeedMoreData
        if (data.u8(offset) != HANDSHAKE_CLIENT_HELLO) return TlsParseResult.NotTls
        if (length < HANDSHAKE_HEADER_LENGTH) return TlsParseResult.NeedMoreData
        val messageLength = HANDSHAKE_HEADER_LENGTH + data.u24(offset + 1)
        if (!isPlausibleMessageLength(messageLength)) return TlsParseResult.NotTls
        if (length < messageLength) return TlsParseResult.NeedMoreData
        return parseClientHello(data = data, start = offset, messageLength = messageLength, quic = quic)
    }

    private fun isPlausibleMessageLength(messageLength: Int): Boolean =
        messageLength in (HANDSHAKE_HEADER_LENGTH + MIN_CLIENT_HELLO_BODY)..MAX_HANDSHAKE_LENGTH

    // ── ClientHello body ────────────────────────────────────────────────────

    /** Parses a complete ClientHello handshake message at [start] (its 4-byte header included). */
    private fun parseClientHello(data: ByteArray, start: Int, messageLength: Int, quic: Boolean): TlsParseResult {
        val end = start + messageLength
        var p = start + HANDSHAKE_HEADER_LENGTH
        if (end - p < MIN_CLIENT_HELLO_BODY) return TlsParseResult.NotTls
        val legacyVersion = data.u16(p)
        if (legacyVersion ushr 8 != 3) return TlsParseResult.NotTls
        p += 2 + RANDOM_LENGTH

        val sessionIdLength = data.u8(p)
        p += 1
        if (sessionIdLength > MAX_SESSION_ID_LENGTH || end - p < sessionIdLength + 2) return TlsParseResult.NotTls
        p += sessionIdLength

        val cipherLength = data.u16(p)
        p += 2
        if (cipherLength < 2 || cipherLength % 2 != 0 || end - p < cipherLength + 1) return TlsParseResult.NotTls
        val hello = HelloFields(data = data, quic = quic, legacyVersion = legacyVersion, ciphersStart = p)
        hello.cipherLength = cipherLength
        p += cipherLength

        val compressionLength = data.u8(p)
        p += 1
        if (compressionLength < 1 || end - p < compressionLength) return TlsParseResult.NotTls
        p += compressionLength

        // Extensions are optional before TLS 1.3; trailing bytes after them are ignored.
        if (end - p >= 2) {
            val extensionsLength = data.u16(p)
            p += 2
            if (extensionsLength > end - p || !hello.parseExtensions(p, p + extensionsLength)) {
                return TlsParseResult.NotTls
            }
        } else if (end - p == 1) {
            return TlsParseResult.NotTls
        }
        return TlsParseResult.Parsed(hello.toInfo())
    }

    // ── Field decoding ──────────────────────────────────────────────────────

    /** Validates an LDH-style host name (underscores tolerated) and lower-cases it; null if it is not one. */
    private fun ByteArray.hostNameAt(start: Int, length: Int): String? {
        var n = length
        if (n > 0 && u8(start + n - 1) == '.'.code) n--
        if (n <= 0 || n > MAX_HOSTNAME_LENGTH) return null
        val chars = CharArray(n)
        var previous = '.'
        for (i in 0 until n) {
            val c = u8(start + i)
            val ch = when (c) {
                in 'a'.code..'z'.code, in '0'.code..'9'.code, '-'.code, '_'.code -> c.toChar()
                in 'A'.code..'Z'.code -> (c + ('a' - 'A')).toChar()
                '.'.code -> if (previous == '.') return null else '.'
                else -> return null
            }
            chars[i] = ch
            previous = ch
        }
        return if (previous == '.') null else String(chars)
    }

    /** An ALPN protocol name; non-printable names are shown as "0x…" hex. */
    private fun ByteArray.protocolNameAt(start: Int, length: Int): String {
        for (i in 0 until length) {
            val c = u8(start + i)
            if (c < 0x21 || c > 0x7e) return "0x" + toHex(start, length)
        }
        return String(bytes = this, offset = start, length = length, charset = Charsets.ISO_8859_1)
    }

    /** Orders versions for "highest known": SSL 3.0 < TLS 1.0 … < TLS 1.3 (drafts count as 1.3). */
    private fun versionRank(version: Int): Int = when (version) {
        0x0300 -> 0
        0x0301 -> 1
        0x0302 -> 2
        0x0303 -> 3
        0x0304 -> 4
        in 0x7f00..0x7fff -> 4
        else -> -1
    }

    private fun versionName(version: Int): String? = when (versionRank(version)) {
        0 -> "SSL 3.0"
        1 -> "1.0"
        2 -> "1.1"
        3 -> "1.2"
        4 -> "1.3"
        else -> null
    }

    // ── Parsed state ────────────────────────────────────────────────────────

    /** Mutable scratch state for one ClientHello; never escapes this parser. */
    private class HelloFields(
        val data: ByteArray,
        val quic: Boolean,
        val legacyVersion: Int,
        val ciphersStart: Int,
    ) {
        var cipherLength = 0
        var sni: String? = null
        var hasSniExtension = false
        var alpn: List<String>? = null
        var firstAlpnStart = -1
        var firstAlpnLength = 0
        var hasSupportedVersions = false
        var maxOfferedVersion = -1
        var bestKnownRank = -1
        var bestKnownVersion = -1
        var hasEch = false
        var sigAlgsStart = -1
        var sigAlgsLength = 0
        var extensionTypes = IntArray(0)
        var extensionCount = 0
        var extensionOverflow = false

        /** Walks the extension block `[start, end)`; false if it is structurally invalid. */
        fun parseExtensions(start: Int, end: Int): Boolean {
            extensionTypes = IntArray(minOf((end - start) / 4, MAX_JA4_ITEMS))
            var p = start
            while (p < end) {
                if (end - p < 4) return false
                val type = data.u16(p)
                val length = data.u16(p + 2)
                val body = p + 4
                if (length > end - body) return false
                addExtension(type)
                when (type) {
                    EXT_SERVER_NAME -> {
                        hasSniExtension = true
                        if (sni == null) sni = parseServerName(body, length)
                    }
                    EXT_ALPN -> if (alpn == null) parseAlpn(body, length)
                    EXT_SUPPORTED_VERSIONS -> parseSupportedVersions(body, length)
                    EXT_SIGNATURE_ALGORITHMS -> if (sigAlgsStart < 0 && length >= 2) {
                        sigAlgsStart = body + 2
                        sigAlgsLength = minOf(data.u16(body), length - 2)
                    }
                    EXT_ENCRYPTED_CLIENT_HELLO -> hasEch = true
                    else -> Unit
                }
                p = body + length
            }
            return true
        }

        private fun addExtension(type: Int) {
            if (isGrease(type)) return
            if (extensionCount < extensionTypes.size) {
                extensionTypes[extensionCount] = type
            } else {
                extensionOverflow = true
            }
            extensionCount++
        }

        /** server_name (RFC 6066 §3): the first host_name entry, validated and lower-cased. */
        private fun parseServerName(start: Int, length: Int): String? {
            if (length < 2) return null
            val listEnd = start + 2 + minOf(data.u16(start), length - 2)
            var p = start + 2
            while (listEnd - p >= 3) {
                val nameType = data.u8(p)
                val nameLength = data.u16(p + 1)
                p += 3
                if (nameLength > listEnd - p) return null
                if (nameType == SERVER_NAME_TYPE_HOST) return data.hostNameAt(p, nameLength)
                p += nameLength
            }
            return null
        }

        /** ALPN (RFC 7301): protocol names in order. */
        private fun parseAlpn(start: Int, length: Int) {
            val protocols = ArrayList<String>(4)
            alpn = protocols
            if (length < 2) return
            val listEnd = start + 2 + minOf(data.u16(start), length - 2)
            var p = start + 2
            while (p < listEnd) {
                val nameLength = data.u8(p)
                p += 1
                if (nameLength > listEnd - p) return
                if (firstAlpnStart < 0) {
                    firstAlpnStart = p
                    firstAlpnLength = nameLength
                }
                if (nameLength > 0 && protocols.size < MAX_ALPN_PROTOCOLS) {
                    protocols.add(data.protocolNameAt(p, nameLength))
                }
                p += nameLength
            }
        }

        /** supported_versions (RFC 8446 §4.2.1), ClientHello form: u8 length + u16 versions. */
        private fun parseSupportedVersions(start: Int, length: Int) {
            if (length < 1) return
            val listEnd = start + 1 + minOf(data.u8(start), length - 1)
            var p = start + 1
            hasSupportedVersions = true
            while (listEnd - p >= 2) {
                val version = data.u16(p)
                p += 2
                if (isGrease(version)) continue
                if (version > maxOfferedVersion) maxOfferedVersion = version
                val rank = versionRank(version)
                if (rank > bestKnownRank) {
                    bestKnownRank = rank
                    bestKnownVersion = version
                }
            }
        }

        fun toInfo(): TlsClientHelloInfo {
            val version = if (hasSupportedVersions && bestKnownVersion >= 0) bestKnownVersion else legacyVersion
            return TlsClientHelloInfo(
                sni = sni,
                alpn = alpn ?: emptyList(),
                tlsVersion = versionName(version),
                hasEch = hasEch,
                ja4 = Ja4.fingerprint(this),
            )
        }
    }

    // ── JA4 ─────────────────────────────────────────────────────────────────

    /** JA4 per https://github.com/FoxIO-LLC/ja4/blob/main/technical_details/JA4.md. */
    private object Ja4 {

        fun fingerprint(hello: HelloFields): String? {
            if (hello.extensionOverflow) return null
            val data = hello.data
            val ciphers = data.nonGreaseU16s(hello.ciphersStart, hello.cipherLength) ?: return null
            val sigAlgs = if (hello.sigAlgsStart >= 0) {
                data.nonGreaseU16s(hello.sigAlgsStart, hello.sigAlgsLength) ?: return null
            } else {
                IntArray(0)
            }
            val extensions = hello.extensionTypes.copyOf(hello.extensionCount)
            val version = if (hello.hasSupportedVersions && hello.maxOfferedVersion >= 0) {
                hello.maxOfferedVersion
            } else {
                hello.legacyVersion
            }

            val out = StringBuilder(36)
            out.append(if (hello.quic) 'q' else 't')
            out.append(versionCode(version))
            out.append(if (hello.hasSniExtension) 'd' else 'i')
            out.appendCount(ciphers.size)
            out.appendCount(extensions.size)
            out.appendAlpn(hello)
            out.append('_')

            ciphers.sort()
            out.append(if (ciphers.isEmpty()) JA4_EMPTY_HASH else truncatedHash(ciphers, IntArray(0)) ?: return null)
            out.append('_')

            // SNI and ALPN are counted above but left out of the extension hash.
            var hashedCount = 0
            for (type in extensions) {
                if (type != EXT_SERVER_NAME && type != EXT_ALPN) extensions[hashedCount++] = type
            }
            val hashed = extensions.copyOf(hashedCount)
            hashed.sort()
            out.append(if (hashed.isEmpty()) JA4_EMPTY_HASH else truncatedHash(hashed, sigAlgs) ?: return null)
            return out.toString()
        }

        /** Big-endian u16 values in `[start, start + length)` without GREASE; null when too many. */
        private fun ByteArray.nonGreaseU16s(start: Int, length: Int): IntArray? {
            val count = length / 2
            if (count > MAX_JA4_ITEMS) return null
            val values = IntArray(count)
            var n = 0
            for (i in 0 until count) {
                val value = u16(start + i * 2)
                if (!isGrease(value)) values[n++] = value
            }
            return values.copyOf(n)
        }

        private fun versionCode(version: Int): String = when (version) {
            0x0304 -> "13"
            0x0303 -> "12"
            0x0302 -> "11"
            0x0301 -> "10"
            0x0300 -> "s3"
            0x0002 -> "s2"
            0xfeff -> "d1"
            0xfefd -> "d2"
            0xfefc -> "d3"
            else -> "00"
        }

        private fun StringBuilder.appendCount(count: Int) {
            val clamped = minOf(count, 99)
            append(('0'.code + clamped / 10).toChar())
            append(('0'.code + clamped % 10).toChar())
        }

        /** First and last characters of the first ALPN value, or the hex rule for non-alphanumerics. */
        private fun StringBuilder.appendAlpn(hello: HelloFields) {
            val start = hello.firstAlpnStart
            val length = hello.firstAlpnLength
            if (start < 0 || length == 0) {
                append("00")
                return
            }
            val first = hello.data.u8(start)
            val last = hello.data.u8(start + length - 1)
            if (isAlphanumeric(first) && isAlphanumeric(last)) {
                append(first.toChar())
                append(last.toChar())
            } else {
                append(HEX_DIGITS[first ushr 4])
                append(HEX_DIGITS[last and 0x0f])
            }
        }

        private fun isAlphanumeric(c: Int): Boolean =
            c in 0x30..0x39 || c in 0x41..0x5a || c in 0x61..0x7a

        /** First 12 hex chars of SHA-256 over "aaaa,bbbb[_cccc,dddd]". */
        private fun truncatedHash(sorted: IntArray, suffix: IntArray): String? {
            val size = sorted.size * 5 - 1 + if (suffix.isEmpty()) 0 else suffix.size * 5
            val text = ByteArray(size)
            val p = text.writeHexList(0, sorted)
            if (suffix.isNotEmpty()) {
                text[p] = '_'.code.toByte()
                text.writeHexList(p + 1, suffix)
            }
            val digest = digest() ?: return null
            return digest.digest(text).toHex(0, JA4_HASH_BYTES)
        }

        /** Writes "aaaa,bbbb,…" (4 lower-case hex digits each) at [start]; returns the end index. */
        private fun ByteArray.writeHexList(start: Int, values: IntArray): Int {
            var p = start
            values.forEachIndexed { index, value ->
                if (index > 0) this[p++] = ','.code.toByte()
                var shift = 12
                while (shift >= 0) {
                    this[p++] = HEX_DIGITS[(value ushr shift) and 0xf].code.toByte()
                    shift -= 4
                }
            }
            return p
        }

        private fun digest(): MessageDigest? {
            sha256.get()?.let { return it }
            return try {
                MessageDigest.getInstance("SHA-256").also { sha256.set(it) }
            } catch (_: GeneralSecurityException) {
                null
            }
        }
    }
}
