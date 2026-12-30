package com.netflow.predict.engine.dpi

/** Parses TLS ClientHello messages. STUB: replaced by the DPI implementation. */
object TlsClientHelloParser {

    /**
     * Parses the first bytes a client sent on a TCP stream: one or more TLS records carrying a
     * ClientHello that may be split across records and segments.
     */
    fun parse(data: ByteArray, offset: Int, length: Int): TlsParseResult = TlsParseResult.NotTls

    /**
     * Parses a bare handshake message starting at its 4-byte header (msg_type 1 = ClientHello),
     * as reassembled from QUIC CRYPTO frames. [quic] selects the JA4 transport prefix.
     */
    fun parseHandshake(data: ByteArray, offset: Int, length: Int, quic: Boolean): TlsParseResult =
        TlsParseResult.NotTls
}
