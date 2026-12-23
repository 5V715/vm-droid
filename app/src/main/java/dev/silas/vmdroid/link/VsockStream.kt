package dev.silas.vmdroid.link

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.Closeable
import java.io.DataInputStream
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Closing a descriptor does not wake a thread that is blocked reading it. So this polls, and fails
 * within [POLL_MS] after [cancel] once there is nothing left to read.
 */
class CancellableInput(private val descriptor: FileDescriptor) : InputStream() {
    @Volatile
    private var cancelled = false
    private val one = ByteArray(1)

    fun cancel() {
        cancelled = true
    }

    override fun read(): Int = if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        try {
            val poll = StructPollfd().apply {
                fd = descriptor
                events = OsConstants.POLLIN.toShort()
            }
            while (true) {
                while (Os.poll(arrayOf(poll), POLL_MS) == 0) {
                    if (cancelled) throw IOException("closed")
                }
                readSome(buffer, offset, length)?.let { return it }
                if (cancelled) throw IOException("closed")
            }
        } catch (e: ErrnoException) {
            throw IOException(e)
        }
    }

    /** Null if there was nothing after all, which only a descriptor that does not block says, see [VsockWritePort]. */
    private fun readSome(buffer: ByteArray, offset: Int, length: Int): Int? = try {
        Os.read(descriptor, buffer, offset, length).takeIf { it > 0 } ?: -1
    } catch (e: ErrnoException) {
        if (e.errno != OsConstants.EAGAIN) throw e
        null
    }

    private companion object {
        const val POLL_MS = 100
    }
}

/** Both directions of a connection to the guest. */
interface LinkStream : Closeable {
    val input: DataInputStream
    val output: OutputStream

    /** Safe from any thread. The reading thread then fails and calls [close]. */
    fun cancel()

    /** Only once no thread reads any more. */
    override fun close()
}

class VsockStream(private val descriptor: ParcelFileDescriptor) : LinkStream {
    private val source = CancellableInput(descriptor.fileDescriptor)
    override val input = DataInputStream(source.buffered(64 * 1024))

    override val output: OutputStream = FileOutputStream(descriptor.fileDescriptor)

    override fun cancel() = source.cancel()

    override fun close() {
        runCatching { descriptor.close() }
    }
}

/**
 * [VsockStream] for the audio link, whose writer must not wait for ever for a guest that stopped reading.
 *
 * Shutting the connection down would free a waiting writer, but a Pixel 9a with Android 17 refuses that (EACCES).
 */
class AudioVsockStream private constructor(
    private val stream: VsockStream, override val output: BoundedOutput,
) : LinkStream by stream {
    constructor(descriptor: ParcelFileDescriptor, support: WaitSupport) :
        this(VsockStream(descriptor), BoundedOutput(VsockWritePort(descriptor.fileDescriptor), support))

    override fun cancel() {
        output.cancel()
        stream.cancel()
    }
}

/**
 * Writing without blocking. Waiting alone is not enough: Linux's vsock reports room as soon as there is one byte, and a
 * blocking write then still waits until the rest of the message has room too.
 *
 * O_NONBLOCK is for both directions of the connection, so [CancellableInput] can cope with it.
 *
 * Not proven on a phone: that Android allows O_NONBLOCK and polling for POLLOUT on the guest's connections. Polling them
 * for POLLIN works. If it refuses, [WaitSupport] says so in the log.
 */
private class VsockWritePort(private val descriptor: FileDescriptor) : WritePort {
    private val plain = FileOutputStream(descriptor)

    override fun waitWritable(timeoutMs: Int): Boolean {
        val poll = StructPollfd().apply {
            fd = descriptor
            events = OsConstants.POLLOUT.toShort()
        }
        val ready = orFailed { Os.poll(arrayOf(poll), timeoutMs) }
        if (ready > 0 && poll.revents.toInt() and OsConstants.POLLOUT == 0) throw IOException("the connection has ended")
        return ready > 0
    }

    override fun stopBlocking() {
        orFailed {
            val flags = Os.fcntlInt(descriptor, OsConstants.F_GETFL, 0)
            Os.fcntlInt(descriptor, OsConstants.F_SETFL, flags or OsConstants.O_NONBLOCK)
        }
    }

    override fun writeSome(bytes: ByteArray, offset: Int, length: Int): Int = try {
        Os.write(descriptor, bytes, offset, length)
    } catch (e: ErrnoException) {
        if (e.errno != OsConstants.EAGAIN) throw IOException(e)
        0
    }

    override fun writeBlocking(bytes: ByteArray, offset: Int, length: Int) = plain.write(bytes, offset, length)

    override fun now() = System.nanoTime() / 1_000_000

    private inline fun <T> orFailed(call: () -> T): T = try {
        call()
    } catch (e: ErrnoException) {
        throw WaitFailedException(e.errno, e.message ?: e.toString())
    }
}
