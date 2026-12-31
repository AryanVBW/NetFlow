package com.netflow.predict.engine.inspect

import com.netflow.predict.engine.dpi.HttpParseResult
import com.netflow.predict.engine.dpi.HttpRequestInfo
import com.netflow.predict.engine.dpi.HttpRequestParser
import com.netflow.predict.engine.dpi.TlsClientHelloInfo
import com.netflow.predict.engine.dpi.TlsClientHelloParser
import com.netflow.predict.engine.dpi.TlsParseResult

/** The stream parsers used by [StreamInspector]; replaceable in tests. */
internal interface StreamParsers {
    fun parseTls(data: ByteArray, offset: Int, length: Int): TlsParseResult
    fun parseHttp(data: ByteArray, offset: Int, length: Int): HttpParseResult

    /** The DPI parsers of `engine/dpi`. */
    object Dpi : StreamParsers {
        override fun parseTls(data: ByteArray, offset: Int, length: Int) = TlsClientHelloParser.parse(data, offset, length)
        override fun parseHttp(data: ByteArray, offset: Int, length: Int) = HttpRequestParser.parse(data, offset, length)
    }
}

/**
 * Watches the client→server byte stream of one TCP connection and reports what it learns:
 * the TLS ClientHello (SNI, ALPN, version, ECH) or, for cleartext HTTP/1.x, every request head
 * plus up to [BODY_CAPTURE] bytes of its body.
 *
 * The inspector only ever sees copies: relaying never waits for it. It buffers at most
 * [HEAD_CAPTURE] bytes while a ClientHello or request head is incomplete, skips request bodies
 * by Content-Length, follows keep-alive requests up to [MAX_REQUESTS], and gives up on chunked
 * bodies (their framing cannot be skipped without parsing every chunk) or anything else it
 * cannot follow. Event-loop only.
 */
