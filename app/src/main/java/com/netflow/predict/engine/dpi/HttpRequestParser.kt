package com.netflow.predict.engine.dpi

/**
 * Parses cleartext HTTP/1.0 and HTTP/1.1 request heads (RFC 9112 §2–§5) from untrusted bytes.
 *
 * Accepts the standard methods (RFC 9110 §9, RFC 5789) and the WebDAV family (RFC 4918, 3253,
 * 3648, 3744, 4437, 4791, 5323, 5842). Tolerates bare-LF line endings and obsolete line folding;
 * field lines without a valid name are skipped. Binary input is rejected within the first few
 * bytes. [HttpRequestInfo.host] is lower-cased without port, brackets or trailing dot, taken from
 * the Host field or else from an absolute-form / authority-form target.
 *
 * Stateless and thread-safe. Never throws: anything that is not an HTTP/1.x request head yields
 * [HttpParseResult.NotHttp]; a valid but incomplete head yields [HttpParseResult.NeedMoreData]
 * until [MAX_HEAD_LENGTH] bytes have been seen without the blank line that ends it.
 */
object HttpRequestParser {

    /** A request head longer than this is not treated as HTTP. */
    const val MAX_HEAD_LENGTH: Int = 32 * 1024

    /** Header values in [HttpRequestInfo.headers] are truncated to this many characters. */
    const val MAX_HEADER_VALUE_LENGTH: Int = 512

    private const val MAX_HEADERS = 128
    private const val MAX_FIELD_NAME_LENGTH = 256
    private const val CR = '\r'.code
    private const val LF = '\n'.code
    private const val SP = ' '.code
    private const val HTAB = '\t'.code
    private const val NEED_MORE = -1
    private const val INVALID = -2

    private val methods: Set<String> = hashSetOf(
        // RFC 9110 and RFC 5789
        "GET", "HEAD", "POST", "PUT", "DELETE", "CONNECT", "OPTIONS", "TRACE", "PATCH",
        // WebDAV and its extensions
        "PROPFIND", "PROPPATCH", "MKCOL", "COPY", "MOVE", "LOCK", "UNLOCK", "SEARCH", "REPORT",
        "MKCALENDAR", "ACL", "BIND", "UNBIND", "REBIND", "CHECKIN", "CHECKOUT", "UNCHECKOUT",
        "VERSION-CONTROL", "MKWORKSPACE", "UPDATE", "LABEL", "MERGE", "BASELINE-CONTROL",
        "MKACTIVITY", "ORDERPATCH", "MKREDIRECTREF", "UPDATEREDIRECTREF",
    )
    private val maxMethodLength = methods.maxOf { it.length }
    private val versionPrefix = "HTTP/1.".toByteArray(Charsets.US_ASCII)

    // ── Public API ──────────────────────────────────────────────────────────

    /** Parses the request head at the start of `data[offset until offset + length]`. */
    fun parse(data: ByteArray, offset: Int, length: Int): HttpParseResult =
        try {
            parseHead(data = data, offset = offset, length = length)
        } catch (_: RuntimeException) {
            HttpParseResult.NotHttp
        }

    /** [parse] without the exception guard; unit tests call this so latent bugs surface. */
    internal fun parseHead(data: ByteArray, offset: Int, length: Int): HttpParseResult {
        if (!data.hasRange(offset, length)) return HttpParseResult.NotHttp
        val parser = HeadParser(
            data = data,
            offset = offset,
            end = offset + minOf(length, MAX_HEAD_LENGTH),
            truncatedByCap = length > MAX_HEAD_LENGTH,
        )
        return parser.parse()
    }

    // ── Head parser ─────────────────────────────────────────────────────────

    /** One parse attempt over `data[offset until end)`; [truncatedByCap] turns "need more" into NotHttp. */
    private class HeadParser(val data: ByteArray, val offset: Int, val end: Int, val truncatedByCap: Boolean) {

