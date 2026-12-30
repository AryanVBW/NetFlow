package com.netflow.predict.engine.dpi

/**
 * Decrypts QUIC Initial packets (RFC 9001 §5) to read the TLS ClientHello they carry.
 * Stateful: create one per UDP flow and feed client→server datagrams until it returns
 * [QuicParseResult.Parsed] or [QuicParseResult.NotQuic]. Not thread-safe.
 * STUB: replaced by the DPI implementation.
 */
class QuicInitialInspector {
    fun inspect(datagram: ByteArray, offset: Int, length: Int): QuicParseResult = QuicParseResult.NotQuic
}
