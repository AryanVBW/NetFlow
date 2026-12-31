package com.netflow.predict.engine.owner

import com.netflow.predict.engine.ConnectionOwnerResolver

/** One socket line of `/proc/net/{tcp,tcp6,udp,udp6}`; addresses are 16 bytes (IPv4 as mapped). */
internal class ProcNetEntry(
    val localAddress: ByteArray,
    val localPort: Int,
    val remoteAddress: ByteArray,
    val remotePort: Int,
    val uid: Int,
)

/**
 * Parser and matcher for the kernel's procfs socket tables (used before Android 10, where
 * `ConnectivityManager.getConnectionOwnerUid` does not exist).
 *
 * Addresses are printed as 32-bit words in host byte order (little-endian on every Android
 * ABI): IPv4 as one word (`0100007F` = 127.0.0.1), IPv6 as four words; ports are big-endian
 * hex. IPv4 sockets of dual-stack apps appear in the `*6` tables as `::ffff:a.b.c.d`, so all
 * addresses are normalised to 16 bytes with IPv4 mapped.
 */
internal object ProcNetTable {

    fun parse(content: String): List<ProcNetEntry> {
        val entries = ArrayList<ProcNetEntry>()
        var first = true
        for (line in content.lineSequence()) {
            if (first) {
                first = false
                continue
            }
            parseLine(line)?.let(entries::add)
        }
        return entries
    }

    fun parseLine(line: String): ProcNetEntry? {
        val parts = line.trim().split(WHITESPACE)
        if (parts.size < 8) return null
        val local = parseEndpoint(parts[1]) ?: return null
        val remote = parseEndpoint(parts[2]) ?: return null
        val uid = parts[7].toIntOrNull() ?: return null
        return ProcNetEntry(
            localAddress = local.first,
            localPort = local.second,
            remoteAddress = remote.first,
            remotePort = remote.second,
            uid = uid,
        )
    }

    /**
     * Finds the owner of the socket with the given endpoints (4- or 16-byte addresses). Exact
     * 4-tuple matches win; otherwise a socket bound to the local port with a wildcard local and
     * remote address (unconnected UDP) is accepted.
     */
    fun findUid(
        entries: List<ProcNetEntry>,
        localAddress: ByteArray,
        localPort: Int,
        remoteAddress: ByteArray,
        remotePort: Int,
    ): Int {
        val local = toMapped(localAddress)
        val remote = toMapped(remoteAddress)
        var fallback = ConnectionOwnerResolver.UID_UNKNOWN
        for (entry in entries) {
            if (entry.localPort != localPort) continue
            val localMatches = entry.localAddress.contentEquals(local) || isWildcard(entry.localAddress)
            if (!localMatches) continue
            if (entry.remotePort == remotePort && entry.remoteAddress.contentEquals(remote)) return entry.uid
            if (entry.remotePort == 0 && isWildcard(entry.remoteAddress) && fallback == ConnectionOwnerResolver.UID_UNKNOWN) {
                fallback = entry.uid
            }
        }
        return fallback
    }

    private fun parseEndpoint(text: String): Pair<ByteArray, Int>? {
        val colon = text.indexOf(':')
        if (colon < 0) return null
        val hexAddress = text.substring(0, colon)
        val port = text.substring(colon + 1).toIntOrNull(16) ?: return null
        val address = when (hexAddress.length) {
            8 -> toMapped(wordsToBytes(hexAddress) ?: return null)
            32 -> wordsToBytes(hexAddress) ?: return null
            else -> return null
        }
        return address to port
    }

    /** Converts concatenated little-endian 32-bit hex words to network-order bytes. */
    private fun wordsToBytes(hex: String): ByteArray? {
        val out = ByteArray(hex.length / 2)
        var word = 0
        while (word * 8 < hex.length) {
            for (i in 0 until 4) {
                val start = word * 8 + i * 2
                val value = hex.substring(start, start + 2).toIntOrNull(16) ?: return null
                out[word * 4 + (3 - i)] = value.toByte()
            }
            word++
        }
        return out
    }

    private fun toMapped(address: ByteArray): ByteArray {
        if (address.size == 16) return address
        val mapped = ByteArray(16)
        mapped[10] = 0xFF.toByte()
        mapped[11] = 0xFF.toByte()
        System.arraycopy(address, 0, mapped, 12, 4)
        return mapped
    }

    private fun isWildcard(address: ByteArray): Boolean {
        var allZero = true
        for (b in address) if (b.toInt() != 0) allZero = false
        if (allZero) return true
        // ::ffff:0.0.0.0 (IPv4 wildcard normalised to a mapped address).
        for (i in 0 until 10) if (address[i].toInt() != 0) return false
        return address[10] == 0xFF.toByte() && address[11] == 0xFF.toByte() &&
            address[12].toInt() == 0 && address[13].toInt() == 0 && address[14].toInt() == 0 && address[15].toInt() == 0
    }

    private val WHITESPACE = Regex("\\s+")
}
