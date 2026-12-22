package dev.silas.vmdroid.stream

import java.util.concurrent.atomic.AtomicLong

/** Counts what the browser has sent and nobody has handled yet, so that it cannot fill the memory. */
internal class Backlog(private val limit: Long) {
    private val waiting = AtomicLong()

    /** Returns false, and counts nothing, if a message of [size] is too much. */
    fun add(size: Int): Boolean {
        val cost = size + OVERHEAD
        if (waiting.addAndGet(cost) <= limit) return true
        waiting.addAndGet(-cost)
        return false
    }

    fun remove(size: Int) {
        waiting.addAndGet(-(size + OVERHEAD))
    }

    private companion object {
        /** About what a queued message takes besides its content. */
        const val OVERHEAD = 100L
    }
}
