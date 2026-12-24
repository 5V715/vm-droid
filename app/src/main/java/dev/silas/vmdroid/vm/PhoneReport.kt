package dev.silas.vmdroid.vm

/** A state of the phone that changes. Each call may throw a [RuntimeException]. */
interface Watched<T> {
    val status: T

    fun listen(onChange: (T) -> Unit)
    fun stopListening()
}

/** The lines in the log about one such state, [name], for one run of the VM. Safe from any thread. */
open class PhoneReport<T>(private val name: String, private val words: (T) -> String, private val log: (String) -> Unit) {
    private var last: T? = null
    private var ended = false

    @Synchronized
    fun changed(status: T) {
        if (ended || status == last) return
        last = status
        log("$name: ${words(status)}")
    }

    /** Follows [source] while [run] runs. That it fails never keeps the VM from running. */
    fun <R> during(source: Watched<T>, run: () -> R): R {
        // The listener first: a change between reading and listening would be missed.
        val listening = succeeds { source.listen(::changed) }
        // Locked, so that a change that comes meanwhile is said after what was read.
        val read = succeeds { synchronized(this) { changed(source.status) } }
        if (!listening || !read) log("$name: not available")
        try {
            return run()
        } finally {
            end()
            if (listening) try {
                source.stopListening()
            } catch (_: RuntimeException) {
                // It is of no more use anyway, and says nothing after the end.
            }
        }
    }

    /** Whether [action] went through. */
    private fun succeeds(action: () -> Unit) = try {
        action()
        true
    } catch (_: RuntimeException) {
        false
    }

    /** A call that is already on its way then says nothing any more. */
    @Synchronized
    fun end() {
        ended = true
    }
}
