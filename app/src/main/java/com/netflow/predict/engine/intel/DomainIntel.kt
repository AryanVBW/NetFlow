package com.netflow.predict.engine.intel

/**
 * Classifies hostnames (and well-known resolver IPs) into [DomainCategory]s using a compiled-in
 * catalogue ([DomainIntelData]) of advertising, analytics, AI, platform, social, CDN, cloud and
 * DNS services.
 *
 * Matching is by the longest known suffix on label boundaries: "pagead2.googlesyndication.com"
 * matches "googlesyndication.com", "notgoogle.com" does not match "google.com", and a longer
 * entry such as "connectivitycheck.gstatic.com" (PLATFORM) wins over "gstatic.com" (CDN).
 * Case and one trailing dot are ignored. IPv4 and IPv6 literals (bracketed or not, IPv4-mapped
 * included) are matched against public DNS resolver addresses.
 */
object DomainIntel {

    private const val MAX_HOST_LENGTH = 255

    private val catalog: Catalog by lazy { Catalog(DomainIntelData.entries(), DomainIntelData.addresses()) }

    /** Thread-safe, allocation-light, usable without initialisation. Matches the longest known suffix. */
    fun classify(host: String?): DomainIntelInfo {
        if (host == null) return DomainIntelInfo.UNKNOWN
        var end = host.length
        if (end > 0 && host[end - 1] == '.') end--
        if (end == 0 || end > MAX_HOST_LENGTH) return DomainIntelInfo.UNKNOWN
        val c = catalog
        return when {
            host[0] == '[' || host.indexOf(':') >= 0 -> c.addresses.lookupIpv6(host, end)
            isDottedNumeric(host, end) -> c.addresses.lookupIpv4(host, end)
            else -> c.suffixes.longestSuffix(host, end)
        } ?: DomainIntelInfo.UNKNOWN
    }

    /** Number of hostname suffixes in the catalogue. */
    internal val suffixCount: Int get() = catalog.suffixes.size

    private fun isDottedNumeric(host: String, end: Int): Boolean {
        for (i in 0 until end) {
            val ch = host[i]
            if (ch != '.' && ch !in '0'..'9') return false
        }
        return true
    }

    private class Catalog(entries: List<IntelEntry>, addresses: List<IntelEntry>) {
        val suffixes = SuffixTable(entries)
        val addresses = AddressTable(addresses)
    }
}

/** One catalogue entry: a hostname suffix, or an IP address / CIDR prefix for [AddressTable]. */
internal class IntelEntry(val key: String, val info: DomainIntelInfo)

// ── Suffix table ────────────────────────────────────────────────────────────

/**
 * Open-addressing hash table keyed by hostname suffix. Keys are hashed right-to-left so that one
 * pass over a hostname from its last character yields the hash of every suffix that starts on a
 * label boundary: lookups allocate nothing and cost O(hostname length).
 */
internal class SuffixTable(entries: List<IntelEntry>) {
    private val keys: Array<String?>
    private val values: Array<DomainIntelInfo?>
    private val hashes: IntArray
    private val mask: Int
    val size: Int

    init {
        var capacity = 16
        while (capacity < entries.size * 2) capacity = capacity shl 1
        keys = arrayOfNulls(capacity)
        values = arrayOfNulls(capacity)
        hashes = IntArray(capacity)
        mask = capacity - 1
        var count = 0
        for (entry in entries) {
            val key = entry.key.lowercase().removeSuffix(".")
            val hash = reverseHash(key)
            var index = spread(hash) and mask
            while (true) {
                val existing = keys[index]
                if (existing == null) {
                    keys[index] = key
                    values[index] = entry.info
                    hashes[index] = hash
                    count++
                    break
                }
                if (existing == key) break // first entry wins
                index = (index + 1) and mask
            }
        }
        size = count
    }

    /** Longest catalogued suffix of `host[0 until end)`, compared case-insensitively. */
    fun longestSuffix(host: String, end: Int): DomainIntelInfo? {
        var best: DomainIntelInfo? = null
        var hash = 0
        var labelLength = 0
        var i = end - 1
        while (i >= 0) {
            val c = lower(host[i])
            if (c == '.') {
                if (labelLength == 0) return null // empty label: not a valid hostname
                find(hash = hash, host = host, start = i + 1, end = end)?.let { best = it }
                labelLength = 0
            } else {
                labelLength++
            }
            hash = 31 * hash + c.code
            i--
        }
        if (labelLength == 0) return null
        return find(hash = hash, host = host, start = 0, end = end) ?: best
    }

