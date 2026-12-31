package com.netflow.predict.engine.net

/**
 * RFC 1071 Internet checksum helpers working directly on packet byte arrays.
 *
 * Sums are accumulated in an [Int] of 16-bit big-endian words and folded at the end, so a caller
 * can combine a pseudo-header sum with a header + payload sum without intermediate allocation.
 */
internal object Checksum {

    /** Adds the 16-bit big-endian words of `data[offset until offset + length]` to [initial]. */
    fun sum(data: ByteArray, offset: Int, length: Int, initial: Int = 0): Int {
        var acc = initial.toLong() and 0xFFFFFFFFL
        var i = offset
        val end = offset + length
        // Four words per iteration: this loop runs over every relayed payload byte.
        val unrolledEnd = end - 7
        while (i < unrolledEnd) {
            acc += (((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)) +
                (((data[i + 2].toInt() and 0xFF) shl 8) or (data[i + 3].toInt() and 0xFF)) +
                (((data[i + 4].toInt() and 0xFF) shl 8) or (data[i + 5].toInt() and 0xFF)) +
                (((data[i + 6].toInt() and 0xFF) shl 8) or (data[i + 7].toInt() and 0xFF))
            i += 8
        }
        while (i + 1 < end) {
            acc += ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < end) acc += (data[i].toInt() and 0xFF) shl 8
        return foldToInt(acc)
    }

    /** Folds a running sum to 16 bits and returns its one's complement (the value to store). */
    fun finish(sum: Int): Int {
        var acc = sum.toLong() and 0xFFFFFFFFL
        while (acc ushr 16 != 0L) acc = (acc and 0xFFFF) + (acc ushr 16)
        return acc.toInt().inv() and 0xFFFF
    }

    /**
     * Sum of the TCP/UDP pseudo-header for IPv4 (RFC 793 §3.1) or IPv6 (RFC 8200 §8.1).
     * Addresses are read from [packet] at the given offsets (4 or 16 bytes each).
     */
    fun pseudoHeaderSum(
        packet: ByteArray,
        srcOffset: Int,
        dstOffset: Int,
        addressLength: Int,
        protocol: Int,
        transportLength: Int,
    ): Int {
        var acc = sum(data = packet, offset = srcOffset, length = addressLength)
        acc = sum(data = packet, offset = dstOffset, length = addressLength, initial = acc)
        val extra = protocol.toLong() + (transportLength.toLong() ushr 16) + (transportLength.toLong() and 0xFFFF)
        return foldToInt((acc.toLong() and 0xFFFFFFFFL) + extra)
    }

    private fun foldToInt(value: Long): Int {
        var acc = value
        while (acc ushr 32 != 0L) acc = (acc and 0xFFFFFFFFL) + (acc ushr 32)
        // Keep the sum below 2^31 so it stays a non-negative Int for further accumulation.
        while (acc ushr 16 >= 0x8000L) acc = (acc and 0xFFFF) + (acc ushr 16)
        return acc.toInt()
    }
}
