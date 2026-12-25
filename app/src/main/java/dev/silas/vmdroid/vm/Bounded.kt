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

/** Runs [start]. If that fails in any way, also with an [Error], runs [cleanUp] and throws what [start] did. */
internal inline fun startOrCleanUp(cleanUp: () -> Unit, start: () -> Unit) {
    try {
        start()
    } catch (problem: Throwable) {
        try {
            cleanUp()
        } catch (second: Exception) {
            problem.addSuppressed(second)
        }
        throw problem
    }
}
