package com.netflow.predict.engine.dpi

// ═════════════════════════════════════════════════════════════════════════════
//  Tolerant, bounded readers that turn URLs and request bodies into
//  (field name, value) pairs for SensitiveDataScanner: percent-decoding,
//  form-urlencoded pairs, a streaming JSON walker and multipart/form-data.
//  None of them throw on malformed input; each stops at its field limit.
// ═════════════════════════════════════════════════════════════════════════════

internal object PiiFieldReaders {

    /** Longest decoded value handed to the detectors. */
    const val MAX_VALUE_LENGTH = 2_048

    private const val MAX_KEY_LENGTH = 128
    private const val MAX_JSON_DEPTH = 64
    private const val MAX_MULTIPART_PARTS = 64
    private const val MAX_BOUNDARY_LENGTH = 70

    // ── Percent-decoding ────────────────────────────────────────────────────

    /**
     * Decodes %XX escapes (and '+' as space when [plusAsSpace]) as UTF-8, keeping invalid escapes
     * literally. Reads at most [maxLength] characters of the input.
     */
    fun String.urlDecoded(plusAsSpace: Boolean, maxLength: Int = MAX_VALUE_LENGTH): String {
        val limit = minOf(length, maxLength)
        if (indexOf('%') < 0 && (!plusAsSpace || indexOf('+') < 0)) return substring(0, limit)
        val bytes = ByteArray(limit * 3)
        var n = 0
        var i = 0
        while (i < limit) {
            val c = this[i]
            if (c == '%' && i + 2 < length && hexValue(this[i + 1]) >= 0 && hexValue(this[i + 2]) >= 0) {
                bytes[n++] = ((hexValue(this[i + 1]) shl 4) or hexValue(this[i + 2])).toByte()
                i += 3
                continue
            }
            when {
                c == '+' && plusAsSpace -> bytes[n++] = ' '.code.toByte()
                c.code < 0x80 -> bytes[n++] = c.code.toByte()
                else -> {
                    val encoded = c.toString().toByteArray(Charsets.UTF_8)
                    System.arraycopy(encoded, 0, bytes, n, encoded.size)
                    n += encoded.size
                }
            }
            i++
        }
        return String(bytes = bytes, offset = 0, length = n, charset = Charsets.UTF_8)
    }

    private fun hexValue(c: Char): Int = Character.digit(c, 16)

    // ── application/x-www-form-urlencoded (also URL query strings) ──────────

    /** Calls [onField] for every `name=value` pair (both decoded); stops after [maxFields]. */
    fun String.forEachFormField(maxFields: Int, onField: (name: String, value: String) -> Unit) {
        var start = 0
        var fields = 0
        while (start < length && fields < maxFields) {
            var end = indexOf('&', start)
            if (end < 0) end = length
            val eq = indexOf('=', start)
            if (eq in (start + 1) until end) {
                val name = substring(start, eq).urlDecoded(plusAsSpace = true, maxLength = MAX_KEY_LENGTH)
                val rawValue = substring(eq + 1, minOf(end, eq + 1 + MAX_VALUE_LENGTH * 3))
                onField(name, rawValue.urlDecoded(plusAsSpace = true))
                fields++
            }
            start = end + 1
        }
    }

    // ── JSON ────────────────────────────────────────────────────────────────

    /**
     * Streams through JSON (tolerating truncation and syntax errors) and calls [onField] for
     * every string or number with the nearest enclosing object key; values inside arrays use the
     * array's key. A two-number array is also reported as "a,b" so coordinate pairs are seen.
     */
    fun String.forEachJsonField(maxFields: Int, onField: (name: String?, value: String) -> Unit) {
        JsonWalker(text = this, maxFields = maxFields, onField = onField).walk()
    }

