package dev.silas.vmdroid.link

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Messages that wait to be written to the guest, limited in number, and the large ones in bytes too:
 * the number alone would let a browser park gigabytes of clipboard texts here.
 */
class SendQueue {
    private val queue = LinkedBlockingQueue<ByteArray>(MAX_MESSAGES)
    private val large = Backlog(MAX_LARGE_BYTES)

    /** Returns false, without waiting, if [message] is too much. */
    fun offer(message: ByteArray): Boolean {
        val counted = message.size > LARGE
        if (counted && !large.add(message.size)) return false
        if (queue.offer(message)) return true
        if (counted) large.remove(message.size)
        return false
    }

    fun poll(timeout: Long, unit: TimeUnit): ByteArray? = queue.poll(timeout, unit)?.also(::taken)

    fun clear() = generateSequence(queue::poll).forEach(::taken)

    private fun taken(message: ByteArray) {
        if (message.size > LARGE) large.remove(message.size)
    }

    private companion object {
        const val MAX_MESSAGES = 4096
        const val LARGE = 8 * 1024
        const val MAX_LARGE_BYTES = 4L * 1024 * 1024
    }
}
