package com.netflow.predict.engine.dns

import com.netflow.predict.engine.net.InetText
import com.netflow.predict.engine.net.readInt
import com.netflow.predict.engine.net.readU16

/**
 * Defensive DNS wire-format parser (RFC 1035 §4). Never throws on hostile input:
 *
 * - names follow compression pointers only backwards (to a strictly earlier offset), with a
 *   hop limit, so pointer loops are impossible; total name length is capped at 255 bytes;
 * - section counts are bounded ([MAX_RECORDS_PER_SECTION]) and every read is bounds-checked;
 * - a record that does not fit ends parsing of the remaining records but keeps the header,
 *   the questions and the records read so far (truncated UDP answers stay useful).
 */
internal object DnsParser {

    private const val MAX_RECORDS_PER_SECTION = 256
    private const val MAX_NAME_LENGTH = 255
    private const val MAX_POINTER_HOPS = 64
    private const val MAX_TEXT_LENGTH = 512

    /** Parses `data[offset until offset + length]`, or returns null if the header or questions are malformed. */
    fun parse(data: ByteArray, offset: Int, length: Int): DnsMessage? {
        if (offset < 0 || length < DnsMessage.HEADER_LENGTH || offset + length > data.size) return null
        val end = offset + length
        val id = readU16(data, offset)
        val flags = readU16(data, offset + 2)
        val qdCount = readU16(data, offset + 4)
        val anCount = readU16(data, offset + 6)
        val nsCount = readU16(data, offset + 8)
        val arCount = readU16(data, offset + 10)
        if (qdCount > MAX_RECORDS_PER_SECTION) return null

        val cursor = Cursor(data = data, messageStart = offset, messageEnd = end, end = end, pos = offset + DnsMessage.HEADER_LENGTH)
        val questions = ArrayList<DnsQuestion>(qdCount)
        repeat(qdCount) {
            val name = readName(cursor) ?: return null
            if (cursor.pos + 4 > end) return null
            questions.add(DnsQuestion(name = name, type = readU16(data, cursor.pos), dnsClass = readU16(data, cursor.pos + 2)))
            cursor.pos += 4
        }
        val questionEnd = cursor.pos
        val answers = ArrayList<DnsRecord>(minOf(anCount, 16))
        val authorities = ArrayList<DnsRecord>(minOf(nsCount, 4))
        val additionals = ArrayList<DnsRecord>(minOf(arCount, 4))
        // Stops at the first record that does not fit; the records read so far are kept.
        if (readRecords(cursor = cursor, count = anCount, out = answers) &&
            readRecords(cursor = cursor, count = nsCount, out = authorities)
        ) {
            readRecords(cursor = cursor, count = arCount, out = additionals)
        }
        return DnsMessage(
            id = id,
            flags = flags,
            questions = questions,
            answers = answers,
            authorities = authorities,
            additionals = additionals,
            questionEnd = questionEnd,
        )
    }

    // ── Records ──────────────────────────────────────────────────────────────

    /** Read position within a message; [end] bounds in-place reads, [messageEnd] bounds pointer targets. */
    private class Cursor(val data: ByteArray, val messageStart: Int, val messageEnd: Int, val end: Int, var pos: Int)

    private fun readRecords(cursor: Cursor, count: Int, out: MutableList<DnsRecord>): Boolean {
        val limit = minOf(count, MAX_RECORDS_PER_SECTION)
        for (i in 0 until limit) {
            val record = readRecord(cursor) ?: return false
            out.add(record)
        }
        return count <= MAX_RECORDS_PER_SECTION
    }

    private fun readRecord(cursor: Cursor): DnsRecord? {
        val data = cursor.data
        val name = readName(cursor) ?: return null
        if (cursor.pos + 10 > cursor.end) return null
        val type = readU16(data, cursor.pos)
        val dnsClass = readU16(data, cursor.pos + 2)
        val rawTtl = readInt(data, cursor.pos + 4).toLong() and 0xFFFFFFFFL
        val ttl = if (rawTtl and 0x80000000L != 0L) 0L else rawTtl
        val rdLength = readU16(data, cursor.pos + 8)
        val rdStart = cursor.pos + 10
        val rdEnd = rdStart + rdLength
        if (rdEnd > cursor.end) return null
        cursor.pos = rdEnd
        return decodeRdata(
            cursor = cursor,
            name = name,
            type = type,
            dnsClass = dnsClass,
            ttl = ttl,
            rdStart = rdStart,
            rdEnd = rdEnd,
        )
    }

