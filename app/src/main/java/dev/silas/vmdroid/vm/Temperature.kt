package dev.silas.vmdroid.vm

/** Where the phone's temperature comes from: Android's PowerManager. Each call may throw a [RuntimeException]. */
interface Thermometer {
    /** One of the `THERMAL_STATUS_…` numbers. */
    val status: Int

    fun listen(onChange: (Int) -> Unit)
    fun stopListening()
}

/** The lines in the log about how warm the phone is, for one run of the VM. Safe from any thread. */
class Temperature(private val log: (String) -> Unit) {
    private var last: Int? = null
    private var ended = false

    /** [status] is one of the `THERMAL_STATUS_…` numbers of Android's PowerManager. */
    @Synchronized
    fun changed(status: Int) {
        if (ended || status == last) return
        last = status
        log("Phone temperature: ${NAMES.getOrNull(status) ?: status}")
    }

    /** Follows [thermometer] while [run] runs. That it fails never keeps the VM from running. */
    fun <T> during(thermometer: Thermometer, run: () -> T): T {
        val listening = try {
            changed(thermometer.status)
            thermometer.listen(::changed)
            true
        } catch (_: RuntimeException) {
            log("Phone temperature: not available")
            false
        }
        try {
            return run()
        } finally {
            end()
            if (listening) try {
                thermometer.stopListening()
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

    private companion object {
        val NAMES = listOf("none", "light", "moderate", "severe", "critical", "emergency", "shutdown")
    }
}
