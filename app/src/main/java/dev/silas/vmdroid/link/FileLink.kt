package dev.silas.vmdroid.link

import dev.silas.vmdroid.files.FileServer
import java.io.IOException
import kotlin.concurrent.thread

/** Lets Linux use the shared folder. Reconnects between [start] and [close]. */
class FileLink(
    private val ready: () -> Boolean,
    private val connect: (Long) -> LinkStream,
    /** The folder's server, or null when no folder is shared. */
    private val server: () -> FileServer?,
    /** For the whole run of the VM. */
    private val lines: LinkLines,
) {
    @Volatile
    private var closed = false

    @Volatile
    private var current: LinkStream? = null

    private val worker = thread(start = false, name = "file-link", isDaemon = true) { run() }

    fun start() {
        lines.begin()
        worker.start()
    }

    fun close() {
        closed = true
        current?.cancel()
        worker.interrupt()
        worker.join(CLOSE_TIMEOUT_MS)
    }

    private fun run() {
        while (!closed) {
            try {
                val files = server()
                if (files != null && ready()) {
                    connect(Protocol.FILES_PORT).use { stream ->
                        current = stream
                        lines.connected()
                        while (!closed) {
                            val message = Protocol.read(stream.input)
                            if (message.type != Protocol.FILE_REQUEST) throw IOException("unexpected message ${message.type}")
                            stream.output.write(Protocol.encode(Protocol.FILE_REPLY, files.handle(message.payload)))
                            stream.output.flush()
                        }
                    }
                }
            } catch (_: InterruptedException) {
                break
            } catch (e: Exception) {
                if (!closed) lines.failed(e)
            }
            try {
                if (!closed) Thread.sleep(RETRY_MS)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    private companion object {
        const val RETRY_MS = 1000L
        const val CLOSE_TIMEOUT_MS = 3000L
    }
}
