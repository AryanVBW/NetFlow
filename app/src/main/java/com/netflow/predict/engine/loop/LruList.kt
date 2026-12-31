package com.netflow.predict.engine.loop

/** Links stored inside an element of an [LruList] so that touching it never allocates. */
internal abstract class LruNode : TimerNode() {
    internal var lruPrev: LruNode? = null
    internal var lruNext: LruNode? = null
    internal var lruLinked = false
}

/**
 * Intrusive doubly-linked list ordered from least to most recently used. Used to evict the
 * least recently active flow when a table reaches its cap. Event-loop only.
 */
internal class LruList<T : LruNode> {
    private var head: LruNode? = null
    private var tail: LruNode? = null

    var size = 0
        private set

    /** Least recently used element, or null. */
    @Suppress("UNCHECKED_CAST")
    fun first(): T? = head as T?

    fun addLast(node: T) {
        if (node.lruLinked) {
            moveToLast(node)
            return
        }
        node.lruPrev = tail
        node.lruNext = null
        tail?.let { it.lruNext = node } ?: run { head = node }
        tail = node
        node.lruLinked = true
        size++
    }

    /** Marks [node] as most recently used. */
    fun moveToLast(node: T) {
        if (!node.lruLinked || tail === node) return
        unlink(node)
        node.lruPrev = tail
        node.lruNext = null
        tail?.let { it.lruNext = node } ?: run { head = node }
        tail = node
    }

    fun remove(node: T) {
        if (!node.lruLinked) return
        unlink(node)
        node.lruLinked = false
        size--
    }

    private fun unlink(node: LruNode) {
        val prev = node.lruPrev
        val next = node.lruNext
        if (prev != null) prev.lruNext = next else head = next
        if (next != null) next.lruPrev = prev else tail = prev
        node.lruPrev = null
        node.lruNext = null
    }
}
