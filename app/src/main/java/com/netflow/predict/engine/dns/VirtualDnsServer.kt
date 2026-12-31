package com.netflow.predict.engine.dns

import com.netflow.predict.engine.ConnectionOwnerResolver
import com.netflow.predict.engine.DnsQueryEvent
import com.netflow.predict.engine.Transport
import com.netflow.predict.engine.Verdict
import com.netflow.predict.engine.core.EngineCore
import com.netflow.predict.engine.loop.LruList
import com.netflow.predict.engine.loop.LruNode
import com.netflow.predict.engine.net.FlowKey
import com.netflow.predict.engine.net.InetText
import com.netflow.predict.engine.net.IpPacket
import com.netflow.predict.engine.owner.OwnerListener
import java.nio.ByteBuffer

/**
 * The resolver announced to the system at the virtual DNS address (UDP port 53).
 *
 * Every query is parsed, attributed to its app (owner lookup per client socket, waiting at most
 * `ownerWaitMs`), checked with [com.netflow.predict.engine.TrafficPolicy.checkDns] and then either
 * answered locally (blocked: A → 0.0.0.0, AAAA → ::, otherwise NXDOMAIN, TTL 60) or forwarded
 * by [UpstreamDnsQuery]. Responses are relayed unchanged (or as a TC=1 stub when they exceed
 * the TUN MTU, so the client retries over TCP), reported as [DnsQueryEvent]s and used to fill
 * the IP → name cache.
 */
internal class VirtualDnsServer(private val core: EngineCore) {

    private val clients = HashMap<FlowKey, DnsClient>()
    private val lru = LruList<DnsClient>()
    private val probe = FlowKey()
    private var pendingCount = 0

    /** Shared receive buffer for upstream answers (event loop only). */
    val receiveBuffer: ByteBuffer = ByteBuffer.allocate(MAX_DNS_MESSAGE)

    fun onQuery(p: IpPacket) {
        val key = probe.set(p)
        var client = clients[key]
        if (client == null) {
            if (clients.size >= MAX_CLIENTS) lru.first()?.let { removeClient(it) }
            client = DnsClient(core = core, server = this, key = key.copy(), appPort = p.srcPort, v6 = p.isV6)
            clients[client.key] = client
            lru.addLast(client)
            client.start()
        } else {
            lru.moveToLast(client)
        }
        client.onQuery(data = p.data, offset = p.payloadOffset, length = p.payloadLength)
    }

    /** Handles one query of [client] once its owner is known (or the wait expired). */
    fun handle(client: DnsClient, query: ByteArray) {
        val message = DnsParser.parse(data = query, offset = 0, length = query.size)
        if (message == null || message.isResponse || message.questions.isEmpty()) {
            replyError(client = client, query = query, message = message?.takeIf { !it.isResponse }, rcode = DnsRcode.FORMERR)
            return
        }
        if (client.inFlight.containsKey(message.id)) return // retransmission: already being resolved
        core.reporter.dnsQueries++
        val question = message.questions[0]
        val blocked = message.questions.any { core.checkDns(client.uid, it.name) == Verdict.BLOCK }
        if (blocked) {
            replyBlocked(client = client, query = query, message = message)
            return
        }
        if (!core.ipv6Reachable && message.questions.all { it.type == DnsType.AAAA }) {
            // NOERROR with no answers ("no IPv6 address"): apps fall back to IPv4 at once.
            replyError(client = client, query = query, message = message, rcode = DnsRcode.NOERROR)
            emit(
                client = client,
                question = question,
                responseCode = DnsRcode.name(DnsRcode.NOERROR),
                summary = DnsAnswerSummary(
                    responseCode = DnsRcode.name(DnsRcode.NOERROR),
                    answers = emptyList(),
                    cnames = emptyList(),
                    ttlSeconds = null,
                ),
                latencyMs = 0L,
                blocked = false,
                server = InetText.format(virtualAddress(client.v6)),
            )
            return
        }
        if (pendingCount >= core.tuning.dnsMaxPendingQueries || core.upstreamDns.isEmpty()) {
            replyError(client = client, query = query, message = message, rcode = DnsRcode.SERVFAIL)
            emit(
                client = client,
                question = question,
                responseCode = null,
                summary = null,
                latencyMs = null,
                blocked = false,
                server = "",
            )
            return
        }
        val upstream = UpstreamDnsQuery(
            core = core,
            server = this,
            client = client,
            query = query,
            message = message,
            startedAt = core.now,
            startedAtWall = core.wallNow,
        )
        client.inFlight[message.id] = upstream
        pendingCount++
        upstream.start()
    }

