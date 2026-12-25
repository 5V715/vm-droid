package dev.silas.vmdroid.vm

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Carries the keys of one start from the activity, which asks for the fingerprint, to the service,
 * which runs the VM. They fit in no Intent: those pass through Android's system process.
 */
class StartHandover {
    private var keys: StartKeys? = null

    private val mutableWaiting = MutableStateFlow(false)

    /** Whether keys wait for the service, so a start is under way. */
    val waiting: StateFlow<Boolean> = mutableWaiting

    /** Keys that are still waiting are cleared. */
    @Synchronized
    fun offer(new: StartKeys) {
        clear()
        keys = new
        mutableWaiting.value = true
    }

    /** The keys, once. The caller has to clear them. */
    @Synchronized
    fun take(): StartKeys? = keys.also {
        keys = null
        mutableWaiting.value = false
    }

    /** For a service that did not come in time. Clears [offered] and returns true if they still wait. */
    @Synchronized
    fun expire(offered: StartKeys): Boolean {
        if (keys !== offered) return false
        clear()
        return true
    }

    /** For a start that does not come. */
    @Synchronized
    fun clear() {
        take()?.clear()
    }
}
