package com.netflow.predict.engine.dns

/** What a DNS response says about one question, in the shape of [com.netflow.predict.engine.DnsQueryEvent]. */
internal class DnsAnswerSummary(
    val responseCode: String,
    val answers: List<String>,
    val cnames: List<String>,
    val ttlSeconds: Int?,
)

internal object DnsAnswers {

    /**
     * Summarises [response] for a question of [queryType]: CNAME targets go to `cnames` (unless
     * CNAME itself was asked for), every other answer record to `answers` in presentation form,
     * and `ttlSeconds` is the smallest answer TTL.
     */
    fun summarize(response: DnsMessage, queryType: Int): DnsAnswerSummary {
        val answers = ArrayList<String>(response.answers.size)
        val cnames = ArrayList<String>(2)
        var minTtl = Long.MAX_VALUE
        for (record in response.answers) {
            if (record.type == DnsType.OPT) continue
            if (record.type == DnsType.CNAME && queryType != DnsType.CNAME) {
                cnames.add(record.target ?: record.text)
            } else {
                answers.add(record.text)
            }
            if (record.ttl < minTtl) minTtl = record.ttl
        }
        return DnsAnswerSummary(
            responseCode = DnsRcode.name(response.rcode),
            answers = answers,
            cnames = cnames,
            ttlSeconds = if (minTtl == Long.MAX_VALUE) null else minTtl.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        )
    }

    /**
     * Teaches [cache] the addresses [response] maps to [queriedName]: A/AAAA answers anywhere in
     * the CNAME chain and the address hints of HTTPS/SVCB answers (clients may connect to those).
     */
    fun learn(response: DnsMessage, queriedName: String, cache: DnsNameCache, now: Long) {
        if (response.rcode != DnsRcode.NOERROR || queriedName.isEmpty()) return
        for (record in response.answers) {
            when (record.type) {
                DnsType.A, DnsType.AAAA -> record.address?.let {
                    cache.put(address = it, name = queriedName, ttlSeconds = record.ttl, now = now)
                }
                DnsType.HTTPS, DnsType.SVCB -> record.svcb?.let { svcb ->
                    for (hint in svcb.ipv4Hints + svcb.ipv6Hints) {
                        cache.put(address = hint, name = queriedName, ttlSeconds = record.ttl, now = now)
                    }
                }
            }
        }
    }
}
