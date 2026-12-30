package com.netflow.predict.engine.dpi

/** Detects personal data in cleartext HTTP requests. STUB: replaced by the DPI implementation. */
object SensitiveDataScanner {
    /**
     * Scans the request target, headers and up to the first 16 KB of [body] (may be null).
     * Returned samples are always redacted.
     */
    fun scan(request: HttpRequestInfo, body: ByteArray?, bodyOffset: Int, bodyLength: Int): List<PiiFinding> =
        emptyList()
}