internal class StreamInspector(
    private val listener: Listener,
    detectTls: Boolean = true,
    private val parsers: StreamParsers = StreamParsers.Dpi,
) {

    /** Receives inspection results synchronously on the event loop. */
    interface Listener {
        fun onTlsClientHello(info: TlsClientHelloInfo)

        /** [body] holds the first `bodyLength` body bytes (null when the request has none or is chunked). */
        fun onHttpRequest(info: HttpRequestInfo, body: ByteArray?, bodyLength: Int)
    }

    private enum class Mode { DETECT_TLS, HTTP_HEAD, HTTP_BODY, DONE }

    private var mode = if (detectTls) Mode.DETECT_TLS else Mode.HTTP_HEAD
    private var head = ByteArray(INITIAL_BUFFER)
    private var headLength = 0
    private var requests = 0

    private var pendingRequest: HttpRequestInfo? = null
    private var bodyRemaining = 0L
    private var body: ByteArray? = null
    private var bodyCaptured = 0

    val isDone: Boolean get() = mode == Mode.DONE

    /** Feeds `data[offset until offset + length]`, the next bytes the client sent. */
    fun onClientData(data: ByteArray, offset: Int, length: Int) {
        var pos = offset
        val end = offset + length
        while (pos < end && mode != Mode.DONE) {
            if (mode == Mode.HTTP_BODY) {
                pos += consumeBody(data = data, offset = pos, length = end - pos)
                continue
            }
            val n = minOf(end - pos, HEAD_CAPTURE - headLength)
            if (n <= 0) {
                mode = Mode.DONE
                break
            }
            appendHead(data = data, offset = pos, length = n)
            pos += n
            processHead()
        }
        if (mode == Mode.DONE) release()
    }

    // ── Head parsing ─────────────────────────────────────────────────────────

    private fun processHead() {
        while (mode == Mode.DETECT_TLS || mode == Mode.HTTP_HEAD) {
            if (headLength == 0) return
            if (mode == Mode.DETECT_TLS) {
                when (val result = parsers.parseTls(data = head, offset = 0, length = headLength)) {
                    is TlsParseResult.Parsed -> {
                        listener.onTlsClientHello(result.info)
                        mode = Mode.DONE
                        return
                    }
                    TlsParseResult.NeedMoreData -> {
                        if (headLength >= HEAD_CAPTURE) mode = Mode.DONE
                        return
                    }
                    TlsParseResult.NotTls -> mode = Mode.HTTP_HEAD
                }
                continue
            }
            when (val result = parsers.parseHttp(data = head, offset = 0, length = headLength)) {
                is HttpParseResult.Parsed -> onRequestHead(result.info)
                HttpParseResult.NeedMoreData -> {
                    if (headLength >= HEAD_CAPTURE) mode = Mode.DONE
                    return
                }
                HttpParseResult.NotHttp -> {
                    mode = Mode.DONE
                    return
                }
            }
        }
    }

    private fun onRequestHead(info: HttpRequestInfo) {
        requests++
        val consumed = info.headerLength.coerceIn(1, headLength)
        val contentLength = info.contentLength ?: 0L
        when {
            info.isChunked -> {
                listener.onHttpRequest(info = info, body = null, bodyLength = 0)
                mode = Mode.DONE
            }
            contentLength <= 0L -> {
                listener.onHttpRequest(info = info, body = null, bodyLength = 0)
                mode = if (requests >= MAX_REQUESTS) Mode.DONE else Mode.HTTP_HEAD
            }
            else -> {
                pendingRequest = info
                bodyRemaining = contentLength
                bodyCaptured = 0
                mode = Mode.HTTP_BODY
            }
        }
        dropHead(consumed)
        // Bytes already buffered after the head belong to the body (or to the next request).
        if (mode == Mode.HTTP_BODY && headLength > 0) {
            val leftover = headLength
            val used = consumeBody(data = head, offset = 0, length = leftover)
            dropHead(used)
        }
    }

    // ── Body handling ────────────────────────────────────────────────────────

    /** Consumes body bytes; returns how many of the [length] offered bytes belong to the body. */
    private fun consumeBody(data: ByteArray, offset: Int, length: Int): Int {
        val take = minOf(length.toLong(), bodyRemaining).toInt()
        if (pendingRequest != null) {
            val capture = minOf(take, BODY_CAPTURE - bodyCaptured)
            if (capture > 0) {
                val size = minOf(BODY_CAPTURE.toLong(), bodyRemaining + bodyCaptured).toInt()
                val target = body ?: ByteArray(size).also { body = it }
                System.arraycopy(data, offset, target, bodyCaptured, capture)
                bodyCaptured += capture
            }
        }
        bodyRemaining -= take
        // Report as soon as the captured prefix is complete; the rest of a large body is skipped.
        if (pendingRequest != null && (bodyRemaining == 0L || bodyCaptured >= BODY_CAPTURE)) emitPending()
        if (bodyRemaining == 0L) mode = if (requests >= MAX_REQUESTS) Mode.DONE else Mode.HTTP_HEAD
        return take
    }

    private fun emitPending() {
        val request = pendingRequest ?: return
        listener.onHttpRequest(info = request, body = body, bodyLength = bodyCaptured)
        pendingRequest = null
        body = null
        bodyCaptured = 0
    }

    // ── Buffer helpers ───────────────────────────────────────────────────────

    private fun appendHead(data: ByteArray, offset: Int, length: Int) {
        if (headLength + length > head.size) {
            head = head.copyOf(minOf(HEAD_CAPTURE, maxOf(head.size * 2, headLength + length)))
        }
        System.arraycopy(data, offset, head, headLength, length)
        headLength += length
    }

    private fun dropHead(count: Int) {
        val n = minOf(count, headLength)
        if (n <= 0) return
        System.arraycopy(head, n, head, 0, headLength - n)
        headLength -= n
    }

    private fun release() {
        head = EMPTY
        headLength = 0
        body = null
        pendingRequest = null
    }

    companion object {
        /** Maximum bytes buffered while a ClientHello or request head is incomplete. */
        const val HEAD_CAPTURE = 16 * 1024
        /** Maximum request-body bytes handed to the PII scanner. */
        const val BODY_CAPTURE = 16 * 1024
        const val MAX_REQUESTS = 50
        private const val INITIAL_BUFFER = 2048
        private val EMPTY = ByteArray(0)
    }
}
