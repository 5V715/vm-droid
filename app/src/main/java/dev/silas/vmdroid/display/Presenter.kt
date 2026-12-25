package dev.silas.vmdroid.display

import android.view.Surface
import kotlin.concurrent.thread

/**
 * Shows the VM's frames on [surface] until [close], beginning with the current one if there is any.
 *
 * [onSize] is told the size of the pictures before the first one and whenever it changes, always
 * before the picture that has it. Both callbacks come on the presenter's thread and must not call [close].
 */
class Presenter(
    framebuffer: SharedFramebuffer,
    surface: Surface,
    onSize: (width: Int, height: Int) -> Unit,
    onFailure: (String) -> Unit,
) : AutoCloseable {
    private val handle = NativeFramebuffer.create()
    private val worker = thread(name = "presenter", priority = Thread.MAX_PRIORITY) {
        val result = framebuffer.present(handle, surface, onSize)
        if (result != 0) onFailure("the surface stopped accepting pictures (error $result)")
    }

    /** Frames shown so far. */
    val frames: Long get() = synchronized(this) { if (closed) 0 else NativeFramebuffer.frames(handle) }
    private var closed = false

    /** The reads since the last call of this, or since the start. Null once closed. */
    internal fun takeReads(): Reads? = synchronized(this) {
        if (closed) return null
        val values = LongArray(4)
        NativeFramebuffer.takeReads(handle, values)
        Reads(values[0], values[1], values[2], values[3])
    }

    /** Returns once the surface is no longer used, so that it can be released. */
    override fun close() = synchronized(this) {
        if (closed) return
        closed = true
        NativeFramebuffer.stop(handle)
        worker.join()
        NativeFramebuffer.destroy(handle)
    }
}