    private fun decodeRdata(
        cursor: Cursor,
        name: String,
        type: Int,
        dnsClass: Int,
        ttl: Long,
        rdStart: Int,
        rdEnd: Int,
    ): DnsRecord {
        val data = cursor.data
        val rdLength = rdEnd - rdStart
        fun record(text: String, address: ByteArray? = null, target: String? = null, svcb: SvcbData? = null) =
            DnsRecord(
                name = name,
                type = type,
                dnsClass = dnsClass,
                ttl = ttl,
                text = text,
                address = address,
                target = target,
                svcb = svcb,
            )
        fun generic() = record(genericText(data = data, start = rdStart, length = rdLength))
        return when (type) {
            DnsType.A, DnsType.AAAA -> {
                val expected = if (type == DnsType.A) 4 else 16
                if (rdLength != expected) {
                    generic()
                } else {
                    val address = data.copyOfRange(rdStart, rdEnd)
                    record(InetText.format(address), address = address)
                }
            }
            DnsType.CNAME, DnsType.PTR, DnsType.NS -> {
                val target = readNameAt(cursor = cursor, start = rdStart, end = rdEnd)
                if (target == null) generic() else record(target, target = target)
            }
            DnsType.MX -> {
                val target = if (rdLength >= 3) readNameAt(cursor = cursor, start = rdStart + 2, end = rdEnd) else null
                if (target == null) generic() else record("${readU16(data, rdStart)} $target", target = target)
            }
            DnsType.SRV -> {
                val target = if (rdLength >= 7) readNameAt(cursor = cursor, start = rdStart + 6, end = rdEnd) else null
                if (target == null) {
                    generic()
                } else {
                    record("${readU16(data, rdStart)} ${readU16(data, rdStart + 2)} ${readU16(data, rdStart + 4)} $target", target = target)
                }
            }
            DnsType.TXT -> txtText(data = data, start = rdStart, end = rdEnd)?.let { record(it) } ?: generic()
            DnsType.SOA -> soaText(cursor = cursor, start = rdStart, end = rdEnd)?.let { record(it) } ?: generic()
            DnsType.SVCB, DnsType.HTTPS -> {
                val svcb = readSvcb(cursor = cursor, start = rdStart, end = rdEnd)
                if (svcb == null) generic() else record(svcbText(svcb), target = svcb.target, svcb = svcb)
            }
            else -> generic()
        }
    }

    private fun readSvcb(cursor: Cursor, start: Int, end: Int): SvcbData? {
        val data = cursor.data
        if (end - start < 3) return null
        val priority = readU16(data, start)
        val probe = Cursor(data = data, messageStart = cursor.messageStart, messageEnd = cursor.messageEnd, end = end, pos = start + 2)
        val target = readName(probe) ?: return null
        var pos = probe.pos
        val alpn = ArrayList<String>(2)
        val ipv4 = ArrayList<ByteArray>(0)
        val ipv6 = ArrayList<ByteArray>(0)
        var port: Int? = null
        var hasEch = false
        while (pos + 4 <= end) {
            val key = readU16(data, pos)
            val length = readU16(data, pos + 2)
            val valueStart = pos + 4
            val valueEnd = valueStart + length
            if (valueEnd > end) return null
            when (key) {
                SVC_ALPN -> {
                    var p = valueStart
                    while (p < valueEnd) {
                        val l = data[p].toInt() and 0xFF
                        if (l == 0 || p + 1 + l > valueEnd) break
                        alpn.add(String(data, p + 1, l, Charsets.ISO_8859_1))
                        p += 1 + l
                    }
                }
                SVC_PORT -> if (length == 2) port = readU16(data, valueStart)
                SVC_IPV4_HINT -> {
                    var p = valueStart
                    while (p + 4 <= valueEnd) {
                        ipv4.add(data.copyOfRange(p, p + 4))
                        p += 4
                    }
                }
                SVC_ECH -> hasEch = true
                SVC_IPV6_HINT -> {
                    var p = valueStart
                    while (p + 16 <= valueEnd) {
                        ipv6.add(data.copyOfRange(p, p + 16))
                        p += 16
                    }
                }
            }
            pos = valueEnd
        }
        return SvcbData(
            priority = priority,
            target = target,
            alpn = alpn,
            port = port,
            ipv4Hints = ipv4,
            ipv6Hints = ipv6,
            hasEch = hasEch,
        )
    }

    private fun svcbText(svcb: SvcbData): String {
        val sb = StringBuilder()
        sb.append(svcb.priority).append(' ').append(svcb.target.ifEmpty { "." })
        if (svcb.alpn.isNotEmpty()) sb.append(" alpn=").append(svcb.alpn.joinToString(","))
        svcb.port?.let { sb.append(" port=").append(it) }
        if (svcb.ipv4Hints.isNotEmpty()) sb.append(" ipv4hint=").append(svcb.ipv4Hints.joinToString(",") { InetText.format(it) })
        if (svcb.hasEch) sb.append(" ech")
        if (svcb.ipv6Hints.isNotEmpty()) sb.append(" ipv6hint=").append(svcb.ipv6Hints.joinToString(",") { InetText.format(it) })
        return sb.toString()
    }

