package com.netflow.predict.engine.inspect

/**
 * Normalises an HTTP `Host` header value to a bare lower-case hostname: strips the optional
 * `:port`, the brackets of an IPv6 literal and a trailing dot. Returns null for empty values.
 */
internal fun hostWithoutPort(host: String): String? {
    var h = host.trim()
    if (h.startsWith("[")) {
        val close = h.indexOf(']')
        h = if (close > 0) h.substring(1, close) else h.substring(1)
    } else {
        val colon = h.lastIndexOf(':')
        // A single colon separates the port; several colons mean an unbracketed IPv6 literal.
        if (colon >= 0 && h.indexOf(':') == colon) h = h.substring(0, colon)
    }
    h = h.trimEnd('.').lowercase()
    return h.ifEmpty { null }
}
