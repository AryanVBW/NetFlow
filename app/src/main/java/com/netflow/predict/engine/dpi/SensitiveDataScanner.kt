package com.netflow.predict.engine.dpi

import com.netflow.predict.engine.dpi.PiiDetectors.classifyKeyed
import com.netflow.predict.engine.dpi.PiiDetectors.scanText
import com.netflow.predict.engine.dpi.PiiFieldReaders.forEachFormField
import com.netflow.predict.engine.dpi.PiiFieldReaders.forEachJsonField
import com.netflow.predict.engine.dpi.PiiFieldReaders.forEachMultipartField
import com.netflow.predict.engine.dpi.PiiFieldReaders.urlDecoded
import java.util.Locale

/**
 * Detects personal data in cleartext HTTP requests: e-mail addresses, phone numbers, payment
 * cards, IMEIs, advertising and device identifiers, precise locations, credentials, auth tokens
 * and session cookies.
 *
 * Looks at URL-decoded query parameters and path, request headers (Authorization, Cookie,
 * Referer and any field whose name says what it carries) and the first [MAX_BODY_BYTES] of
 * form-urlencoded, JSON, multipart or plain-text bodies. Compressed and binary bodies are skipped.
 * Detection favours precision: most types need both a telling field name and a value of the
 * right shape (Luhn for cards and IMEIs, UUIDs for advertising IDs, coordinate ranges, …).
 *
 * Stateless and thread-safe. Never throws. At most one finding per type and location is
 * reported, capped at [MAX_FINDINGS]; samples are redacted and never contain a full value.
 */
object SensitiveDataScanner {

    /** Body bytes inspected per request. */
    const val MAX_BODY_BYTES: Int = 16 * 1024

    /** Findings returned per request. */
    const val MAX_FINDINGS: Int = 32

    private const val MAX_TARGET_CHARS = 8 * 1024
    private const val MAX_FIELDS = 512
    private const val MAX_LOCATION_KEY = 48
    private const val TEXT_SNIFF_BYTES = 1_024

    /** Headers that never carry personal data worth reporting (or are reported elsewhere). */
    private val ignoredHeaders = setOf(
        "host", "user-agent", "accept", "accept-encoding", "accept-language", "accept-charset",
        "connection", "content-length", "content-type", "content-encoding", "transfer-encoding",
        "cache-control", "pragma", "if-none-match", "if-modified-since", "if-match", "if-range",
        "range", "upgrade", "te", "date", "keep-alive", "dnt", "upgrade-insecure-requests", "origin",
        "expect", "priority", "x-requested-with", "content-md5", "etag", "via", "max-forwards",
    )

    // ── Public API ──────────────────────────────────────────────────────────

    /**
     * Scans the request target, headers and up to the first 16 KB of [body] (may be null).
     * Returned samples are always redacted.
     */
    fun scan(request: HttpRequestInfo, body: ByteArray?, bodyOffset: Int, bodyLength: Int): List<PiiFinding> =
        try {
            scanRequest(request = request, body = body, bodyOffset = bodyOffset, bodyLength = bodyLength)
        } catch (_: RuntimeException) {
            emptyList()
        }

    /** [scan] without the exception guard; unit tests call this so latent bugs surface. */
    internal fun scanRequest(
        request: HttpRequestInfo,
        body: ByteArray?,
        bodyOffset: Int,
        bodyLength: Int,
    ): List<PiiFinding> {
        val out = PiiCollector(MAX_FINDINGS)
        out.scanTarget(request.target)
        for ((name, value) in request.headers) {
            if (out.isFull) break
            out.scanHeader(name, value)
        }
        if (body != null && bodyLength > 0 && body.hasRange(bodyOffset, bodyLength) && !out.isFull) {
            val length = minOf(bodyLength, MAX_BODY_BYTES)
            val text = bodyText(request = request, body = body, offset = bodyOffset, length = length)
            if (text != null) out.scanBody(request, text)
        }
        return out.findings.toList()
    }

    // ── Request target ──────────────────────────────────────────────────────