    private fun txtText(data: ByteArray, start: Int, end: Int): String? {
        val sb = StringBuilder()
        var pos = start
        while (pos < end) {
            val l = data[pos].toInt() and 0xFF
            if (pos + 1 + l > end) return null
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append('"')
            for (i in pos + 1 until pos + 1 + l) {
                if (sb.length >= MAX_TEXT_LENGTH) break
                val c = data[i].toInt() and 0xFF
                when {
                    c == '"'.code || c == '\\'.code -> sb.append('\\').append(c.toChar())
                    c in 0x20..0x7E -> sb.append(c.toChar())
                    else -> appendDecimalEscape(sb, c)
                }
            }
            sb.append('"')
            if (sb.length >= MAX_TEXT_LENGTH) break
            pos += 1 + l
        }
        return sb.toString()
    }

    private fun soaText(cursor: Cursor, start: Int, end: Int): String? {
        val probe = Cursor(data = cursor.data, messageStart = cursor.messageStart, messageEnd = cursor.messageEnd, end = end, pos = start)
        val mname = readName(probe) ?: return null
        val rname = readName(probe) ?: return null
        if (probe.pos + 20 > end) return null
        val d = cursor.data
        val p = probe.pos
        fun u32(o: Int) = readInt(d, o).toLong() and 0xFFFFFFFFL
        return "${mname.ifEmpty { "." }} ${rname.ifEmpty { "." }} ${u32(p)} ${u32(p + 4)} ${u32(p + 8)} ${u32(p + 12)} ${u32(p + 16)}"
    }

    private fun genericText(data: ByteArray, start: Int, length: Int): String {
        val shown = minOf(length, 64)
        val sb = StringBuilder(8 + shown * 2)
        sb.append("\\# ").append(length)
        if (length > 0) sb.append(' ')
        for (i in start until start + shown) {
            val v = data[i].toInt() and 0xFF
            sb.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
        }
        if (shown < length) sb.append('…')
        return sb.toString()
    }

    // ── Names ────────────────────────────────────────────────────────────────

    private fun readNameAt(cursor: Cursor, start: Int, end: Int): String? =
        readName(Cursor(data = cursor.data, messageStart = cursor.messageStart, messageEnd = cursor.messageEnd, end = end, pos = start))

    /**
     * Reads a (possibly compressed) name at [Cursor.pos] and advances the cursor past it.
     * Compression pointers may reach anywhere earlier in the message (even before the
     * cursor's own [Cursor.end] limit, as RDATA names may point into earlier records).
     */
    private fun readName(cursor: Cursor): String? {
        val data = cursor.data
        var pos = cursor.pos
        var limit = cursor.end
        var resumeAt = -1
        var hops = 0
        var wireLength = 1
        val sb = StringBuilder(32)
        while (true) {
            if (pos >= limit) return null
            val length = data[pos].toInt() and 0xFF
            when (length and 0xC0) {
                0x00 -> {
                    if (length == 0) {
                        cursor.pos = if (resumeAt >= 0) resumeAt else pos + 1
                        return sb.toString()
                    }
                    if (pos + 1 + length > limit) return null
                    wireLength += length + 1
                    if (wireLength > MAX_NAME_LENGTH) return null
                    if (sb.isNotEmpty()) sb.append('.')
                    appendLabel(sb = sb, data = data, start = pos + 1, length = length)
                    pos += 1 + length
                }
                0xC0 -> {
                    if (pos + 1 >= limit) return null
                    val target = cursor.messageStart + (((length and 0x3F) shl 8) or (data[pos + 1].toInt() and 0xFF))
                    if (target >= pos || ++hops > MAX_POINTER_HOPS) return null
                    if (resumeAt < 0) resumeAt = pos + 2
                    pos = target
                    // Pointed-to names lie earlier in the message, inside its overall bounds.
                    limit = cursor.messageEnd
                }
                else -> return null
            }
        }
    }

    private fun appendLabel(sb: StringBuilder, data: ByteArray, start: Int, length: Int) {
        for (i in start until start + length) {
            val c = data[i].toInt() and 0xFF
            when {
                c in 'A'.code..'Z'.code -> sb.append((c + 32).toChar())
                c == '.'.code || c == '\\'.code -> sb.append('\\').append(c.toChar())
                c in 0x21..0x7E -> sb.append(c.toChar())
                else -> appendDecimalEscape(sb, c)
            }
        }
    }

    private fun appendDecimalEscape(sb: StringBuilder, value: Int) {
        sb.append('\\')
        if (value < 100) sb.append('0')
        if (value < 10) sb.append('0')
        sb.append(value)
    }

    private const val SVC_ALPN = 1
    private const val SVC_PORT = 3
    private const val SVC_IPV4_HINT = 4
    private const val SVC_ECH = 5
    private const val SVC_IPV6_HINT = 6
    private val HEX = "0123456789abcdef".toCharArray()
}