    private class JsonWalker(
        private val text: String,
        private val maxFields: Int,
        private val onField: (name: String?, value: String) -> Unit,
    ) {
        private val keys = arrayOfNulls<String>(MAX_JSON_DEPTH)
        private val objects = BooleanArray(MAX_JSON_DEPTH)
        private val numberCounts = IntArray(MAX_JSON_DEPTH)
        private val firstNumbers = arrayOfNulls<String>(MAX_JSON_DEPTH * 2)
        private val string = StringBuilder()
        private var depth = -1
        private var pendingKey: String? = null
        private var expectKey = false
        private var fields = 0

        fun walk() {
            var i = 0
            while (i < text.length && fields < maxFields) {
                val c = text[i]
                i = when {
                    c == '{' || c == '[' -> if (open(isObject = c == '{')) i + 1 else return
                    c == '}' || c == ']' -> close(i)
                    c == ',' -> {
                        expectKey = depth >= 0 && objects[depth]
                        i + 1
                    }
                    c == ':' -> {
                        expectKey = false
                        i + 1
                    }
                    c == '"' -> readStringToken(i + 1)
                    c == '-' || c in '0'..'9' -> readNumber(i)
                    else -> i + 1
                }
            }
        }

        private fun currentKey(): String? = when {
            depth < 0 -> null
            objects[depth] -> pendingKey
            else -> keys[depth]
        }

        private fun open(isObject: Boolean): Boolean {
            if (depth + 1 >= MAX_JSON_DEPTH) return false
            val key = currentKey()
            depth++
            keys[depth] = key
            objects[depth] = isObject
            numberCounts[depth] = 0
            expectKey = isObject
            pendingKey = null
            return true
        }

        private fun close(i: Int): Int {
            if (depth >= 0) {
                if (!objects[depth] && numberCounts[depth] == 2 && fields < maxFields) {
                    fields++
                    onField(keys[depth], "${firstNumbers[depth * 2]},${firstNumbers[depth * 2 + 1]}")
                }
                depth--
            }
            expectKey = false
            return i + 1
        }

        private fun readStringToken(start: Int): Int {
            val next = readJsonString(start)
            val value = string.toString()
            if (expectKey) {
                pendingKey = value
                expectKey = false
            } else {
                emit(value, isNumber = false)
            }
            return next
        }

        private fun readNumber(start: Int): Int {
            var e = start + 1
            while (e < text.length && e - start < 64 && (text[e] in '0'..'9' || text[e] in ".eE+-")) e++
            emit(text.substring(start, e), isNumber = true)
            return e
        }

        private fun emit(value: String, isNumber: Boolean) {
            if (fields >= maxFields) return
            fields++
            onField(currentKey(), value)
            if (isNumber && depth >= 0 && !objects[depth]) {
                if (numberCounts[depth] < 2) firstNumbers[depth * 2 + numberCounts[depth]] = value
                numberCounts[depth]++
            }
        }

        /** Reads a string body (from just after its opening quote) into [string]; returns the index after it. */
        private fun readJsonString(start: Int): Int {
            string.setLength(0)
            var i = start
            while (i < text.length) {
                val c = text[i]
                if (c == '"') return i + 1
                if (c == '\\' && i + 1 < text.length) {
                    val escape = text[i + 1]
                    if (escape == 'u') {
                        val code = if (i + 5 < text.length) text.substring(i + 2, i + 6).toIntOrNull(16) else null
                        if (code != null) {
                            append(code.toChar())
                            i += 6
                            continue
                        }
                    }
                    append(unescape(escape))
                    i += 2
                    continue
                }
                append(c)
                i++
            }
            return i
        }

        private fun unescape(escape: Char): Char = when (escape) {
            'n' -> '\n'
            't' -> '\t'
            'r' -> '\r'
            'b' -> '\b'
            'f' -> '\u000c'
            else -> escape
        }

        private fun append(c: Char) {
            if (string.length < MAX_VALUE_LENGTH) string.append(c)
        }
    }

    // ── multipart/form-data ─────────────────────────────────────────────────

    /** The boundary parameter of a multipart Content-Type, or null. */
    fun multipartBoundary(contentType: String): String? {
        val index = contentType.indexOf("boundary=", ignoreCase = true)
        if (index < 0) return null
        val raw = contentType.substring(index + 9).substringBefore(';').trim().removeSurrounding("\"")
        return raw.takeIf { it.isNotEmpty() && it.length <= MAX_BOUNDARY_LENGTH }
    }

    /** Calls [onField] for each text part (parts with a filename are skipped). */
    fun String.forEachMultipartField(boundary: String, onField: (name: String, value: String) -> Unit) {
        val delimiter = "--$boundary"
        var pos = indexOf(delimiter)
        var parts = 0
        while (pos >= 0 && parts < MAX_MULTIPART_PARTS) {
            val headerStart = pos + delimiter.length
            if (startsWith("--", headerStart)) return
            val crlfBlank = indexOf("\r\n\r\n", headerStart)
            val blank = if (crlfBlank >= 0) crlfBlank else indexOf("\n\n", headerStart)
            if (blank < 0) return
            val bodyStart = blank + if (crlfBlank >= 0) 4 else 2
            val next = indexOf(delimiter, bodyStart)
            val bodyEnd = trimLineBreakBefore(if (next < 0) length else next)
            val disposition = substring(headerStart, blank).lineSequence()
                .firstOrNull { it.trim().startsWith("content-disposition", ignoreCase = true) }
            if (disposition != null && bodyEnd >= bodyStart && parameter(disposition, "filename") == null) {
                parameter(disposition, "name")?.let { name ->
                    onField(name, substring(bodyStart, minOf(bodyEnd, bodyStart + MAX_VALUE_LENGTH)))
                }
            }
            parts++
            pos = next
        }
    }

    /** [end] moved before the CRLF (or LF) that precedes a multipart delimiter. */
    private fun String.trimLineBreakBefore(end: Int): Int = when {
        end >= 2 && startsWith("\r\n", end - 2) -> end - 2
        end >= 1 && this[end - 1] == '\n' -> end - 1
        else -> end
    }

    /** Value of `param="..."` (or unquoted) inside a header line. */
    private fun parameter(line: String, param: String): String? {
        var from = 0
        while (true) {
            val index = line.indexOf(string = "$param=", startIndex = from, ignoreCase = true)
            if (index < 0) return null
            val before = if (index > 0) line[index - 1] else ';'
            if (before == ';' || before == ' ' || before == '\t') {
                val rest = line.substring(index + param.length + 1)
                return if (rest.startsWith("\"")) {
                    rest.substring(1).substringBefore('"')
                } else {
                    rest.substringBefore(';').trim()
                }
            }
            from = index + 1
        }
    }
}
