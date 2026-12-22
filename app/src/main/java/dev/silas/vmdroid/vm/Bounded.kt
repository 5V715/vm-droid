package dev.silas.vmdroid.vm

import kotlin.concurrent.thread

/**
 * Runs [action] on a thread of its own and waits for it, but no longer than [timeoutMs]. Returns
 * whether it finished. One that hangs is left behind. [action] must not throw.
 */
internal fun finishesWithin(timeoutMs: Long, name: String, action: () -> Unit): Boolean {
    val runner = thread(name = name, isDaemon = true, block = action)
    runner.join(timeoutMs)
    return !runner.isAlive
}
