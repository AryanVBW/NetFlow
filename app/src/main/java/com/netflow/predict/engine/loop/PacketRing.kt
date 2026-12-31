package com.netflow.predict.engine.loop

import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport

/**
 * Lock-free single-producer / single-consumer ring of packet buffers between the TUN reader
 * thread (producer) and the event loop (consumer).
 *
 * The reader reads each packet straight into a free slot and publishes it; the loop parses and
 * relays it in place and then releases the slot, so the inbound path copies nothing and
 * allocates nothing. When the ring is full the reader parks (back-pressure: the kernel keeps
 * queueing on the TUN device) and the loop unparks it after releasing a slot — no polling.
 */
internal class PacketRing(capacity: Int, slotSize: Int) {
    private val mask: Int
    val slotCount: Int

    init {
        require(capacity > 0 && capacity and (capacity - 1) == 0) { "capacity must be a power of two" }
        mask = capacity - 1
        slotCount = capacity
    }

    private val buffers = Array(capacity) { ByteArray(slotSize) }
    private val views = Array(capacity) { ByteBuffer.wrap(buffers[it]) }
    private val lengths = IntArray(capacity)

    /** Next slot the consumer reads (written by the consumer only). */
    private val head = AtomicLong()
    /** Next slot the producer fills (written by the producer only). */
    private val tail = AtomicLong()
    private val producerWaiting = AtomicBoolean()
    private val closed = AtomicBoolean()

    @Volatile
    private var producerThread: Thread? = null

    private var consumerHead = 0L

    // ── Producer side (TUN reader thread) ────────────────────────────────────

    /** Waits for a free slot and returns its index, or -1 once [close] was called. */
    fun acquire(): Int {
        producerThread = Thread.currentThread()
        val t = tail.get()
        while (t - head.get() >= slotCount) {
            if (closed.get()) return -1
            producerWaiting.set(true)
            if (t - head.get() >= slotCount && !closed.get()) LockSupport.park(this)
            producerWaiting.set(false)
        }
        return if (closed.get()) -1 else (t and mask.toLong()).toInt()
    }

    fun buffer(slot: Int): ByteArray = buffers[slot]

    /** Publishes the slot returned by [acquire] holding a packet of [length] bytes. */
    fun publish(slot: Int, length: Int) {
        lengths[slot] = length
        tail.set(tail.get() + 1)
    }

    // ── Consumer side (event loop) ───────────────────────────────────────────

    fun isEmpty(): Boolean = consumerHead == tail.get()

    /** Index of the oldest published slot, or -1 when empty. */
    fun peek(): Int = if (consumerHead == tail.get()) -1 else (consumerHead and mask.toLong()).toInt()

    fun length(slot: Int): Int = lengths[slot]

    /** NIO view of a slot's buffer for writing packet payloads to channels without copying. */
    fun view(slot: Int): ByteBuffer = views[slot]

    /** Releases the slot returned by [peek] back to the producer. */
    fun release() {
        consumerHead++
        head.set(consumerHead)
        if (producerWaiting.get()) producerThread?.let { LockSupport.unpark(it) }
    }

    /** Unblocks a parked producer for shutdown; [acquire] returns -1 from now on. */
    fun close() {
        closed.set(true)
        producerThread?.let { LockSupport.unpark(it) }
    }
}
