package dev.silas.vmdroid.vm

/**
 * Carries the keys of one start from the activity, which asks for the fingerprint, to the service,
 * which runs the VM. They fit in no Intent: those pass through Android's system process.
 */
class StartHandover {
    private var keys: StartKeys? = null

    /** Whether keys wait for the service, so a start is under way. */
    @get:Synchronized
    val waiting: Boolean get() = keys != null

    /** Keys that are still waiting are cleared. */
    @Synchronized
    fun offer(new: StartKeys) {
        clear()
        keys = new
    }

    /** The keys, once. The caller has to clear them. */
    @Synchronized
    fun take(): StartKeys? = keys.also { keys = null }

    /** For a start that does not come. */
    @Synchronized
    fun clear() {
        keys?.clear()
        keys = null
    }
}