    private fun PiiCollector.scanTarget(rawTarget: String) {
        var target = rawTarget.take(MAX_TARGET_CHARS)
        val schemeEnd = target.indexOf("://")
        if (schemeEnd in 1..8) {
            val authorityStart = schemeEnd + 3
            val authorityEnd = target.indexOfAny(charArrayOf('/', '?', '#'), authorityStart).let {
                if (it < 0) target.length else it
            }
            val authority = target.substring(authorityStart, authorityEnd)
            val atSign = authority.lastIndexOf('@')
            if (atSign > 0 && authority.indexOf(':') in 0 until atSign - 1) {
                at("URL userinfo", "userinfo").report(PiiType.CREDENTIALS, PiiDetectors.redactSecret())
            }
            target = target.substring(authorityEnd)
        }
        target = target.substringBefore('#')
        at("URL path", "path").scanText(target.substringBefore('?').urlDecoded(plusAsSpace = false), digitRules = false)
        val query = target.substringAfter('?', "")
        if (query.isNotEmpty()) scanQuery(query = query, label = "query parameter", source = "query")
    }

    private fun PiiCollector.scanQuery(query: String, label: String, source: String) {
        query.forEachFormField(MAX_FIELDS) { name, value ->
            at("$label '${displayKey(name)}'", source).scanField(name = name, value = value, digitRules = true)
        }
    }

    // ── Headers ─────────────────────────────────────────────────────────────

    private fun PiiCollector.scanHeader(name: String, value: String) {
        val lower = name.lowercase(Locale.ROOT)
        if (lower in ignoredHeaders || lower.startsWith("sec-") || value.isBlank()) return
        val site = at("header '${displayKey(name)}'", "header")
        when (lower) {
            "authorization", "proxy-authorization" -> site.scanAuthorization(value)
            "cookie" -> scanCookies(value)
            "referer" -> value.substringAfter('?', "").substringBefore('#').takeIf { it.isNotEmpty() }?.let {
                scanQuery(query = it, label = "Referer parameter", source = "referer")
            }
            else -> if (!site.classifyKeyed(PiiDetectors.normalizeKey(name), value.trim())) {
                site.scanText(value, digitRules = false)
            }
        }
    }

    private fun PiiCollector.Site.scanAuthorization(value: String) {
        val trimmed = value.trim()
        val space = trimmed.indexOf(' ')
        val scheme = if (space > 0) trimmed.substring(0, space) else ""
        val credentials = if (space > 0) trimmed.substring(space + 1).trim() else trimmed
        if (credentials.isEmpty()) return
        if (scheme.equals("Basic", ignoreCase = true)) {
            report(PiiType.CREDENTIALS, "Basic ${PiiDetectors.redactSecret()}")
            return
        }
        // The parser truncates header values, so the real token may be longer than what we see.
        val truncated = value.length >= HttpRequestParser.MAX_HEADER_VALUE_LENGTH
        val redacted = PiiDetectors.redactToken(credentials).let {
            if (truncated) it.replace(" chars)", "+ chars)") else it
        }
        report(PiiType.AUTH_TOKEN, if (scheme.isEmpty()) redacted else "$scheme $redacted")
    }

    private fun PiiCollector.scanCookies(header: String) {
        var fields = 0
        for (pair in header.split(';')) {
            if (isFull || fields++ >= MAX_FIELDS) return
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val name = pair.substring(0, eq).trim()
            val value = pair.substring(eq + 1).trim().removeSurrounding("\"")
            if (name.isEmpty() || value.isEmpty()) continue
            val site = at("cookie '${displayKey(name)}'", "cookie")
            if (isSessionCookie(name) && value.length >= 8 && !value.equals("deleted", ignoreCase = true)) {
                site.report(PiiType.SESSION_COOKIE, "${displayKey(name)}=•••• (${value.length} chars)")
            } else {
                site.scanField(name = name, value = value.urlDecoded(plusAsSpace = false), digitRules = false)
            }
        }
    }

