package com.netflow.predict.engine.owner

import com.netflow.predict.engine.ConnectionOwnerResolver
import com.netflow.predict.engine.Transport
import com.netflow.predict.engine.loop.EventLoop
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/** Receives the result of an owner lookup on the event loop. */
internal fun interface OwnerListener {
    fun onOwnerResolved(uid: Int)
}

/**
 * Runs [ConnectionOwnerResolver] lookups on one dedicated thread (they may block on binder
 * calls or procfs reads) and posts each result back to the event loop.
 */
internal class OwnerLookup(private val resolver: ConnectionOwnerResolver, private val loop: EventLoop) {

    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "NetEngine-owner").apply { isDaemon = true }
    }

    /**
     * Looks up the owner of the app socket [localAddress]:[localPort] → [remoteAddress]:[remotePort]
     * (addresses as 4 or 16 raw bytes) and calls [listener] on the loop.
     */
    fun request(
        transport: Transport,
        localAddress: ByteArray,
        localPort: Int,
        remoteAddress: ByteArray,
        remotePort: Int,
        listener: OwnerListener,
    ) {
        try {
            executor.execute {
                val uid = try {
                    resolver.resolve(
                        transport = transport,
                        local = InetSocketAddress(InetAddress.getByAddress(localAddress), localPort),
                        remote = InetSocketAddress(InetAddress.getByAddress(remoteAddress), remotePort),
                    )
                } catch (_: Throwable) {
                    ConnectionOwnerResolver.UID_UNKNOWN
                }
                loop.post { listener.onOwnerResolved(uid) }
            }
        } catch (_: RejectedExecutionException) {
            loop.post { listener.onOwnerResolved(ConnectionOwnerResolver.UID_UNKNOWN) }
        }
    }

    fun shutdown() {
        executor.shutdownNow()
    }
}
