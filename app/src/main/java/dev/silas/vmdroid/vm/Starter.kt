package dev.silas.vmdroid.vm

import dev.silas.vmdroid.link.DiskLink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * One start at a time, from the tap on Start until the keys are handed over: a second flow would
 * replace the key that the first one is about to use. Lives as long as the activity, because the
 * recovery key must not outlive its screen. Used on the main thread only.
 */
class Starter(
    private val flow: StartFlow,
    /** Whether the VM is off and no other start is under way. */
    private val mayStart: () -> Boolean,
    private val hasImage: () -> Boolean,
    /** Starts the VM with the keys. Throws an [IllegalStateException] if Android does not allow it. */
    private val handOver: (StartKeys) -> Unit,
) {
    private val mutable = MutableStateFlow<StartStep?>(null)

    /** Null while there is nothing to show or ask. */
    val step: StateFlow<StartStep?> = mutable

    private var asking = false

    /** Belong to the recovery key on the screen. */
    private var unconfirmed: StartKeys? = null

    /** The recovery key as typed, for when the prompt after it is cancelled. Only ever in memory. */
    var typed = ""
        private set

    val idle: Boolean get() = !asking && unconfirmed == null && mayStart()

    suspend fun start() {
        if (!idle) return
        if (!hasImage()) {
            mutable.value = StartStep.NeedImage
            return
        }
        ask { flow.begin() }
    }

    suspend fun recover(typed: String) {
        if (!idle) return
        this.typed = typed
        val tryStoredKey = (step.value as? StartStep.NeedRecoveryKey)?.tryStoredKey == true
        ask { flow.withRecoveryKey(typed, tryStoredKey) }
    }

    private suspend fun ask(question: suspend () -> Pair<StartStep, StartKeys?>) {
        asking = true
        mutable.value = StartStep.Starting
        var answer: Pair<StartStep, StartKeys?>? = null
        try {
            answer = question()
        } finally {
            asking = false
            // Cancelled with the activity.
            if (answer == null) mutable.value = null
        }
        val (step, keys) = answer
        if (step !is StartStep.NeedRecoveryKey) typed = ""
        mutable.value = step
        if (step is StartStep.ShowRecoveryKey) unconfirmed = keys else keys?.let(::give)
    }

    /** The person has saved the recovery key that is shown. */
    fun recoveryKeySaved() {
        val keys = unconfirmed ?: return
        unconfirmed = null
        give(keys)
    }

    private fun give(keys: StartKeys) {
        mutable.value = try {
            handOver(keys)
            null
        } catch (_: IllegalStateException) {
            keys.clear()
            StartStep.Failed("Android did not allow the start. Keep the app open and try again.")
        }
    }

    /** The service never took the keys. */
    fun notStarted() {
        if (idle) mutable.value = StartStep.Failed("Linux did not start. Try again.")
    }

    /** After the disk refused the key that the phone had, or a recovery key; [problem] says which. */
    fun askForRecoveryKey(problem: String) {
        // The stored key would only be refused again.
        if (idle) mutable.value = StartStep.NeedRecoveryKey(problem, tryStoredKey = problem != DiskLink.WRONG_KEY)
    }

    /** Drops what is shown. A recovery key that was not confirmed is worth nothing afterwards. */
    fun leave() {
        unconfirmed?.clear()
        unconfirmed = null
        typed = ""
        if (!asking) mutable.value = null
    }
}
