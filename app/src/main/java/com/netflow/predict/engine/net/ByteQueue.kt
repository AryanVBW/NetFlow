package com.netflow.predict.engine.net

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.ReadableByteChannel
import java.nio.channels.WritableByteChannel

/** Fixed-size heap buffer used by [ByteQueue]; [buffer] is a reusable NIO view of [bytes]. */
internal class Chunk(size: Int) {
    val bytes = ByteArray(size)
    val buffer: ByteBuffer = ByteBuffer.wrap(bytes)
    var start = 0
    var end = 0

    val readable: Int get() = end - start
    val writable: Int get() = bytes.size - end
}

/**
 * Recycles [Chunk]s so steady-state relaying allocates nothing. Owned by the event loop
 * (not thread-safe). At most [maxCached] free chunks are retained; the rest are left to the GC.
 */
internal class ChunkPool(val chunkSize: Int = DEFAULT_CHUNK_SIZE, private val maxCached: Int = DEFAULT_MAX_CACHED) {
    private val free = ArrayDeque<Chunk>()

    fun take(): Chunk {
        val chunk = free.removeLastOrNull() ?: Chunk(chunkSize)
        chunk.start = 0
        chunk.end = 0
        return chunk
    }

    fun give(chunk: Chunk) {
        if (free.size < maxCached) free.addLast(chunk)
    }

    companion object {
        const val DEFAULT_CHUNK_SIZE = 16 * 1024
        const val DEFAULT_MAX_CACHED = 256
    }
}

/**
 * FIFO byte queue made of pooled chunks. Used per TCP session for data waiting to be written
 * upstream and for data sent to the app but not yet acknowledged (which must stay available
 * for retransmission until the app ACKs it).
 */
internal class ByteQueue(private val pool: ChunkPool) {
    private val chunks = ArrayDeque<Chunk>()

    var size = 0
        private set

    fun isEmpty(): Boolean = size == 0

    /** Appends a copy of `src[offset until offset + length]`. */
    fun append(src: ByteArray, offset: Int, length: Int) {
        var off = offset
        var remaining = length
        while (remaining > 0) {
            val tail = writableTail()
            val n = minOf(remaining, tail.writable)
            System.arraycopy(src, off, tail.bytes, tail.end, n)
            tail.end += n
            off += n
            remaining -= n
            size += n
        }
    }

    /**
     * Reads at most [maxBytes] from [channel] straight into the queue.
     * @return bytes read, or -1 at end of stream when nothing was read.
     * @throws IOException from the channel.
     */
    fun readFrom(channel: ReadableByteChannel, maxBytes: Int): Int {
        var total = 0
        while (total < maxBytes) {
            val tail = writableTail()
            val want = minOf(tail.writable, maxBytes - total)
            val buffer = tail.buffer
            buffer.limit(tail.end + want)
            buffer.position(tail.end)
            val n = channel.read(buffer)
            if (n > 0) {
                tail.end += n
                size += n
                total += n
            }
            if (tail.readable == 0) releaseEmptyTail(tail)
            if (n < 0) return if (total > 0) total else -1
            if (n < want) break
        }
        return total
    }

    /**
     * Writes queued bytes to [channel] until it stops accepting them and drops what was written.
     * @return bytes written.
     * @throws IOException from the channel.
     */
    fun writeTo(channel: WritableByteChannel): Int {
        var total = 0
        while (chunks.isNotEmpty()) {
            val head = chunks.first()
            val buffer = head.buffer
            buffer.limit(head.end)
            buffer.position(head.start)
            val n = channel.write(buffer)
            if (n <= 0) break
            head.start += n
            size -= n
            total += n
            if (head.readable == 0) pool.give(chunks.removeFirst()) else break
        }
        return total
    }

    /** Copies [length] bytes starting [position] bytes after the head into [dst]. */
    fun copyTo(position: Int, dst: ByteArray, dstOffset: Int, length: Int) {
        require(position >= 0 && length >= 0 && position + length <= size) { "range outside queue" }
        var skip = position
        var out = dstOffset
        var remaining = length
        var index = 0
        while (remaining > 0 && index < chunks.size) {
            val chunk = chunks[index++]
            val readable = chunk.readable
            if (skip >= readable) {
                skip -= readable
                continue
            }
            val from = chunk.start + skip
            val n = minOf(remaining, chunk.end - from)
            System.arraycopy(chunk.bytes, from, dst, out, n)
            out += n
            remaining -= n
            skip = 0
        }
    }

    /** Drops [count] bytes from the head (clamped to [size]). */
    fun discard(count: Int) {
        var remaining = minOf(count, size)
        while (remaining > 0) {
            val head = chunks.first()
            val n = minOf(remaining, head.readable)
            head.start += n
            size -= n
            remaining -= n
            if (head.readable == 0) pool.give(chunks.removeFirst())
        }
    }

    /** Returns every chunk to the pool. */
    fun clear() {
        while (chunks.isNotEmpty()) pool.give(chunks.removeFirst())
        size = 0
    }

    private fun writableTail(): Chunk {
        val tail = chunks.lastOrNull()
        if (tail != null && tail.writable > 0) return tail
        return pool.take().also { chunks.addLast(it) }
    }

    private fun releaseEmptyTail(tail: Chunk) {
        if (chunks.lastOrNull() === tail && tail.readable == 0) pool.give(chunks.removeLast())
    }
}