        fun parse(): HttpParseResult {
            // Method: upper-case token followed by a single space.
            var p = offset
            while (p < end && p - offset <= maxMethodLength && isMethodChar(data.u8(p))) p++
            if (p == end) {
                val prefixOk = p - offset <= maxMethodLength && isMethodPrefix(p)
                return if (prefixOk) needMore() else HttpParseResult.NotHttp
            }
            if (data.u8(p) != SP || p == offset) return HttpParseResult.NotHttp
            val method = String(bytes = data, offset = offset, length = p - offset, charset = Charsets.US_ASCII)
            if (method !in methods) return HttpParseResult.NotHttp
            p++

            // Request target: visible characters up to the next space.
            val targetStart = p
            while (p < end && isTargetByte(data.u8(p))) p++
            if (p == end) return needMore()
            if (data.u8(p) != SP || p == targetStart) return HttpParseResult.NotHttp
            val target = String(bytes = data, offset = targetStart, length = p - targetStart, charset = Charsets.UTF_8)
            p++

            // Version: "HTTP/1.0" or "HTTP/1.1", then CRLF or a bare LF.
            for (expected in versionPrefix) {
                if (p == end) return needMore()
                if (data[p] != expected) return HttpParseResult.NotHttp
                p++
            }
            if (p == end) return needMore()
            val minor = data.u8(p)
            if (minor != '0'.code && minor != '1'.code) return HttpParseResult.NotHttp
            p = lineEnd(p + 1)
            if (p == NEED_MORE) return needMore()
            if (p == INVALID) return HttpParseResult.NotHttp

            val version = if (minor == '1'.code) "HTTP/1.1" else "HTTP/1.0"
            val head = HeadFields(data = data, method = method, target = target, version = version)
            return parseFields(p, head)
        }

        /** Field lines from [start] up to the blank line that ends the head. */
        private fun parseFields(start: Int, head: HeadFields): HttpParseResult {
            var p = start
            while (true) {
                if (p == end) return needMore()
                val c = data.u8(p)
                if (c == CR || c == LF) {
                    val next = lineEnd(p)
                    if (next == NEED_MORE) return needMore()
                    if (next == INVALID) return HttpParseResult.NotHttp
                    return HttpParseResult.Parsed(head.toInfo(headerLength = next - offset))
                }
                // Find the end of this field line, validating its bytes.
                var q = p
                while (q < end) {
                    val b = data.u8(q)
                    if (b == LF) break
                    if (b == CR) {
                        // A CR is only allowed immediately before the LF that ends the line.
                        if (q + 1 == end) return needMore()
                        if (data.u8(q + 1) != LF) return HttpParseResult.NotHttp
                    } else if (!isFieldByte(b)) {
                        return HttpParseResult.NotHttp
                    }
                    q++
                }
                if (q == end) return needMore()
                val contentEnd = if (q > p && data.u8(q - 1) == CR) q - 1 else q
                if (c == SP || c == HTAB) head.appendFolded(p, contentEnd) else head.addField(p, contentEnd)
                p = q + 1
            }
        }

        /** Index after the CRLF or LF at [p], [NEED_MORE] if it is cut off, [INVALID] otherwise. */
        private fun lineEnd(p: Int): Int {
            if (p == end) return NEED_MORE
            return when (data.u8(p)) {
                LF -> p + 1
                CR -> when {
                    p + 1 == end -> NEED_MORE
                    data.u8(p + 1) == LF -> p + 2
                    else -> INVALID
                }
                else -> INVALID
            }
        }

        private fun needMore(): HttpParseResult =
            if (truncatedByCap) HttpParseResult.NotHttp else HttpParseResult.NeedMoreData

        /** True if `data[offset until until)` is the start of a known method. */
        private fun isMethodPrefix(until: Int): Boolean {
            val n = until - offset
            return methods.any { method ->
                method.length >= n && (0 until n).all { method[it].code == data.u8(offset + it) }
            }
        }
    }

    // ── Byte classes ────────────────────────────────────────────────────────

    private fun isMethodChar(c: Int): Boolean = c in 'A'.code..'Z'.code || c == '-'.code

    /** Visible ASCII plus raw UTF-8 bytes some clients send unencoded. */
    private fun isTargetByte(c: Int): Boolean = c in 0x21..0x7e || c >= 0x80

    /** Field-line content: HTAB, SP, VCHAR and obs-text (RFC 9110 §5.5). */
    private fun isFieldByte(c: Int): Boolean = c == HTAB || c in 0x20..0x7e || c >= 0x80

    private fun isTokenChar(c: Int): Boolean = when (c) {
        in 'a'.code..'z'.code, in 'A'.code..'Z'.code, in '0'.code..'9'.code -> true
        '!'.code, '#'.code, '$'.code, '%'.code, '&'.code, '\''.code, '*'.code, '+'.code,
        '-'.code, '.'.code, '^'.code, '_'.code, '`'.code, '|'.code, '~'.code -> true
        else -> false
    }

    private fun isWhitespace(c: Int): Boolean = c == SP || c == HTAB

    // ── Collected fields ────────────────────────────────────────────────────

    private class HeadFields(val data: ByteArray, val method: String, val target: String, val version: String) {
        private val names = ArrayList<String>()
        private val values = ArrayList<StringBuilder>()

