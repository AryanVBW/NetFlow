package com.netflow.predict.engine.loop

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.CancelledKeyException
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/** Time sources for the engine; injectable for tests. */
internal interface EngineClock {
    /** Monotonic milliseconds, for timers and timeouts. */
    fun monotonicMs(): Long

    /** Wall-clock milliseconds since the epoch, for reported timestamps. */
    fun wallMs(): Long

    companion object {
        val SYSTEM: EngineClock = object : EngineClock {
            override fun monotonicMs(): Long = System.nanoTime() / 1_000_000L
            override fun wallMs(): Long = System.currentTimeMillis()
        }
    }
}

/** Attachment of every channel registered with the loop's selector. */
internal fun interface SelectHandler {
    /** Called on the loop with the key's ready operations. */
    fun onSelected(readyOps: Int)
}

/** The work the loop drives; implemented by the engine core. */
internal interface LoopHandler {
    /** One IP packet from the TUN device, valid only during the call. [view] wraps [buffer]. */
    fun onPacket(buffer: ByteArray, length: Int, view: ByteBuffer)

    /** Called once per iteration after packets, tasks and timers (used to coalesce ACKs). */
    fun onIterationEnd()

    /** Called on the loop thread when an item throws; must not throw. */
    fun onError(where: String, error: Throwable)
}

/**
 * Single-threaded event loop owning all session state.
 *
 * Each iteration blocks in `select()` until the nearest timer deadline unless packets or tasks
 * are already waiting, then dispatches ready channels, drains up to [maxPacketsPerIteration]
 * packets from the [PacketRing], runs posted tasks and expired timers, and finally lets the
 * handler flush coalesced work. Producers wake the selector only when the loop announced it is
 * about to block ([sleeping]), so a busy loop costs no wake-up syscalls and an idle one costs
 * no CPU.
 */
internal class EventLoop(
    private val ring: PacketRing,
    private val clock: EngineClock,
    private val maxPacketsPerIteration: Int = DEFAULT_MAX_PACKETS_PER_ITERATION,
) {
    val selector: Selector = Selector.open()
    val timers = TimerQueue()

    private val tasks = ConcurrentLinkedQueue<Runnable>()
    private val sleeping = AtomicBoolean(false)

    @Volatile
    private var running = true

    /** Monotonic time of the current iteration. */
    var now: Long = clock.monotonicMs()
        private set

    /** Wall-clock time of the current iteration. */
    var wallNow: Long = clock.wallMs()
        private set

    /** Runs [task] on the loop. Thread-safe. */
    fun post(task: Runnable) {
        tasks.offer(task)
        wakeIfSleeping()
    }

    /** Wakes the selector if the loop is (about to be) blocked. Thread-safe. */
    fun wakeIfSleeping() {
        if (sleeping.compareAndSet(true, false)) selector.wakeup()
    }

    /** Asks the loop to exit after the current iteration. Thread-safe. */
    fun requestStop() {
        running = false
        selector.wakeup()
    }

    /** Refreshes [now]/[wallNow]; handlers call it after long operations. */
    fun updateTime() {
        now = clock.monotonicMs()
        wallNow = clock.wallMs()
    }

    /** Runs until [requestStop]; [handler] receives all work. */
    fun run(handler: LoopHandler) {
        while (running) {
            try {
                waitForWork()
            } catch (e: IOException) {
                handler.onError("select", e)
            }
            if (!running) break
            updateTime()
            dispatchSelected(handler)
            drainPackets(handler)
            drainTasks(handler)
            try {
                timers.runExpired(now)
            } catch (e: Exception) {
                handler.onError("timer", e)
            }
            try {
                handler.onIterationEnd()
            } catch (e: Exception) {
                handler.onError("flush", e)
            }
        }
    }

    /** Closes the selector. Call after [run] returned. */
    fun close() {
        try {
            selector.close()
        } catch (_: IOException) {
        }
    }

    // ── Internals ────────────────────────────────────────────────────────────

    private fun waitForWork() {
        sleeping.set(true)
        val current = clock.monotonicMs()
        val deadline = timers.nextDeadline()
        if (!ring.isEmpty() || !tasks.isEmpty() || deadline <= current) {
            sleeping.set(false)
            selector.selectNow()
            return
        }
        val timeout = if (deadline == TimerNode.NOT_SCHEDULED) 0L else (deadline - current).coerceAtLeast(1L)
        selector.select(timeout)
        sleeping.set(false)
    }

    private fun dispatchSelected(handler: LoopHandler) {
        val selected = selector.selectedKeys()
        if (selected.isEmpty()) return
        val iterator = selected.iterator()
        while (iterator.hasNext()) {
            val key = iterator.next()
            iterator.remove()
            val target = key.attachment() as? SelectHandler ?: continue
            try {
                if (key.isValid) target.onSelected(key.readyOps())
            } catch (_: CancelledKeyException) {
                // The session closed its channel while handling an earlier event.
            } catch (e: Exception) {
                handler.onError("channel", e)
            }
        }
    }

    private fun drainPackets(handler: LoopHandler) {
        var processed = 0
        while (processed < maxPacketsPerIteration) {
            val slot = ring.peek()
            if (slot < 0) return
            try {
                handler.onPacket(buffer = ring.buffer(slot), length = ring.length(slot), view = ring.view(slot))
            } catch (e: Exception) {
                handler.onError("packet", e)
            } finally {
                ring.release()
            }
            processed++
        }
    }

    private fun drainTasks(handler: LoopHandler) {
        // Bounded so a task that posts another task cannot starve the selector.
        var remaining = tasks.size
        while (remaining-- > 0) {
            val task = tasks.poll() ?: return
            try {
                task.run()
            } catch (e: Exception) {
                handler.onError("task", e)
            }
        }
    }

    /** Sets the interest set of [key] if it changed (no-op for cancelled keys). */
    fun interest(key: SelectionKey?, ops: Int) {
        if (key == null || !key.isValid) return
        try {
            if (key.interestOps() != ops) key.interestOps(ops)
        } catch (_: CancelledKeyException) {
        }
    }

    companion object {
        const val DEFAULT_MAX_PACKETS_PER_ITERATION = 256
    }
}
