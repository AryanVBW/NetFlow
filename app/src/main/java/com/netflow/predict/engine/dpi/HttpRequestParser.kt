package com.netflow.predict.engine.dpi

/** Parses cleartext HTTP/1.x request heads. STUB: replaced by the DPI implementation. */
object HttpRequestParser {
    fun parse(data: ByteArray, offset: Int, length: Int): HttpParseResult = HttpParseResult.NotHttp
}
