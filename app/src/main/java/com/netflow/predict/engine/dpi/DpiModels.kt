package com.netflow.predict.engine.dpi

// ═════════════════════════════════════════════════════════════════════════════
//  Deep-packet-inspection result models (shared contract — additive changes only).
//  Parsers live next to this file: TlsClientHelloParser, QuicInitialInspector,
//  HttpRequestParser, SensitiveDataScanner.
// ═════════════════════════════════════════════════════════════════════════════

/** Metadata from a TLS ClientHello (sent in the clear by every TLS 1.2/1.3 and QUIC client). */
data class TlsClientHelloInfo(
    val sni: String?,
    val alpn: List<String>,
    /** Highest version offered (supported_versions extension, else legacy_version): "1.3", "1.2", "1.1", "1.0". */
    val tlsVersion: String?,
    /** encrypted_client_hello extension (0xfe0d) present: [sni] is the outer/public name only. */
    val hasEch: Boolean,
    /** JA4 client fingerprint, or null if it could not be computed. */
    val ja4: String?,
)

sealed interface TlsParseResult {
    data object NotTls : TlsParseResult
    data object NeedMoreData : TlsParseResult
    data class Parsed(val info: TlsClientHelloInfo) : TlsParseResult
}

sealed interface QuicParseResult {
    data object NotQuic : QuicParseResult
    data object NeedMoreData : QuicParseResult
    /** [version] e.g. "v1", "v2", "draft-29". */
    data class Parsed(val version: String, val info: TlsClientHelloInfo) : QuicParseResult
}

data class HttpRequestInfo(
    val method: String,
    /** Request target as sent (origin-form path + query, or absolute-form URL). */
    val target: String,
    /** "HTTP/1.1" or "HTTP/1.0". */
    val version: String,
    val host: String?,
    val userAgent: String?,
    val contentType: String?,
    val contentLength: Long?,
    val isChunked: Boolean,
    /** All header fields in order; values truncated to 512 chars. */
    val headers: List<Pair<String, String>>,
    /** Bytes from the start of the request line through the blank line that ends the header block. */
    val headerLength: Int,
)

sealed interface HttpParseResult {
    data object NotHttp : HttpParseResult
    data object NeedMoreData : HttpParseResult
    data class Parsed(val info: HttpRequestInfo) : HttpParseResult
}

enum class PiiType {
    EMAIL,
    PHONE_NUMBER,
    CARD_NUMBER,
    IMEI,
    ADVERTISING_ID,
    DEVICE_ID,
    LOCATION,
    CREDENTIALS,
    AUTH_TOKEN,
    SESSION_COOKIE,
}

/**
 * One piece of personal data detected in cleartext traffic.
 * [redactedSample] is safe to store and display: it never contains the full value.
 */
data class PiiFinding(
    val type: PiiType,
    /** Where it was found, e.g. "query parameter 'email'", "header 'Authorization'", "JSON body field 'lat'". */
    val location: String,
    val redactedSample: String,
)
