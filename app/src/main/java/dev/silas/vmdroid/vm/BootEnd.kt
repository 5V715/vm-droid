package dev.silas.vmdroid.vm

import dev.silas.vmdroid.link.plainLine

/** How Linux ended, by the last line that its kernel prints on the console. */
enum class LinuxEnd(internal val words: String) {
    POWER_OFF("Linux powered off"),
    RESTART("Linux restarted. The VM does not start again by itself: that needs Start and a confirmation on the phone"),
    HALT("Linux halted"),
    ;

    companion object {
        /** The kernel's time stamp, the caller if it is configured to name it, and nothing before or after. */
        private val LINE = Regex("""\[ *\d+\.\d{6}](?:\[ *[TC]\d+])? reboot: (Power down|Restarting system(?: with command '.*')?|System halted)""")

        /**
         * Null unless [line] is such a line as a whole, so that other output that contains the words does not count.
         *
         * A guest can still forge it, for example through /dev/kmsg. It gains nothing: all that follows is that
         * its own VM is turned off, which it can have anyway.
         */
        fun from(line: String): LinuxEnd? = when (LINE.matchEntire(line)?.groupValues?.get(1)?.first()) {
            null -> null
            'P' -> POWER_OFF
            'R' -> RESTART
            else -> HALT
        }
    }
}

/**
 * Decides when one boot of the VM is over. Separate from [VmController] because it needs nothing of Android.
 *
 * Android notices the end only when the VM's process exits, and on some phones that does not happen after Linux
 * has powered off. By the kernel's last line everything is written to the disk, so the process can be killed.
 *
 * [now] is in milliseconds and never goes back.
 */
class BootEnd(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    enum class Step {
        /** Nothing to do. */
        RUN,

        /** Linux is to be asked to shut down, again each time, because it may only be booting. */
        ASK,

        /** Linux has ended, and the VM's process gets a moment to exit by itself. */
        WAIT,

        // The rest ends the boot.
        EXITED, LINUX_ENDED, FORCED, TIMED_OUT,
    }

    /** Null until Linux has ended. */
    @Volatile
    var linux: LinuxEnd? = null
        private set

    @Volatile
    private var linuxEndedAt = 0L
    private var askedAt: Long? = null

    /** Whether Linux ended without having been asked: somebody shut it down or restarted it from inside. */
    val byLinux: Boolean get() = linux != null && askedAt == null

    /**
     * Gets each line of the console. From any one thread.
     *
     * Colours and the like before the kernel's text do not matter. But a line that was cut may have gone on, and
     * in one with a carriage return inside, the kernel's text is only what a program printed over its own prefix.
     */
    fun console(line: ConsoleLine) {
        if (linux != null || line.isCut || '\r' in line.text) return
        val end = LinuxEnd.from(plainLine(line.text, ConsoleLines.MAX_LINE)) ?: return
        linuxEndedAt = now()
        linux = end
    }

    /**
     * To be called again and again on the VM's thread, until the boot is over. [running] is whether the VM's
     * process is there, [wanted] whether the app wants the boot to end.
     */
    fun step(running: Boolean, wanted: Boolean, forceOff: Boolean): Step = when {
        !running -> Step.EXITED
        forceOff -> Step.FORCED
        linux != null -> if (now() - linuxEndedAt < EXIT_MS) Step.WAIT else Step.LINUX_ENDED
        !wanted -> Step.RUN
        else -> if (now() - (askedAt ?: now().also { askedAt = it }) < SHUTDOWN_MS) Step.ASK else Step.TIMED_OUT
    }

    /** Whether nothing went wrong when the boot ended with [last]. [exitedCleanly] is what Android says of the exit. */
    fun isClean(last: Step, exitedCleanly: () -> Boolean): Boolean = last != Step.EXITED || exitedCleanly() || linux != null

    private companion object {
        const val EXIT_MS = 2_000L
        const val SHUTDOWN_MS = 30_000L
    }
}