        /** Adds "name: value" from `data[start until end)`; lines without a valid (≤ 256 char) name are ignored. */
        fun addField(start: Int, end: Int) {
            var colon = start
            while (colon < end && isTokenChar(data.u8(colon))) colon++
            if (colon == start || colon == end || data.u8(colon) != ':'.code) return
            if (names.size >= MAX_HEADERS || colon - start > MAX_FIELD_NAME_LENGTH) return
            names.add(String(bytes = data, offset = start, length = colon - start, charset = Charsets.US_ASCII))
            values.add(StringBuilder().also { it.appendTrimmed(colon + 1, end) })
        }

        /** Obsolete line folding (RFC 9112 §5.2): the line continues the previous value. */
        fun appendFolded(start: Int, end: Int) {
            val value = values.lastOrNull() ?: return
            if (value.isNotEmpty() && value.length < MAX_HEADER_VALUE_LENGTH) value.append(' ')
            value.appendTrimmed(start, end)
        }

        /** Appends `data[start until end)` without surrounding whitespace, decoded as ISO-8859-1, up to the cap. */
        private fun StringBuilder.appendTrimmed(start: Int, end: Int) {
            var s = start
            var e = end
            while (s < e && isWhitespace(data.u8(s))) s++
            while (e > s && isWhitespace(data.u8(e - 1))) e--
            val room = maxOf(MAX_HEADER_VALUE_LENGTH - length, 0)
            for (i in s until minOf(e, s + room)) append(data.u8(i).toChar())
        }

        fun toInfo(headerLength: Int): HttpRequestInfo {
            val headers = names.indices.map { names[it] to values[it].toString() }
            return HttpRequestInfo(
                method = method,
                target = target,
                version = version,
                host = hostFrom(headers, target),
                userAgent = headers.first("User-Agent"),
                contentType = headers.first("Content-Type"),
                contentLength = contentLength(headers),
                isChunked = isChunked(headers),
                headers = headers,
                headerLength = headerLength,
            )
        }
    }

    // ── Derived fields ──────────────────────────────────────────────────────

    private fun List<Pair<String, String>>.first(name: String): String? =
        firstOrNull { it.first.equals(name, ignoreCase = true) }?.second

    /** Host field, else the authority of an absolute-form or authority-form target. */
    private fun hostFrom(headers: List<Pair<String, String>>, target: String): String? {
        headers.first("Host")?.let { return normalizeHost(it) }
        val schemeEnd = target.indexOf("://")
        val authority = when {
            schemeEnd > 0 && target.startsWith("http", ignoreCase = true) ->
                target.substring(schemeEnd + 3).substringBefore('/').substringBefore('?')
            !target.startsWith("/") && target != "*" -> target
            else -> return null
        }
        return normalizeHost(authority)
    }

    /** Lower-cases a URI authority and removes userinfo, port, IPv6 brackets and the trailing dot. */
    internal fun normalizeHost(authority: String): String? {
        val hostPort = authority.trim().substringAfterLast('@')
        val bracketed = hostPort.startsWith("[")
        val raw = if (bracketed) {
            val close = hostPort.indexOf(']')
            if (close < 0) return null
            hostPort.substring(1, close)
        } else {
            hostPort.substringBefore(':')
        }
        val host = raw.removeSuffix(".").lowercase()
        if (host.isEmpty() || host.length > 253) return null
        val valid = host.all { c ->
            c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '.' || c == '_' || (bracketed && c == ':')
        }
        return if (valid) host else null
    }

    /** Content-Length when every occurrence agrees and is a plain decimal number. */
    private fun contentLength(headers: List<Pair<String, String>>): Long? {
        var result: Long? = null
        for ((name, value) in headers) {
            if (!name.equals("Content-Length", ignoreCase = true)) continue
            for (part in value.split(',')) {
                val digits = part.trim()
                if (digits.isEmpty() || digits.length > 18 || !digits.all { it in '0'..'9' }) return null
                val parsed = digits.toLong()
                if (result != null && result != parsed) return null
                result = parsed
            }
        }
        return result
    }

    /** True when a Transfer-Encoding field's final coding is "chunked" (RFC 9112 §6.1). */
    private fun isChunked(headers: List<Pair<String, String>>): Boolean = headers.any { (name, value) ->
        name.equals("Transfer-Encoding", ignoreCase = true) &&
            value.substringAfterLast(',').trim().equals("chunked", ignoreCase = true)
    }
}

/** First value of the header field [name] (case-insensitive), or null. */
fun HttpRequestInfo.header(name: String): String? =
    headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second
