package com.netflow.predict.engine.dns

import com.netflow.predict.engine.net.readU16
import com.netflow.predict.engine.net.putInt32
import com.netflow.predict.engine.net.putU16

/**
 * Builds locally generated DNS responses from a client's query: policy blocks, failures and
 * truncation notices. Every builder copies the header and question section of the query,
 * so the client matches the response by ID and question.
 */
internal object DnsResponses {

    /** TTL of synthesized "blocked" answers. */
    const val BLOCKED_TTL = 60

    /**
     * Policy block: A → 0.0.0.0, AAAA → ::, any other type → NXDOMAIN (RFC 8020 semantics for
     * the name). [query] must have parsed successfully; [message] is its parse result.
     * @return the response length written to [out] at [outOffset], or -1 if it does not fit.
     */
    fun blocked(query: ByteArray, queryOffset: Int, message: DnsMessage, out: ByteArray, outOffset: Int): Int {
        val type = message.questions.firstOrNull()?.type ?: return -1
        val addressLength = when (type) {
            DnsType.A -> 4
            DnsType.AAAA -> 16
            else -> 0
        }
        val rcode = if (addressLength > 0) DnsRcode.NOERROR else DnsRcode.NXDOMAIN
        val questionLength = message.questionEnd - queryOffset
        val answerLength = if (addressLength > 0) 12 + addressLength else 0
        if (outOffset + questionLength + answerLength > out.size) return -1
        copyHeaderAndQuestions(
            query = query,
            queryOffset = queryOffset,
            length = questionLength,
            out = out,
            outOffset = outOffset,
            rcode = rcode,
            truncated = false,
        )
        out.putU16(outOffset + 6, if (addressLength > 0) 1 else 0)
        if (addressLength > 0) {
            var p = outOffset + questionLength
            // Name: compression pointer to the first question name at offset 12.
            out.putU16(p, 0xC000 or DnsMessage.HEADER_LENGTH)
            out.putU16(p + 2, type)
            out.putU16(p + 4, message.questions[0].dnsClass)
            out.putInt32(p + 6, BLOCKED_TTL)
            out.putU16(p + 10, addressLength)
            p += 12
            out.fill(0, p, p + addressLength)
        }
        return questionLength + answerLength
    }

    /**
     * Error response ([rcode] e.g. SERVFAIL or FORMERR) or, with [truncated], an empty answer with
     * the TC bit set so the client retries over TCP. When [message] is null (unparseable query)
     * only the 12-byte header is echoed, with no questions.
     */
    fun error(
        query: ByteArray,
        queryOffset: Int,
        queryLength: Int,
        message: DnsMessage?,
        rcode: Int,
        out: ByteArray,
        outOffset: Int,
        truncated: Boolean = false,
    ): Int {
        if (queryLength < DnsMessage.HEADER_LENGTH) return -1
        val questionLength = if (message != null) message.questionEnd - queryOffset else DnsMessage.HEADER_LENGTH
        if (outOffset + questionLength > out.size) return -1
        copyHeaderAndQuestions(
            query = query,
            queryOffset = queryOffset,
            length = questionLength,
            out = out,
            outOffset = outOffset,
            rcode = rcode,
            truncated = truncated,
        )
        if (message == null) out.putU16(outOffset + 4, 0)
        return questionLength
    }

    private fun copyHeaderAndQuestions(
        query: ByteArray,
        queryOffset: Int,
        length: Int,
        out: ByteArray,
        outOffset: Int,
        rcode: Int,
        truncated: Boolean,
    ) {
        System.arraycopy(query, queryOffset, out, outOffset, length)
        val queryFlags = readU16(query, queryOffset + 2)
        // Keep opcode and RD from the query; set QR and RA; clear AA, AD, CD and Z.
        var flags = DnsMessage.FLAG_QR or DnsMessage.FLAG_RA or (queryFlags and (0x7800 or DnsMessage.FLAG_RD))
        if (truncated) flags = flags or DnsMessage.FLAG_TC
        flags = flags or (rcode and 0x0F)
        out.putU16(outOffset + 2, flags)
        out.putU16(outOffset + 6, 0)
        out.putU16(outOffset + 8, 0)
        out.putU16(outOffset + 10, 0)
    }
}