    private fun find(hash: Int, host: String, start: Int, end: Int): DomainIntelInfo? {
        var index = spread(hash) and mask
        while (true) {
            val key = keys[index] ?: return null
            val match = hashes[index] == hash && key.length == end - start && key.equalsRegionOf(host, start)
            if (match) return values[index]
            index = (index + 1) and mask
        }
    }

    /** True if this (lower-case) key equals `host[start until start + length]` ignoring ASCII case. */
    private fun String.equalsRegionOf(host: String, start: Int): Boolean {
        for (j in indices) {
            if (this[j] != lower(host[start + j])) return false
        }
        return true
    }

    private companion object {
        fun lower(c: Char): Char = if (c in 'A'..'Z') c + ('a' - 'A') else c

        fun reverseHash(key: String): Int {
            var hash = 0
            for (i in key.length - 1 downTo 0) hash = 31 * hash + key[i].code
            return hash
        }

        fun spread(hash: Int): Int = hash xor (hash ushr 16)
    }
}

// ── Address table ───────────────────────────────────────────────────────────

/** IPv4 ranges (binary search) and IPv6 prefixes (linear scan over a few dozen entries). */
internal class AddressTable(entries: List<IntelEntry>) {
    private val v4Starts: LongArray
    private val v4Ends: LongArray
    private val v4Infos: Array<DomainIntelInfo>
    private val v6: Array<V6Prefix>

    init {
        val v4 = ArrayList<Triple<Long, Long, DomainIntelInfo>>()
        val v6List = ArrayList<V6Prefix>()
        for (entry in entries) {
            val slash = entry.key.indexOf('/')
            val address = if (slash < 0) entry.key else entry.key.substring(0, slash)
            // Malformed entries are skipped (never thrown): the catalogue test asserts every entry resolves.
            if (address.contains(':')) {
                val parsed = LongArray(2)
                val prefix = if (slash < 0) 128 else entry.key.substring(slash + 1).toIntOrNull() ?: continue
                val valid = IpLiterals.parseIpv6(text = address, start = 0, end = address.length, out = parsed)
                if (!valid || prefix !in 0..128) continue
                v6List.add(V6Prefix(high = parsed[0], low = parsed[1], prefix = prefix, info = entry.info))
            } else {
                val start = IpLiterals.parseIpv4(text = address, start = 0, end = address.length)
                val prefix = if (slash < 0) 32 else entry.key.substring(slash + 1).toIntOrNull() ?: continue
                if (start < 0 || prefix !in 0..32) continue
                val size = 1L shl (32 - prefix)
                v4.add(Triple(first = start, second = start + size - 1, third = entry.info))
            }
        }
        v4.sortBy { it.first }
        v4Starts = LongArray(v4.size) { v4[it].first }
        v4Ends = LongArray(v4.size) { v4[it].second }
        v4Infos = Array(v4.size) { v4[it].third }
        v6 = v6List.toTypedArray()
    }

    /** Classifies the dotted-quad IPv4 literal `host[0 until end)`. */
    fun lookupIpv4(host: String, end: Int): DomainIntelInfo? {
        val address = IpLiterals.parseIpv4(text = host, start = 0, end = end)
        return if (address < 0) null else lookupIpv4(address)
    }

