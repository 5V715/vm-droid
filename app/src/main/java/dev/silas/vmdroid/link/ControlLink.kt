package dev.silas.vmdroid.link

import org.json.JSONException
import org.json.JSONObject
import java.io.EOFException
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

        /** Enough for all fields; the guest's own is about 100 bytes. */
        const val MAX_HELLO = 4 * 1024
        private const val MAX_RENDERER = 100

        /**
         * The content of a HELLO. The guest is not trusted: a field of the wrong type counts as missing. Throws an
         * [IOException] that quotes nothing of it.
         */
        fun parse(hello: ByteArray): GuestInfo = try {
            val info = JSONObject(hello.decodeToString())
            // Not optString and the like: they convert, and turning nested arrays into text calls itself for each.
            GuestInfo(
                renderer = plainLine(info.opt("renderer") as? String ?: "unknown", MAX_RENDERER),
                accelerated = info.opt("accelerated") as? Boolean ?: false,
                version = info.opt("version") as? Int ?: 0,
                image = imageVersion(info.opt("image")),
            )
        } catch (_: JSONException) {
            throw IOException("it is malformed")
        } catch (_: StackOverflowError) {
            // Android's parser calls itself for every bracket.
            throw IOException("it is malformed")
        }

        /** Takes the HELLO's `image` as the JSON parser gave it. */
        fun imageVersion(value: Any?): Int? = (value as? Int)?.takeIf { it in 1..100_000 }
    }
}

/**
 * Input, text and shutdown requests for the guest. Reconnects between [start] and [close].
 *
 * The guest is not trusted: what it says is bounded and cleaned before it is shown, logged or passed on.
 */
class ControlLink(
    private val connect: (Long) -> LinkStream,
    private val onGuest: (GuestInfo?) -> Unit,
    private val log: (String) -> Unit,
    /** Called as often as the guest likes, so it must neither wait nor keep every text. */
    private val onClipboard: (String) -> Unit = {},
    /** Milliseconds of a clock that never goes back. */
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val queue = SendQueue()

    @Volatile
    private var closed = false

    @Volatile
    private var connected = false

    @Volatile
    private var current: LinkStream? = null

    /** Only used on [worker]. */
    private var refusalLogged = false

    /** One for the whole boot: Linux could reconnect to start the count again. Used by one reader after the other. */
    private val errors = ErrorLines(now, log)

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
                connect(Protocol.CONTROL_PORT).use { stream ->
                    current = stream
                    if (!closed) serve(stream)
                }
            } catch (_: InterruptedException) {
                break
            } catch (e: Exception) {
                // Expected every time until the guest has booted, so only a lost link is logged.
                if (connected) log("guest connection lost: ${if (e is IOException) e.message else e.javaClass.simpleName}")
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

    /** Null if it was refused. Fails if the connection does before anything came. */
    private fun greeting(stream: LinkStream): GuestInfo? {
        val type = stream.input.readUnsignedByte()
        return try {
            if (type != Protocol.HELLO) throw IOException("unexpected message $type")
            GuestInfo.parse(Protocol.readPayload(stream.input, GuestInfo.MAX_HELLO))
        } catch (e: IOException) {
            // Once: the link keeps trying, and Linux must not fill the log.
            if (!refusalLogged && !closed && e !is EOFException) log("Linux's greeting was refused: ${e.message}")
            refusalLogged = true
            null
        }
    }

    private fun serve(stream: LinkStream) {
        val guest = greeting(stream) ?: return
        if (closed) return
        queue.clear()
        connected = true
        // Called before anything is sent, so the owner can queue the state the guest has to know first.
        onGuest(guest)

        val reader = thread(name = "control-link-reader", isDaemon = true) {
            // Once for each connection, so that Linux cannot fill the log.
            var dropLogged = false
            runCatching {
                while (true) {
                    val message = Protocol.read(stream.input)
                    when (message.type) {
                        Protocol.ERROR -> errors.add(message.payload)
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

/** Linux's own error messages in the log: each one short line, and not too many. */
private class ErrorLines(private val now: () -> Long, private val log: (String) -> Unit) {
    private var since = 0L
    private var count = 0

    fun add(payload: ByteArray) {
        if (count > 0 && now() - since >= WINDOW_MS) count = 0
        if (count == 0) since = now()
        // Stops counting there, so that it cannot overflow.
        if (count > MAX_LINES) return
        if (count++ == MAX_LINES) return log("Linux: more errors are left out for a minute")
        log("Linux: ${plainLine(payload.decodeToString(endIndex = minOf(payload.size, MAX_BYTES)), MAX_LENGTH)}")
    }

    private companion object {
        const val WINDOW_MS = 60_000L
        const val MAX_LINES = 10
        const val MAX_LENGTH = 500

        /** The rest would not be shown. */
        const val MAX_BYTES = 4 * 1024
    }
}
