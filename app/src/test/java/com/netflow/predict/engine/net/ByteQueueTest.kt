package com.netflow.predict.engine.net

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.ReadableByteChannel
import java.nio.channels.WritableByteChannel
import java.util.Random

class ByteQueueTest {

    private val pool = ChunkPool(chunkSize = 64, maxCached = 4)

    @Test
    fun `append copy and discard across chunk boundaries`() {
        val queue = ByteQueue(pool)
        val data = ByteArray(1000) { it.toByte() }
        queue.append(data, 0, 300)
        queue.append(data, 300, 700)
        assertEquals(1000, queue.size)
        val out = ByteArray(250)
        queue.copyTo(position = 100, dst = out, dstOffset = 0, length = 250)
        assertArrayEquals(data.copyOfRange(100, 350), out)
        queue.discard(130)
        assertEquals(870, queue.size)
        queue.copyTo(position = 0, dst = out, dstOffset = 0, length = 250)
        assertArrayEquals(data.copyOfRange(130, 380), out)
        queue.discard(10_000)
        assertTrue(queue.isEmpty())
    }

    @Test
    fun `readFrom respects the byte limit and reports end of stream`() {
        val source = ByteArray(500) { (it * 3).toByte() }
        val channel = Channels.newChannel(source.inputStream())
        val queue = ByteQueue(pool)
        assertEquals(200, queue.readFrom(channel, 200))
        assertEquals(300, queue.readFrom(channel, 10_000))
        assertEquals(-1, queue.readFrom(channel, 10_000))
        val out = ByteArray(500)
        queue.copyTo(0, out, 0, 500)
        assertArrayEquals(source, out)
    }

    @Test
    fun `writeTo stops when the channel is full and keeps the rest`() {
        val sink = ByteArrayOutputStream()
        val limited = object : WritableByteChannel {
            var budget = 150
            override fun write(src: ByteBuffer): Int {
                val n = minOf(budget, src.remaining())
                val bytes = ByteArray(n)
                src.get(bytes)
                sink.write(bytes)
                budget -= n
                return n
            }
            override fun isOpen() = true
            override fun close() = Unit
        }
        val queue = ByteQueue(pool)
        val data = ByteArray(400) { it.toByte() }
        queue.append(data, 0, data.size)
        assertEquals(150, queue.writeTo(limited))
        assertEquals(250, queue.size)
        limited.budget = 1_000
        assertEquals(250, queue.writeTo(limited))
        assertArrayEquals(data, sink.toByteArray())
    }

    @Test
    fun `random operations keep content consistent`() {
        val random = Random(1)
        val queue = ByteQueue(pool)
        val model = ArrayDeque<Byte>()
        var counter = 0
        repeat(5_000) {
            when (random.nextInt(3)) {
                0 -> {
                    val chunk = ByteArray(random.nextInt(200)) { (counter++).toByte() }
                    queue.append(chunk, 0, chunk.size)
                    chunk.forEach(model::addLast)
                }
                1 -> {
                    val n = random.nextInt(150)
                    queue.discard(n)
                    repeat(minOf(n, model.size)) { model.removeFirst() }
                }
                else -> if (model.isNotEmpty()) {
                    val position = random.nextInt(model.size)
                    val length = random.nextInt(model.size - position + 1)
                    val out = ByteArray(length)
                    queue.copyTo(position, out, 0, length)
                    assertArrayEquals(model.toList().subList(position, position + length).toByteArray(), out)
                }
            }
            assertEquals(model.size, queue.size)
        }
    }

    @Test
    fun `empty reads return pooled chunks`() {
        val empty = object : ReadableByteChannel {
            override fun read(dst: ByteBuffer) = 0
            override fun isOpen() = true
            override fun close() = Unit
        }
        val queue = ByteQueue(pool)
        assertEquals(0, queue.readFrom(empty, 100))
        assertTrue(queue.isEmpty())
    }
}