    private fun lookupIpv4(address: Long): DomainIntelInfo? {
        var lo = 0
        var hi = v4Starts.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            when {
                v4Starts[mid] > address -> hi = mid - 1
                v4Ends[mid] < address -> lo = mid + 1
                else -> return v4Infos[mid]
            }
        }
        return null
    }

    /** Classifies the IPv6 literal `host[0 until end)`, optionally bracketed or with a zone index. */
    fun lookupIpv6(host: String, end: Int): DomainIntelInfo? {
        var s = 0
        var e = end
        if (s < e && host[s] == '[') {
            val close = host.indexOf(']', s)
            if (close < 0 || close > e) return null
            s++
            e = close
        }
        val percent = host.indexOf('%', s)
        if (percent in s until e) e = percent
        val parsed = LongArray(2)
        if (!IpLiterals.parseIpv6(text = host, start = s, end = e, out = parsed)) return null
        val high = parsed[0]
        val low = parsed[1]
        if (high == 0L && (low ushr 32) == 0xffffL) return lookupIpv4(low and 0xffffffffL) // ::ffff:a.b.c.d
        return v6.firstOrNull { it.matches(high, low) }?.info
    }

    private class V6Prefix(val high: Long, val low: Long, val prefix: Int, val info: DomainIntelInfo) {
        /** True if the first [prefix] bits of the address (high, low) equal this entry's. */
        fun matches(addressHigh: Long, addressLow: Long): Boolean = when {
            prefix >= 128 -> addressHigh == high && addressLow == low
            prefix > 64 -> addressHigh == high && ((addressLow xor low) ushr (128 - prefix)) == 0L
            prefix == 64 -> addressHigh == high
            prefix <= 0 -> true
            else -> ((addressHigh xor high) ushr (64 - prefix)) == 0L
        }
    }
}

// ── IP literal parsing ──────────────────────────────────────────────────────

internal object IpLiterals {

    /** Dotted-quad IPv4 in `text[start until end)` as an unsigned value, or -1. */
    fun parseIpv4(text: CharSequence, start: Int, end: Int): Long {
        if (start >= end) return -1
        var value = 0L
        var octets = 0
        var current = 0
        var digits = 0
        for (i in start..end) {
            if (i == end || text[i] == '.') {
                if (digits == 0 || current > 255 || octets == 4) return -1
                value = (value shl 8) or current.toLong()
                octets++
                current = 0
                digits = 0
            } else {
                val d = text[i] - '0'
                if (d !in 0..9 || ++digits > 3) return -1
                current = current * 10 + d
            }
        }
        return if (octets == 4) value else -1
    }

    /**
     * Parses an IPv6 address (RFC 4291 §2.2 text forms, including "::" and a trailing dotted
     * IPv4) into [out] as (high 64 bits, low 64 bits). Returns false if it is not one.
     */
    fun parseIpv6(text: CharSequence, start: Int, end: Int, out: LongArray): Boolean {
        if (end - start < 2 || end - start > 45) return false
        val groups = IntArray(8)
        var count = 0
        var compressAt = -1
        var i = start
        if (text[i] == ':') {
            if (text[i + 1] != ':') return false
            compressAt = 0
            i += 2
            if (i == end) return finishIpv6(groups = groups, count = count, compressAt = compressAt, out = out)
        }
        while (i < end) {
            if (count == 8) return false
            var j = i
            var value = 0
            while (j < end && j - i < 5) {
                val d = Character.digit(text[j], 16)
                if (d < 0) break
                value = (value shl 4) or d
                j++
            }
            if (j < end && text[j] == '.') {
                // Trailing IPv4 part occupies the last two groups.
                if (count > 6) return false
                val v4 = parseIpv4(text = text, start = i, end = end)
                if (v4 < 0) return false
                groups[count++] = (v4 ushr 16).toInt()
                groups[count++] = (v4 and 0xffff).toInt()
                return finishIpv6(groups = groups, count = count, compressAt = compressAt, out = out)
            }
            if (j == i || j - i > 4) return false
            groups[count++] = value
            if (j == end) break
            if (text[j] != ':') return false
            if (j + 1 < end && text[j + 1] == ':') {
                if (compressAt >= 0) return false
                compressAt = count
                i = j + 2
                if (i == end) break
            } else {
                i = j + 1
                if (i == end) return false
            }
        }
        return finishIpv6(groups = groups, count = count, compressAt = compressAt, out = out)
    }

    private fun finishIpv6(groups: IntArray, count: Int, compressAt: Int, out: LongArray): Boolean {
        val full = IntArray(8)
        if (compressAt < 0) {
            if (count != 8) return false
            groups.copyInto(full)
        } else {
            if (count > 7) return false
            val tail = count - compressAt
            groups.copyInto(destination = full, destinationOffset = 0, startIndex = 0, endIndex = compressAt)
            groups.copyInto(destination = full, destinationOffset = 8 - tail, startIndex = compressAt, endIndex = count)
        }
        var high = 0L
        var low = 0L
        for (k in 0 until 4) high = (high shl 16) or full[k].toLong()
        for (k in 4 until 8) low = (low shl 16) or full[k].toLong()
        out[0] = high
        out[1] = low
        return true
    }
}
