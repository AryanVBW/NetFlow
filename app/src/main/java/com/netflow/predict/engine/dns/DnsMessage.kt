package com.netflow.predict.engine.dns

/** DNS RR type codes used by the engine and their mnemonics (RFC 1035, 3596, 9460). */
internal object DnsType {
    const val A = 1
    const val NS = 2
    const val CNAME = 5
    const val SOA = 6
    const val PTR = 12
    const val MX = 15
    const val TXT = 16
    const val AAAA = 28
    const val SRV = 33
    const val OPT = 41
    const val SVCB = 64
    const val HTTPS = 65
    const val ANY = 255

    fun name(type: Int): String = when (type) {
        A -> "A"
        NS -> "NS"
        CNAME -> "CNAME"
        SOA -> "SOA"
        PTR -> "PTR"
        MX -> "MX"
        TXT -> "TXT"
        AAAA -> "AAAA"
        SRV -> "SRV"
        OPT -> "OPT"
        SVCB -> "SVCB"
        HTTPS -> "HTTPS"
        ANY -> "ANY"
        else -> "TYPE$type"
    }
}

/** DNS response codes (RFC 1035 §4.1.1, RFC 2136). */
internal object DnsRcode {
    const val NOERROR = 0
    const val FORMERR = 1
    const val SERVFAIL = 2
    const val NXDOMAIN = 3

    fun name(rcode: Int): String = when (rcode) {
        NOERROR -> "NOERROR"
        FORMERR -> "FORMERR"
        SERVFAIL -> "SERVFAIL"
        NXDOMAIN -> "NXDOMAIN"
        4 -> "NOTIMP"
        5 -> "REFUSED"
        6 -> "YXDOMAIN"
        7 -> "YXRRSET"
        8 -> "NXRRSET"
        9 -> "NOTAUTH"
        10 -> "NOTZONE"
        else -> "RCODE$rcode"
    }
}

internal class DnsQuestion(
    /** Lower-case name without the trailing dot ("" for the root). */
    val name: String,
    val type: Int,
    val dnsClass: Int,
)

/** SVCB / HTTPS RR fields (RFC 9460) the engine cares about. */
internal class SvcbData(
    val priority: Int,
    val target: String,
    val alpn: List<String>,
    val port: Int?,
    val ipv4Hints: List<ByteArray>,
    val ipv6Hints: List<ByteArray>,
    /** An `ech` SvcParam (ECHConfigList) is present. */
    val hasEch: Boolean,
)

internal class DnsRecord(
    val name: String,
    val type: Int,
    val dnsClass: Int,
    /** TTL in seconds (values with the top bit set are treated as 0, RFC 2181 §8). */
    val ttl: Long,
    /** RDATA in presentation form. */
    val text: String,
    /** Raw address for A / AAAA records. */
    val address: ByteArray? = null,
    /** Target name for CNAME / PTR / NS / MX / SRV / SVCB / HTTPS records. */
    val target: String? = null,
    val svcb: SvcbData? = null,
)

/** A parsed DNS message. [questionEnd] is the absolute offset just after the question section. */
internal class DnsMessage(
    val id: Int,
    val flags: Int,
    val questions: List<DnsQuestion>,
    val answers: List<DnsRecord>,
    val authorities: List<DnsRecord>,
    val additionals: List<DnsRecord>,
    val questionEnd: Int,
) {
    val isResponse: Boolean get() = flags and FLAG_QR != 0
    val rcode: Int get() = flags and 0x0F
    val isTruncated: Boolean get() = flags and FLAG_TC != 0

    companion object {
        const val HEADER_LENGTH = 12
        const val FLAG_QR = 0x8000
        const val FLAG_TC = 0x0200
        const val FLAG_RD = 0x0100
        const val FLAG_RA = 0x0080
    }
}
