package com.netflow.predict.engine.dpi

// ═════════════════════════════════════════════════════════════════════════════
//  Small byte-level helpers shared by the DPI parsers. Callers bounds-check
//  before reading; nothing here allocates except the hex encoders.
// ═════════════════════════════════════════════════════════════════════════════

internal const val HEX_DIGITS = "0123456789abcdef"

/** True when `[offset, offset + length)` lies inside this array; guards every public parser entry point. */
internal fun ByteArray.hasRange(offset: Int, length: Int): Boolean =
    offset >= 0 && length >= 0 && offset <= size - length

internal fun ByteArray.u8(index: Int): Int = this[index].toInt() and 0xff

internal fun ByteArray.u16(index: Int): Int = (u8(index) shl 8) or u8(index + 1)

internal fun ByteArray.u24(index: Int): Int = (u8(index) shl 16) or (u8(index + 1) shl 8) or u8(index + 2)

internal fun ByteArray.u32(index: Int): Long =
    (u8(index).toLong() shl 24) or (u8(index + 1).toLong() shl 16) or
        (u8(index + 2).toLong() shl 8) or u8(index + 3).toLong()

/** GREASE values (RFC 8701): 0x0a0a, 0x1a1a, … 0xfafa. */
internal fun isGrease(value: Int): Boolean =
    (value and 0x0f0f) == 0x0a0a && (value ushr 8) == (value and 0xff)

/** Lower-case hex of `this[offset until offset + length]`. */
internal fun ByteArray.toHex(offset: Int, length: Int): String {
    val chars = CharArray(length * 2)
    for (i in 0 until length) {
        val b = u8(offset + i)
        chars[i * 2] = HEX_DIGITS[b ushr 4]
        chars[i * 2 + 1] = HEX_DIGITS[b and 0x0f]
    }
    return String(chars)
}

/** Decodes an even-length hex string (no separators). */
internal fun hexToBytes(hex: String): ByteArray {
    val out = ByteArray(hex.length / 2)
    for (i in out.indices) {
        out[i] = ((Character.digit(hex[i * 2], 16) shl 4) or Character.digit(hex[i * 2 + 1], 16)).toByte()
    }
    return out
}
