package dev.silas.vmdroid.vm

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

    /** A call that is already on its way then says nothing any more. */
    @Synchronized
    fun end() {
        ended = true
    }

    private companion object {
        val NAMES = listOf("none", "light", "moderate", "severe", "critical", "emergency", "shutdown")
    }
}
