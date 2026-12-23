package dev.silas.vmdroid.link

import java.io.IOException
import java.io.OutputStream

/** A system call that waiting for a descriptor needs has failed with [errno]. */
class WaitFailedException(val errno: Int, message: String) : IOException(message)

/** What [BoundedOutput] needs of a connection. Failures are [IOException]s. */
interface WritePort {
    /** Whether something can be written, after at most [timeoutMs]. May throw a [WaitFailedException]. */
    fun waitWritable(timeoutMs: Int): Boolean

    /** From now on [writeSome] does not wait. If it throws a [WaitFailedException], nothing has changed. */
    fun stopBlocking()

    /** Writes what there is room for and returns how much that was, which can be 0. */
    fun writeSome(bytes: ByteArray, offset: Int, length: Int): Int

    /** Writes everything and waits as long as that takes. Not after [stopBlocking]. */
    fun writeBlocking(bytes: ByteArray, offset: Int, length: Int)

    /** Milliseconds of a clock that never goes back. */
    fun now(): Long
}

/** Whether Android lets the app wait for its connections, for a whole run of the VM. Says once if not. */
class WaitSupport(private val log: (String) -> Unit) {
    @Volatile
    var refused = false
        private set

    @Synchronized
    fun refuse(reason: String) {
        if (!refused) log("a Linux that hangs can block the microphone's connection, Android refuses to wait for it: $reason")
        refused = true
    }
}

/**
 * Writes to a guest that may stop reading. A write fails [LIMIT_MS] after it began, or about [WAIT_MS] after [cancel],
 * and then a part of the message may have gone out, so the connection is of no more use.
 *
 * If the system refuses the waiting (see [REFUSALS]) at the first write, this writes as a plain stream does, without any limit.
 *
 * Only one thread may write.
 */
class BoundedOutput(private val port: WritePort, private val support: WaitSupport) : OutputStream() {
    @Volatile
    private var cancelled = false

    /** Whether waiting works on this connection, and writing does not block any more. */
    private var bounded = false

    /** Safe from any thread. */
    fun cancel() {
        cancelled = true
    }

    override fun write(b: Int) = write(byteArrayOf(b.toByte()))

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        val deadline = port.now() + LIMIT_MS
        var done = 0
        while (done < length) {
            if (cancelled) throw IOException("closed")
            if (support.refused && !bounded) return port.writeBlocking(bytes, offset, length)
            val left = deadline - port.now()
            if (left <= 0) throw IOException("Linux did not take the microphone's sound for ${LIMIT_MS / 1000} s")
            if (!hasRoom(minOf(left, WAIT_MS).toInt()) || cancelled) continue
            val written = port.writeSome(bytes, offset + done, length - done)
            // Should not happen after a wait that found room. If it does, this must not spin.
            if (written == 0) Thread.sleep(PAUSE_MS)
            done += written
        }
    }

    private fun hasRoom(timeoutMs: Int): Boolean = try {
        port.waitWritable(timeoutMs).also {
            if (it && !bounded) {
                port.stopBlocking()
                bounded = true
            }
        }
    } catch (e: WaitFailedException) {
        // Once the descriptor does not block, there is no way back to a plain stream. And an error that says nothing
        // about what Android allows, such as too little memory, only ends this connection.
        if (bounded || cancelled || e.errno !in REFUSALS) throw e
        support.refuse(firstLine(e))
        false
    }

    private companion object {
        const val LIMIT_MS = 2000L
        const val WAIT_MS = 250L
        const val PAUSE_MS = 10L

        /** EPERM, EACCES, EINVAL and ENOSYS. As numbers, which Linux never changes, to be testable without Android. */
        val REFUSALS = setOf(1, 13, 22, 38)
    }
}
