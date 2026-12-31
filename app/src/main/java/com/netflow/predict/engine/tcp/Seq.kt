package com.netflow.predict.engine.tcp

/**
 * TCP sequence-number comparisons modulo 2^32 (RFC 793 §3.3, RFC 1982 serial arithmetic).
 * Sequence numbers are kept in [Int]s; `a - b` overflows exactly as required, so its sign tells
 * which number is "after" the other as long as they are less than 2^31 apart.
 */
internal object Seq {
    fun lt(a: Int, b: Int): Boolean = a - b < 0
    fun le(a: Int, b: Int): Boolean = a - b <= 0
    fun gt(a: Int, b: Int): Boolean = a - b > 0
    fun ge(a: Int, b: Int): Boolean = a - b >= 0
}
