package dev.silas.vmdroid.link

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream

/**
 * A connection of the audio link, whose writer must not wait for ever for a guest that stopped reading.
 *
 * Shutting the connection down would free a waiting writer, but a Pixel 9a with Android 17 refuses that (EACCES).
 *
 * Once cancelled, it also reads nothing more. [CancellableInput] alone goes on for as long as something comes, which the
 * other links need, but here a guest could then keep a failed connection open by sending a large message slowly.
 */
class AudioStream(private val stream: LinkStream, port: WritePort, support: WaitSupport) : LinkStream by stream {
    @Volatile
    private var cancelled = false

    override val input = DataInputStream(object : InputStream() {
        override fun read(): Int = open().read()
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = open().read(buffer, offset, length)
    })
    override val output = BoundedOutput(port, support)

    private fun open(): InputStream = if (cancelled) throw IOException("closed") else stream.input

    override fun cancel() {
        cancelled = true
        output.cancel()
        stream.cancel()
    }
}
