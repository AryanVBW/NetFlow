package com.netflow.predict.engine.loop

/**
 * Something the event loop can wake at a deadline. Each node sits in the [TimerQueue] at most
 * once; owners keep their individual deadlines (retransmission, idle, …) in their own fields and
 * re-arm the node with the earliest one from [onTimer]. Moving a deadline later is therefore free
 * (the node fires early, finds nothing due and re-arms) and only earlier deadlines touch the heap.
 */
internal abstract class TimerNode {
    internal var timerDeadline: Long = NOT_SCHEDULED
    internal var timerIndex: Int = -1

    val isTimerScheduled: Boolean get() = timerIndex >= 0

    /** Called on the event loop once the scheduled deadline passed. The node is unscheduled. */
    abstract fun onTimer(now: Long)

    companion object {
        const val NOT_SCHEDULED = Long.MAX_VALUE
    }
}

/** Binary min-heap of [TimerNode]s keyed by deadline (monotonic milliseconds). Event-loop only. */
internal class TimerQueue {
    private var heap = arrayOfNulls<TimerNode>(INITIAL_CAPACITY)

    var size = 0
        private set

    /** Earliest deadline, or [TimerNode.NOT_SCHEDULED] when empty. */
    fun nextDeadline(): Long = if (size == 0) TimerNode.NOT_SCHEDULED else node(0).timerDeadline

    /** Schedules [node] at [deadline] unless it is already scheduled at or before it. */
    fun scheduleNoLaterThan(node: TimerNode, deadline: Long) {
        if (node.timerIndex >= 0 && node.timerDeadline <= deadline) return
        schedule(node, deadline)
    }

    /** Schedules [node] exactly at [deadline], moving it if needed. */
    fun schedule(node: TimerNode, deadline: Long) {
        if (deadline == TimerNode.NOT_SCHEDULED) {
            cancel(node)
            return
        }
        val index = node.timerIndex
        if (index >= 0) {
            val old = node.timerDeadline
            node.timerDeadline = deadline
            if (deadline < old) siftUp(index) else siftDown(index)
            return
        }
        if (size == heap.size) heap = heap.copyOf(size * 2)
        node.timerDeadline = deadline
        node.timerIndex = size
        heap[size] = node
        size++
        siftUp(size - 1)
    }

    fun cancel(node: TimerNode) {
        val index = node.timerIndex
        if (index < 0) return
        removeAt(index)
    }

    /**
     * Fires every node whose deadline is at or before [now]. A node re-armed for a time that is
     * already due fires again, bounded by [MAX_FIRES_PER_RUN] so a faulty node cannot spin the loop.
     */
    fun runExpired(now: Long) {
        var fired = 0
        while (size > 0 && fired < MAX_FIRES_PER_RUN) {
            val first = node(0)
            if (first.timerDeadline > now) return
            removeAt(0)
            fired++
            first.onTimer(now)
        }
    }

    /** Removes every node without firing it. */
    fun clear() {
        for (i in 0 until size) {
            val n = node(i)
            n.timerIndex = -1
            n.timerDeadline = TimerNode.NOT_SCHEDULED
            heap[i] = null
        }
        size = 0
    }

    // ── Heap internals ───────────────────────────────────────────────────────

    private fun node(index: Int): TimerNode = heap[index] ?: error("timer heap corrupted")

    private fun removeAt(index: Int) {
        val removed = node(index)
        size--
        if (index != size) {
            val last = node(size)
            heap[index] = last
            last.timerIndex = index
            heap[size] = null
            if (last.timerDeadline < removed.timerDeadline) siftUp(index) else siftDown(index)
        } else {
            heap[size] = null
        }
        removed.timerIndex = -1
        removed.timerDeadline = TimerNode.NOT_SCHEDULED
    }

    private fun siftUp(start: Int) {
        var index = start
        val moving = node(index)
        while (index > 0) {
            val parentIndex = (index - 1) ushr 1
            val parent = node(parentIndex)
            if (parent.timerDeadline <= moving.timerDeadline) break
            heap[index] = parent
            parent.timerIndex = index
            index = parentIndex
        }
        heap[index] = moving
        moving.timerIndex = index
    }

    private fun siftDown(start: Int) {
        var index = start
        val moving = node(index)
        while (true) {
            val left = index * 2 + 1
            if (left >= size) break
            val right = left + 1
            var child = left
            if (right < size && node(right).timerDeadline < node(left).timerDeadline) child = right
            val childNode = node(child)
            if (childNode.timerDeadline >= moving.timerDeadline) break
            heap[index] = childNode
            childNode.timerIndex = index
            index = child
        }
        heap[index] = moving
        moving.timerIndex = index
    }

    private companion object {
        const val INITIAL_CAPACITY = 256
        const val MAX_FIRES_PER_RUN = 100_000
    }
}
