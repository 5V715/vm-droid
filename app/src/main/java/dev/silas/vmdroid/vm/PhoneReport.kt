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
        val listening = try {
            changed(source.status)
            source.listen(::changed)
            true
        } catch (_: RuntimeException) {
            log("$name: not available")
            false
        }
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

    /** A call that is already on its way then says nothing any more. */
    @Synchronized
    fun end() {
        ended = true
    }
}
