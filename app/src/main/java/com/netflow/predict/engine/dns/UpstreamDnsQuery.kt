package com.netflow.predict.engine.dns

import com.netflow.predict.engine.core.EngineCore
import com.netflow.predict.engine.loop.EngineLog
import com.netflow.predict.engine.loop.SelectHandler
import com.netflow.predict.engine.loop.TimerNode
import com.netflow.predict.engine.net.InetText
import java.io.IOException
import java.net.InetSocketAddress
import java.net.PortUnreachableException
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey

/**
 * One query from the virtual resolver forwarded to the real upstream resolvers.
 *
 * Each attempt uses a fresh protected, connected UDP socket, so every query gets a random
 * source port (as the system resolver would) and only the contacted server's datagrams are
 * accepted. A response must echo the query ID and question; anything else is ignored. After
 * `dnsServerTimeoutMs` without a valid answer, or at once on ICMP port unreachable, the next
 * server is tried; when all failed the server answers SERVFAIL.
 */
internal class UpstreamDnsQuery(
    private val core: EngineCore,
    private val server: VirtualDnsServer,
    val client: DnsClient,
    val query: ByteArray,
    val message: DnsMessage,
    val startedAt: Long,
    val startedAtWall: Long,
) : TimerNode(), SelectHandler {

    val id: Int get() = message.id
    val question: DnsQuestion get() = message.questions[0]

    private var serverIndex = -1
    private var channel: DatagramChannel? = null
    private var selectionKey: SelectionKey? = null
    private var finished = false

    /** Text form of the resolver last contacted, for [com.netflow.predict.engine.DnsQueryEvent.server]. */
    var serverText: String = ""
        private set

    fun start() = tryNextServer()

    override fun onTimer(now: Long) {
        if (!finished) tryNextServer()
    }

    override fun onSelected(readyOps: Int) {
        if (finished || readyOps and SelectionKey.OP_READ == 0) return
        val ch = channel ?: return
        val buffer = server.receiveBuffer
        repeat(MAX_READS_PER_EVENT) {
            buffer.clear()
            val n = try {
                ch.read(buffer)
            } catch (_: PortUnreachableException) {
                tryNextServer()
                return
            } catch (_: IOException) {
                tryNextServer()
                return
            }
            if (n <= 0) return
            val response = DnsParser.parse(data = buffer.array(), offset = 0, length = n)
            if (response != null && matches(response)) {
                finished = true
                closeAttempt()
                server.onAnswered(query = this, data = buffer.array(), length = n, response = response)
                return
            }
        }
    }

    /** Releases the socket and timer without answering (shutdown or client gone). */
    fun cancel() {
        finished = true
        closeAttempt()
    }

    private fun matches(response: DnsMessage): Boolean {
        if (!response.isResponse || response.id != message.id) return false
        val asked = question
        val echoed = response.questions.firstOrNull() ?: return response.rcode != DnsRcode.NOERROR
        return echoed.type == asked.type && echoed.name == asked.name
    }

    private fun tryNextServer() {
        closeAttempt()
        val servers = core.upstreamDns
        while (++serverIndex < servers.size) {
            if (send(servers[serverIndex])) return
        }
        finished = true
        server.onFailed(this)
    }

    private fun send(target: InetSocketAddress): Boolean {
        serverText = target.address?.let { InetText.format(it.address) } ?: target.hostString
        val ch = try {
            DatagramChannel.open()
        } catch (e: IOException) {
            EngineLog.warn("DNS socket open failed", e)
            return false
        }
        try {
            ch.configureBlocking(false)
            if (!core.protector.protect(ch.socket())) {
                ch.close()
                return false
            }
            ch.connect(target)
            ch.write(ByteBuffer.wrap(query))
            selectionKey = ch.register(core.loop.selector, SelectionKey.OP_READ, this)
            channel = ch
            core.loop.timers.schedule(this, core.now + core.tuning.dnsServerTimeoutMs)
            return true
        } catch (_: Exception) {
            try {
                ch.close()
            } catch (_: IOException) {
            }
            return false
        }
    }

    private fun closeAttempt() {
        core.loop.timers.cancel(this)
        selectionKey?.cancel()
        selectionKey = null
        channel?.let {
            try {
                it.close()
            } catch (_: IOException) {
            }
        }
        channel = null
    }

    private companion object {
        const val MAX_READS_PER_EVENT = 4
    }
}