    /** PHPSESSID, JSESSIONID, connect.sid, laravel_session, auth_token, SID, remember_token, … */
    internal fun isSessionCookie(name: String): Boolean {
        val key = PiiDetectors.normalizeKey(name)
        if (key.contains("csrf") || key.contains("xsrf") || key == "amptoken") return false
        return key.contains("sess") || key.endsWith("sid") || key.contains("auth") ||
            key.contains("token") || key.contains("jwt") || key == "remember" || key == "rememberme"
    }

    // ── Body ────────────────────────────────────────────────────────────────

    /** The body as text, or null when it is compressed or binary. */
    private fun bodyText(request: HttpRequestInfo, body: ByteArray, offset: Int, length: Int): String? {
        val encoding = request.header("Content-Encoding")?.trim().orEmpty()
        if (encoding.isNotEmpty() && !encoding.equals("identity", ignoreCase = true)) return null
        val sniffed = minOf(length, TEXT_SNIFF_BYTES)
        var control = 0
        for (i in offset until offset + sniffed) {
            val b = body.u8(i)
            if (b < 0x09 || b in 0x0e..0x1f || b == 0x7f) control++
        }
        if (control * 50 > sniffed) return null // more than 2 % control bytes: binary
        return String(bytes = body, offset = offset, length = length, charset = Charsets.UTF_8)
    }

    private fun PiiCollector.scanBody(request: HttpRequestInfo, text: String) {
        val type = request.contentType?.lowercase(Locale.ROOT).orEmpty()
        val trimmed = text.trimStart()
        val looksLikeJson = trimmed.startsWith("{") || trimmed.startsWith("[")
        when {
            type.startsWith("application/x-www-form-urlencoded") -> scanForm(text)
            type.startsWith("multipart/form-data") -> {
                val boundary = PiiFieldReaders.multipartBoundary(request.contentType.orEmpty())
                if (boundary == null) {
                    at("request body", "body").scanText(text, digitRules = true)
                } else {
                    text.forEachMultipartField(boundary) { name, value ->
                        at("multipart field '${displayKey(name)}'", "multipart")
                            .scanField(name = name, value = value, digitRules = true)
                    }
                }
            }
            type.contains("json") -> scanJson(text)
            (type.isEmpty() || type.startsWith("text/plain")) && looksLikeJson -> scanJson(text)
            type.isEmpty() && looksLikeForm(text) -> scanForm(text)
            else -> at("request body", "body").scanText(text, digitRules = true)
        }
    }

    private fun PiiCollector.scanForm(text: String) {
        text.forEachFormField(MAX_FIELDS) { name, value ->
            at("form field '${displayKey(name)}'", "form").scanField(name = name, value = value, digitRules = true)
        }
    }

    private fun PiiCollector.scanJson(text: String) {
        text.forEachJsonField(MAX_FIELDS) { name, value ->
            if (name == null) {
                at("JSON body", "json").scanText(value, digitRules = true)
            } else {
                at("JSON body field '${displayKey(name)}'", "json")
                    .scanField(name = name, value = value, digitRules = true)
            }
        }
    }

    // ── Shared ──────────────────────────────────────────────────────────────

    /** Key-context rules first, then shape rules over the value. */
    private fun PiiCollector.Site.scanField(name: String, value: String, digitRules: Boolean) {
        if (isFull) return
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return
        if (!classifyKeyed(PiiDetectors.normalizeKey(name), trimmed)) scanText(trimmed, digitRules)
    }

    /** "a=1&b=2" style text without whitespace. */
    private fun looksLikeForm(text: String): Boolean {
        val sample = text.take(256)
        return sample.contains('=') && sample.none { it == ' ' || it == '\n' || it == '<' || it == '{' }
    }

    /** Field names as shown in [PiiFinding.location]: short, printable, never personal data themselves. */
    internal fun displayKey(name: String): String {
        var digitsRun = 0
        for (c in name) {
            digitsRun = if (c in '0'..'9') digitsRun + 1 else 0
            if (c == '@' || digitsRun >= 7) return "…"
        }
        val cleaned = buildString {
            for (c in name.take(MAX_LOCATION_KEY)) append(if (c.code < 0x20 || c == '\'' || c.code == 0x7f) '?' else c)
            if (name.length > MAX_LOCATION_KEY) append('…')
        }
        return cleaned
    }
}
