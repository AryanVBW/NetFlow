package com.netflow.predict.engine.dns

import com.netflow.predict.engine.DnsQueryEvent
import com.netflow.predict.engine.core.EngineCore
import com.netflow.predict.engine.report.ConnectionRecord

/**
 * Watches plain DNS that an app sends straight to a hardcoded server (UDP port 53 on an address
 * other than the virtual resolver). Traffic is relayed untouched; queries and responses are
 * paired by message ID and reported with `viaVirtualDns = false`, and answers feed the IP → name
 * cache like those of the virtual resolver. At most [MAX_PENDING] unanswered queries are
 * tracked per flow; [flush] reports the ones still unanswered when the flow ends.
 */
internal class DirectDnsObserver(private val core: EngineCore, private val record: ConnectionRecord) {

    private class Pending(val question: DnsQuestion, val startedAt: Long, val startedAtWall: Long)

    private val pending = HashMap<Int, Pending>(4)

    fun onQuery(data: ByteArray, offset: Int, length: Int) {
        val message = DnsParser.parse(data = data, offset = offset, length = length) ?: return
        if (message.isResponse) return
        val question = message.questions.firstOrNull() ?: return
        core.reporter.dnsQueries++
        if (pending.containsKey(message.id)) return
        if (pending.size >= MAX_PENDING) {
            val oldest = pending.entries.minByOrNull { it.value.startedAt } ?: return
            pending.remove(oldest.key)
            emit(query = oldest.value, response = null, latencyMs = null)
        }
        pending[message.id] = Pending(question = question, startedAt = core.now, startedAtWall = core.wallNow)
    }

    fun onResponse(data: ByteArray, offset: Int, length: Int) {
        val response = DnsParser.parse(data = data, offset = offset, length = length) ?: return
        if (!response.isResponse) return
        val query = pending.remove(response.id) ?: return
        DnsAnswers.learn(response = response, queriedName = query.question.name, cache = core.dnsCache, now = core.now)
        emit(query = query, response = response, latencyMs = core.now - query.startedAt)
    }

    /** Reports queries that never got an answer. */
    fun flush() {
        for (query in pending.values) emit(query = query, response = null, latencyMs = null)
        pending.clear()
    }

    private fun emit(query: Pending, response: DnsMessage?, latencyMs: Long?) {
        val summary = response?.let { DnsAnswers.summarize(it, query.question.type) }
        core.reporter.onDnsQuery(
            DnsQueryEvent(
                timestamp = query.startedAtWall,
                uid = record.uid,
                domain = query.question.name,
                queryType = DnsType.name(query.question.type),
                responseCode = summary?.responseCode,
                answers = summary?.answers.orEmpty(),
                cnames = summary?.cnames.orEmpty(),
                ttlSeconds = summary?.ttlSeconds,
                latencyMs = latencyMs,
                blocked = false,
                server = record.dstIp,
                viaVirtualDns = false,
            ),
        )
    }

    private companion object {
        const val MAX_PENDING = 32
    }
}