    fun onAnswered(query: UpstreamDnsQuery, data: ByteArray, length: Int, response: DnsMessage) {
        val client = query.client
        detach(query)
        if (client.isOpen) {
            if (length <= maxPayload(client.v6)) {
                reply(client = client, data = data, length = length)
            } else {
                replyError(client = client, query = query.query, message = query.message, rcode = response.rcode, truncated = true)
            }
        }
        val question = query.question
        DnsAnswers.learn(response = response, queriedName = question.name, cache = core.dnsCache, now = core.now)
        emit(
            client = client,
            question = question,
            responseCode = DnsRcode.name(response.rcode),
            summary = DnsAnswers.summarize(response, question.type),
            latencyMs = core.now - query.startedAt,
            blocked = false,
            server = query.serverText,
            timestamp = query.startedAtWall,
        )
    }

    fun onFailed(query: UpstreamDnsQuery) {
        val client = query.client
        detach(query)
        if (client.isOpen) replyError(client = client, query = query.query, message = query.message, rcode = DnsRcode.SERVFAIL)
        emit(
            client = client,
            question = query.question,
            responseCode = null,
            summary = null,
            latencyMs = null,
            blocked = false,
            server = query.serverText,
            timestamp = query.startedAtWall,
        )
    }

    fun removeClient(client: DnsClient) {
        if (clients[client.key] === client) clients.remove(client.key)
        lru.remove(client)
        for (query in client.inFlight.values) {
            query.cancel()
            pendingCount--
        }
        client.inFlight.clear()
        client.close()
    }

    fun closeAll() {
        for (client in ArrayList(clients.values)) removeClient(client)
    }

    // ── Replies ──────────────────────────────────────────────────────────────

    private fun replyBlocked(client: DnsClient, query: ByteArray, message: DnsMessage) {
        val writer = core.writer
        val offset = writer.udpPayloadOffset(client.v6)
        val length = DnsResponses.blocked(query = query, queryOffset = 0, message = message, out = writer.buffer, outOffset = offset)
        if (length > 0) send(client, length)
        val question = message.questions[0]
        val answer = when (question.type) {
            DnsType.A -> listOf("0.0.0.0")
            DnsType.AAAA -> listOf("::")
            else -> emptyList()
        }
        val rcode = if (answer.isEmpty()) DnsRcode.NXDOMAIN else DnsRcode.NOERROR
        emit(
            client = client,
            question = question,
            responseCode = DnsRcode.name(rcode),
            summary = DnsAnswerSummary(
                responseCode = DnsRcode.name(rcode),
                answers = answer,
                cnames = emptyList(),
                ttlSeconds = DnsResponses.BLOCKED_TTL,
            ),
            latencyMs = 0L,
            blocked = true,
            server = InetText.format(virtualAddress(client.v6)),
        )
    }

    private fun replyError(
        client: DnsClient,
        query: ByteArray,
        message: DnsMessage?,
        rcode: Int,
        truncated: Boolean = false,
    ) {
        val writer = core.writer
        val offset = writer.udpPayloadOffset(client.v6)
        val length = DnsResponses.error(
            query = query,
            queryOffset = 0,
            queryLength = query.size,
            message = message,
            rcode = rcode,
            out = writer.buffer,
            outOffset = offset,
            truncated = truncated,
        )
        if (length > 0) send(client, length)
    }

    private fun reply(client: DnsClient, data: ByteArray, length: Int) {
        val writer = core.writer
        System.arraycopy(data, 0, writer.buffer, writer.udpPayloadOffset(client.v6), length)
        send(client, length)
    }

    private fun send(client: DnsClient, payloadLength: Int) {
        val total = core.writer.udp(
            remote = virtualAddress(client.v6),
            remotePort = DNS_PORT,
            appPort = client.appPort,
            payloadLength = payloadLength,
        )
        core.writeTun(total)
    }

