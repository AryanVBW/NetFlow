package com.netflow.predict.engine.net

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/** Text conversion for raw IP addresses without going through [InetAddress] on the hot path. */
internal object InetText {

    /** Formats 4 bytes as dotted quad or 16 bytes in RFC 5952 canonical form. */
    fun format(data: ByteArray, offset: Int, length: Int): String = when (length) {
        4 -> formatV4(data, offset)
        16 -> formatV6(data, offset)
        else -> ""
    }

    fun format(address: ByteArray): String = format(data = address, offset = 0, length = address.size)

    /**
     * Parses an IPv4 or IPv6 literal (no DNS lookup is ever made) into 4 or 16 bytes,
     * or returns null when [text] is not an IP literal.
     */
    fun parseLiteral(text: String): ByteArray? {
        val trimmed = text.trim().removePrefix("[").removeSuffix("]")
        if (trimmed.isEmpty()) return null
        val looksNumeric = trimmed.all { it.isDigit() || it == '.' || it == ':' || it in 'a'..'f' || it in 'A'..'F' }
        if (!looksNumeric || (!trimmed.contains(':') && trimmed.count { it == '.' } != 3)) return null
        return try {
            when (val address = InetAddress.getByName(trimmed)) {
                is Inet4Address -> address.address
                is Inet6Address -> address.address
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun formatV4(data: ByteArray, offset: Int): String {
        val sb = StringBuilder(15)
        for (i in 0 until 4) {
            if (i > 0) sb.append('.')
            sb.append(data[offset + i].toInt() and 0xFF)
        }
        return sb.toString()
    }

    private fun formatV6(data: ByteArray, offset: Int): String {
        val groups = IntArray(8) { readU16(data, offset + it * 2) }
        // IPv4-mapped addresses use mixed notation (RFC 5952 §5).
        if (groups[0] == 0 && groups[1] == 0 && groups[2] == 0 && groups[3] == 0 && groups[4] == 0 &&
            groups[5] == 0xFFFF
        ) {
            return "::ffff:" + formatV4(data, offset + 12)
        }
        var bestStart = -1
        var bestLength = 0
        var runStart = -1
        for (i in 0..8) {
            if (i < 8 && groups[i] == 0) {
                if (runStart < 0) runStart = i
            } else if (runStart >= 0) {
                val runLength = i - runStart
                if (runLength > bestLength && runLength >= 2) {
                    bestStart = runStart
                    bestLength = runLength
                }
                runStart = -1
            }
        }
        val sb = StringBuilder(39)
        var i = 0
        while (i < 8) {
            if (i == bestStart) {
                sb.append("::")
                i += bestLength
                continue
            }
            if (sb.isNotEmpty() && sb[sb.length - 1] != ':') sb.append(':')
            sb.append(Integer.toHexString(groups[i]))
            i++
        }
        return sb.toString()
    }
}
