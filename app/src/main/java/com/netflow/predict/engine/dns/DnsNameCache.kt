package com.netflow.predict.engine.dns

import com.netflow.predict.engine.net.readInt
import com.netflow.predict.engine.net.readLong

/**
 * Remembers which name an app resolved to each IP address so connections can be labelled with
 * the hostname the app asked for ([com.netflow.predict.engine.ConnectionSnapshot.dnsName]).
 *
 * The stored name is the *queried* name — the start of any CNAME chain — because that is the
 * name the app used. The most recent answer wins when several names share an address (CDNs).
 * TTLs are clamped to [MIN_TTL_MS] … [MAX_TTL_MS]; the least recently used entries beyond
 * [maxEntries] are evicted. Event-loop only.
 */
internal class DnsNameCache(private val maxEntries: Int = DEFAULT_MAX_ENTRIES) {

    private class Key(val v6: Boolean, val high: Long, val low: Long) {
        override fun equals(other: Any?): Boolean =
            other is Key && other.low == low && other.high == high && other.v6 == v6

        override fun hashCode(): Int {
            val h = 31 * (low xor (low ushr 32)).toInt() + (high xor (high ushr 32)).toInt()
            return if (v6) h + 1 else h
        }
    }

    private class Entry(var name: String, var expiresAt: Long)

    private val map = object : LinkedHashMap<Key, Entry>(INITIAL_CAPACITY, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Entry>?): Boolean = size > maxEntries
    }

    val size: Int get() = map.size

    /** Records that [name] resolved to [address] (4 or 16 bytes) with [ttlSeconds], at monotonic [now] ms. */
    fun put(address: ByteArray, name: String, ttlSeconds: Long, now: Long) {
        val key = keyOf(address) ?: return
        val ttlMs = (ttlSeconds * 1000L).coerceIn(MIN_TTL_MS, MAX_TTL_MS)
        val existing = map[key]
        if (existing != null) {
            existing.name = name
            existing.expiresAt = now + ttlMs
        } else {
            map[key] = Entry(name, now + ttlMs)
        }
    }

    /** Name for an address given as the high/low 64-bit halves used by flow keys (IPv4 in [low]). */
    fun lookup(v6: Boolean, high: Long, low: Long, now: Long): String? {
        val key = Key(v6 = v6, high = high, low = low)
        val entry = map[key] ?: return null
        if (entry.expiresAt <= now) {
            map.remove(key)
            return null
        }
        return entry.name
    }

    fun clear() = map.clear()

    private fun keyOf(address: ByteArray): Key? = when (address.size) {
        4 -> Key(v6 = false, high = 0L, low = readInt(address, 0).toLong() and 0xFFFFFFFFL)
        16 -> Key(v6 = true, high = readLong(address, 0), low = readLong(address, 8))
        else -> null
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 50_000
        const val MIN_TTL_MS = 60_000L
        const val MAX_TTL_MS = 6 * 60 * 60_000L
        private const val INITIAL_CAPACITY = 1024
        private const val LOAD_FACTOR = 0.75f
    }
}