    private fun emit(
        client: DnsClient,
        question: DnsQuestion,
        responseCode: String?,
        summary: DnsAnswerSummary?,
        latencyMs: Long?,
        blocked: Boolean,
        server: String,
        timestamp: Long = core.wallNow,
    ) {
        core.reporter.onDnsQuery(
            DnsQueryEvent(
                timestamp = timestamp,
                uid = client.uid,
                domain = question.name,
                queryType = DnsType.name(question.type),
                responseCode = responseCode,
                answers = summary?.answers.orEmpty(),
                cnames = summary?.cnames.orEmpty(),
                ttlSeconds = summary?.ttlSeconds,
                latencyMs = latencyMs,
                blocked = blocked,
                server = server,
                viaVirtualDns = true,
            ),
        )
    }

    private fun detach(query: UpstreamDnsQuery) {
        if (query.client.inFlight.remove(query.id) === query) pendingCount--
    }

    private fun virtualAddress(v6: Boolean): ByteArray = if (v6) core.virtualDnsV6 else core.virtualDnsV4

    private fun maxPayload(v6: Boolean): Int = core.mtu - core.writer.udpPayloadOffset(v6)

    companion object {
        const val DNS_PORT = 53
        private const val MAX_CLIENTS = 512
        private const val MAX_DNS_MESSAGE = 65_535
    }
}

/**
 * One app socket talking to the virtual resolver (identified by its source port). Queries wait
 * here until the owner lookup finishes so per-app DNS rules can apply.
 */
internal class DnsClient(
    private val core: EngineCore,
    private val server: VirtualDnsServer,
    val key: FlowKey,
    val appPort: Int,
    val v6: Boolean,
) : LruNode(), OwnerListener {

    var uid: Int = ConnectionOwnerResolver.UID_UNKNOWN
        private set
    var isOpen = true
        private set

    /** Queries being resolved upstream, by DNS message ID. */
    val inFlight = HashMap<Int, UpstreamDnsQuery>(4)

    private var ownerKnown = false
    private var ownerDeadline = 0L
    private var waiting: ArrayDeque<ByteArray>? = null
    private var lastActivity = core.now

    fun start() {
        ownerDeadline = core.now + core.tuning.ownerWaitMs
        core.loop.timers.schedule(this, ownerDeadline)
        val local = if (v6) core.tunAddressV6 else core.tunAddressV4
        val remote = if (v6) core.virtualDnsV6 else core.virtualDnsV4
        core.owners.request(
            transport = Transport.UDP,
            localAddress = local,
            localPort = appPort,
            remoteAddress = remote,
            remotePort = VirtualDnsServer.DNS_PORT,
            listener = this,
        )
    }

    fun onQuery(data: ByteArray, offset: Int, length: Int) {
        lastActivity = core.now
        val query = data.copyOfRange(offset, offset + length)
        if (ownerKnown) {
            server.handle(this, query)
            return
        }
        val queue = waiting ?: ArrayDeque<ByteArray>(2).also { waiting = it }
        if (queue.size < MAX_WAITING) queue.addLast(query) else core.reporter.droppedPackets++
    }

    override fun onOwnerResolved(uid: Int) {
        if (!isOpen) return
        this.uid = uid
        release()
    }

    override fun onTimer(now: Long) {
        if (!isOpen) return
        if (!ownerKnown && now >= ownerDeadline) release()
        if (!isOpen) return
        val idleAt = lastActivity + core.tuning.udpDnsIdleMs
        if (inFlight.isEmpty() && now >= idleAt) {
            server.removeClient(this)
            return
        }
        core.loop.timers.schedule(this, if (inFlight.isEmpty()) idleAt else now + core.tuning.udpDnsIdleMs)
    }

    fun close() {
        isOpen = false
        waiting = null
        core.loop.timers.cancel(this)
    }

    private fun release() {
        if (ownerKnown) return
        ownerKnown = true
        ownerDeadline = 0L
        val queued = waiting ?: return
        waiting = null
        while (queued.isNotEmpty() && isOpen) server.handle(this, queued.removeFirst())
        if (isOpen) core.loop.timers.schedule(this, lastActivity + core.tuning.udpDnsIdleMs)
    }

    private companion object {
        const val MAX_WAITING = 16
    }
}
