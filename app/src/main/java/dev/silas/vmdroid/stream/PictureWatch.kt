package dev.silas.vmdroid.stream

/**
 * Decides when to send the current picture again and when to start a presenter again that stopped.
 * For one connection, on its thread.
 */
internal class PictureWatch {
    enum class Failure {
        /** Restart it in a while, and say so with [retrying]. */
        RETRY,

        /** A restart is on its way already. */
        ALREADY_DUE,

        /** It has failed too often without a single picture in between. */
        GIVE_UP,
    }

    private var lastPosted = 0L
    private var lastEncoded = 0L
    private var failures = 0
    private var restartDue = false

    /**
     * To be asked once a second with the number of pictures [posted] so far. True if there is one, but
     * none came since the last time: the encoder or the network may have dropped it, and the guest
     * draws no other until something changes.
     */
    fun isStill(posted: Long): Boolean {
        val still = posted > 0 && posted == lastPosted && !restartDue
        lastPosted = posted
        return still
    }

    fun failed(): Failure {
        if (restartDue) return Failure.ALREADY_DUE
        if (++failures >= MAX_FAILURES) return Failure.GIVE_UP
        restartDue = true
        return Failure.RETRY
    }

    fun retrying() {
        restartDue = false
    }

    /** The number of pictures encoded so far; a higher one proves that pictures arrive. */
    fun encoded(total: Long) {
        if (total > lastEncoded) failures = 0
        lastEncoded = total
    }

    private companion object {
        const val MAX_FAILURES = 5
    }
}
