package com.netflow.predict.engine.loop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LoopPrimitivesTest {

    private class Recorder(val name: Int, val fired: MutableList<Int>) : TimerNode() {
        override fun onTimer(now: Long) {
            fired.add(name)
        }
    }

    @Test
    fun `timers fire in deadline order and can move both ways`() {
        val queue = TimerQueue()
        val fired = ArrayList<Int>()
        val nodes = (0 until 10).map { Recorder(it, fired) }
        nodes.forEachIndexed { i, node -> queue.schedule(node, 100L - i) }
        queue.schedule(nodes[0], 50) // earlier
        queue.schedule(nodes[9], 200) // later
        queue.cancel(nodes[5])
        assertEquals(50L, queue.nextDeadline())
        queue.runExpired(150)
        assertEquals(listOf(0, 8, 7, 6, 4, 3, 2, 1), fired)
        assertTrue(nodes[9].isTimerScheduled)
        assertFalse(nodes[5].isTimerScheduled)
        queue.runExpired(200)
        assertEquals(9, fired.last())
        assertEquals(0, queue.size)
    }

    @Test
    fun `scheduleNoLaterThan only moves deadlines earlier`() {
        val queue = TimerQueue()
        val node = Recorder(1, ArrayList())
        queue.scheduleNoLaterThan(node, 100)
        queue.scheduleNoLaterThan(node, 300)
        assertEquals(100L, queue.nextDeadline())
        queue.scheduleNoLaterThan(node, 40)
        assertEquals(40L, queue.nextDeadline())
    }

    @Test
    fun `random heap operations keep order`() {
        val random = Random(3)
        val queue = TimerQueue()
        val fired = ArrayList<Int>()
        val nodes = (0 until 500).map { Recorder(it, fired) }
        val deadlines = HashMap<Int, Long>()
        repeat(5_000) {
            val node = nodes[random.nextInt(nodes.size)]
            if (random.nextInt(4) == 0) {
                queue.cancel(node)
                deadlines.remove(node.name)
            } else {
                val deadline = random.nextInt(10_000).toLong()
                queue.schedule(node, deadline)
                deadlines[node.name] = deadline
            }
        }
        queue.runExpired(Long.MAX_VALUE - 1)
        assertEquals(deadlines.size, fired.size)
        val firedDeadlines = fired.map { deadlines.getValue(it) }
        assertEquals(firedDeadlines.sorted(), firedDeadlines)
    }

    private class Item(val id: Int) : LruNode() {
        override fun onTimer(now: Long) = Unit
    }

    @Test
    fun `lru list orders by most recent use`() {
        val list = LruList<Item>()
        val items = (0 until 4).map { Item(it) }
        items.forEach(list::addLast)
        list.moveToLast(items[0])
        assertEquals(1, list.first()?.id)
        list.remove(items[1])
        assertEquals(2, list.first()?.id)
        list.remove(items[2])
        list.remove(items[3])
        assertEquals(0, list.first()?.id)
        list.remove(items[0])
        assertNull(list.first())
        assertEquals(0, list.size)
    }

    @Test
    fun `packet ring hands packets across threads in order with back-pressure`() {
        val ring = PacketRing(capacity = 4, slotSize = 16)
        val total = 10_000
        val producer = Thread {
            for (i in 0 until total) {
                val slot = ring.acquire()
                if (slot < 0) return@Thread
                val buffer = ring.buffer(slot)
                buffer[0] = (i and 0xFF).toByte()
                buffer[1] = ((i ushr 8) and 0xFF).toByte()
                ring.publish(slot, 2)
            }
        }
        producer.start()
        var expected = 0
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (expected < total && System.nanoTime() < deadline) {
            val slot = ring.peek()
            if (slot < 0) {
                Thread.yield()
                continue
            }
            val buffer = ring.buffer(slot)
            val value = (buffer[0].toInt() and 0xFF) or ((buffer[1].toInt() and 0xFF) shl 8)
            assertEquals(expected and 0xFFFF, value)
            assertEquals(2, ring.length(slot))
            ring.release()
            expected++
        }
        producer.join(5_000)
        assertEquals(total, expected)
    }

    @Test
    fun `closing the ring releases a parked producer`() {
        val ring = PacketRing(capacity = 2, slotSize = 4)
        repeat(2) { ring.publish(ring.acquire(), 1) }
        val released = CountDownLatch(1)
        val producer = Thread {
            if (ring.acquire() < 0) released.countDown()
        }
        producer.start()
        Thread.sleep(50)
        ring.close()
        assertTrue(released.await(2, TimeUnit.SECONDS))
    }
}
