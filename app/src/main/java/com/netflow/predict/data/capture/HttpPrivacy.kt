package com.netflow.predict.data.capture

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.netflow.predict.engine.dpi.PiiFinding
import com.netflow.predict.engine.dpi.PiiType

// ═════════════════════════════════════════════════════════════════════════════
//  Privacy helpers for cleartext HTTP requests: what NetFlow stores about a request
//  must never contain the personal data it detected.
// ═════════════════════════════════════════════════════════════════════════════

/**
 * Masks the parts of an HTTP request target that commonly carry personal data before it is
 * stored: every query value, and path segments that look like e-mail addresses, long numbers,
 * UUIDs or tokens. Parameter names and ordinary path segments are kept so the request stays
 * recognisable (`/collect?email=•••&lat=•••`).
 */
object HttpPathRedactor {
    const val MASK = "•••"
    private const val MAX_LENGTH = 2_048
    private const val MAX_NAME_LENGTH = 64
    private const val TOKEN_LENGTH = 32

    fun redact(target: String): String {
        val withoutFragment = target.substringBefore('#')
        val origin = stripAbsoluteForm(withoutFragment)
        val path = origin.substringBefore('?')
        val query = if (origin.contains('?')) origin.substringAfter('?') else null
        val out = StringBuilder(origin.length.coerceAtMost(MAX_LENGTH))
        path.split('/').forEachIndexed { i, segment ->
            if (i > 0) out.append('/')
            out.append(if (looksPersonal(segment)) MASK else segment)
        }
        if (query != null) {
            out.append('?')
            query.split('&').forEachIndexed { i, param ->
                if (i > 0) out.append('&')
                val eq = param.indexOf('=')
                when {
                    eq < 0 -> out.append(if (looksPersonal(param)) MASK else param.take(MAX_NAME_LENGTH))
                    else -> {
                        out.append(param.substring(0, eq).take(MAX_NAME_LENGTH)).append('=')
                        if (eq < param.length - 1) out.append(MASK)
                    }
                }
            }
        }
        return if (out.length > MAX_LENGTH) out.substring(0, MAX_LENGTH) else out.toString()
    }

    /** "http://host:80/a?b" → "/a?b"; origin-form, "*" and authority-form targets are returned as is. */
    private fun stripAbsoluteForm(target: String): String {
        val schemeEnd = target.indexOf("://")
        if (schemeEnd <= 0 || target.substring(0, schemeEnd).any { !it.isLetter() }) return target
        val pathStart = target.indexOf('/', startIndex = schemeEnd + 3)
        val queryStart = target.indexOf('?', startIndex = schemeEnd + 3)
        return when {
            pathStart >= 0 && (queryStart < 0 || pathStart < queryStart) -> target.substring(pathStart)
            queryStart >= 0 -> "/" + target.substring(queryStart)
            else -> "/"
        }
    }

    private fun looksPersonal(segment: String): Boolean {
        if (segment.isEmpty()) return false
        val decoded = segment.replace("%40", "@", ignoreCase = true)
        if ('@' in decoded) return true
        var digitRun = 0
        for (c in decoded) {
            digitRun = if (c.isDigit()) digitRun + 1 else 0
            if (digitRun >= 7) return true
        }
        if (UUID.matches(decoded)) return true
        return looksLikeToken(decoded)
    }

    /** Long random-looking strings (hex digests, base64 tokens); readable slugs are kept. */
    private fun looksLikeToken(value: String): Boolean {
        if (value.length < TOKEN_LENGTH || !value.all { it.isLetterOrDigit() || it in "-_.=+" }) return false
        val digits = value.count { it.isDigit() }
        val letters = value.count { it.isLetter() }
        val dashes = value.count { it == '-' }
        return letters > 0 && digits * 8 >= value.length && dashes <= 4
    }

    private val UUID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
}

/** A stored, already-redacted finding. [type] is null for types unknown to this app version. */
data class StoredFinding(
    val type: PiiType?,
    val location: String,
    val sample: String,
)

/** JSON encoding of redacted findings for `http_requests.findings` (no reflection, so R8-safe). */
object PiiFindingCodec {
    private const val MAX_FIELD_LENGTH = 200

    fun encode(findings: List<PiiFinding>): String {
        if (findings.isEmpty()) return "[]"
        val array = JsonArray(findings.size)
        findings.forEach { finding ->
            array.add(
                JsonObject().apply {
                    addProperty("type", finding.type.name)
                    addProperty("location", finding.location.take(MAX_FIELD_LENGTH))
                    addProperty("sample", finding.redactedSample.take(MAX_FIELD_LENGTH))
                }
            )
        }
        return array.toString()
    }

    fun decode(json: String?): List<StoredFinding> {
        if (json.isNullOrEmpty() || json == "[]") return emptyList()
        return try {
            JsonParser.parseString(json).asJsonArray.mapNotNull { element ->
                val obj = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                val typeName = obj.get("type")?.takeIf { it.isJsonPrimitive }?.asString
                StoredFinding(
                    type = PiiType.entries.firstOrNull { it.name == typeName },
                    location = obj.get("location")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty(),
                    sample = obj.get("sample")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty(),
                )
            }
        } catch (_: RuntimeException) {
            emptyList()
        }
    }
}
