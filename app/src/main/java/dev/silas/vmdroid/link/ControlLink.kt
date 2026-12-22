package dev.silas.vmdroid.link

import android.os.ParcelFileDescriptor
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** What the guest says about itself once its desktop is up. */
data class GuestInfo(
    val renderer: String,
    val accelerated: Boolean,
    /** Of the installed system, on the data disk. */
    val version: Int,
    /** Of the system disk that Linux was started with. Null if the guest does not say. */
    val image: Int? = null,
) {
    val isOld get() = version < NEEDED_VERSION

    /** Updates only go forward, so an older image leaves the system as it is, but its kernel is used. */
    val hasOlderImage get() = image != null && image < version

    companion object {
        /** The content of guest/overlay/etc/glassvm/version. */
        const val NEEDED_VERSION = 28

        /** Takes the HELLO's `image` as the JSON parser gave it. */
        fun imageVersion(value: Any?): Int? = (value as? Int)?.takeIf { it in 1..100_000 }
    }
}

/** Input, text and shutdown requests for the guest. Reconnects between [start] and [close]. */
class ControlLink(
    private val connect: (Long) -> ParcelFileDescriptor,
    private val onGuest: (GuestInfo?) -> Unit,
    private val log: (String) -> Unit,
    private val onClipboard: (String) -> Unit = {},
) {
    private val queue = SendQueue()

    @Volatile
    private var closed = false

    @Volatile
    private var connected = false

    @Volatile
    private var current: VsockStream? = null

    private val worker = thread(start = false, name = "control-link", isDaemon = true) { run() }

    fun start() = worker.start()

    /** Never blocks. Input that arrives while the guest is not connected is dropped. */
    fun send(type: Int, payload: ByteArray = ByteArray(0)): Boolean = connected && queue.offer(Protocol.encode(type, payload))

    /** After this returns, the callbacks are not called any more. */
    fun close() {
        closed = true
        current?.cancel()
        worker.interrupt()
        worker.join(CLOSE_TIMEOUT_MS)
    }

    private fun run() {
        while (!closed) {
            try {
                VsockStream(connect(Protocol.CONTROL_PORT)).use { stream ->
                    current = stream
                    if (!closed) serve(stream)
                }
            } catch (_: InterruptedException) {
                break
            } catch (e: Exception) {
                // Expected every time until the guest has booted, so only a lost link is logged.
                if (connected) log("guest connection lost: ${e.message}")
            }
            if (connected) {
                connected = false
                if (!closed) onGuest(null)
            }
            queue.clear()
            try {
                if (!closed) Thread.sleep(RETRY_MS)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    private fun serve(stream: VsockStream) {
        val hello = Protocol.read(stream.input)
        if (hello.type != Protocol.HELLO) throw IOException("unexpected message ${hello.type}")
        if (closed) return
        val info = JSONObject(hello.payload.decodeToString())
        queue.clear()
        connected = true
        // Called before anything is sent, so the owner can queue the state the guest has to know first.
        onGuest(
            GuestInfo(
                info.optString("renderer", "unknown"), info.optBoolean("accelerated"), info.optInt("version"),
                GuestInfo.imageVersion(info.opt("image")),
            ),
        )

        val reader = thread(name = "control-link-reader", isDaemon = true) {
            // Once for each connection, so that Linux cannot fill the log.
            var dropLogged = false
            runCatching {
                while (true) {
                    val message = Protocol.read(stream.input)
                    when (message.type) {
                        Protocol.ERROR -> log("Linux: ${message.payload.decodeToString()}")
                        Protocol.GUEST_CLIPBOARD -> {
                            val text = guestClipboard(message.payload)
                            if (text != null) {
                                onClipboard(text)
                            } else if (!dropLogged) {
                                dropLogged = true
                                log("Dropped from Linux: a clipboard text that is too long or not UTF-8")
                            }
                        }
                    }
                }
            }
        }
        try {
            while (reader.isAlive) {
                val message = queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                stream.output.write(message)
            }
            throw IOException("the guest closed it")
        } finally {
            stream.cancel()
            reader.joinUninterruptibly()
        }
    }

    private fun Thread.joinUninterruptibly() {
        var interrupted = false
        while (true) {
            try {
                join()
                break
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    private companion object {
        const val RETRY_MS = 500L
        const val CLOSE_TIMEOUT_MS = 3000L
    }
}
