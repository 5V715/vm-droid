package dev.silas.vmdroid.vm

import dev.silas.vmdroid.avf.GpuBackend
import dev.silas.vmdroid.link.DiskResult

/** The disk could not be opened. That is no fault of the GPU mode, so no other one is tried. */
class DiskProblem(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * The decisions of one start, which may boot the VM several times to find a GPU mode that works.
 * Separate from [VmController] because they need nothing of Android. Used on the VM's thread only.
 */
class StartSequence(
    private val candidates: List<GpuBackend>,
    private val keys: StartKeys,
    private val disk: DataDisk,
    /** Runs once, when the guest has first opened the disk with [keys]. */
    private val onDiskOpened: () -> Unit,
    /** Gets the GPU modes that failed. */
    private val onBroken: (GpuBackend) -> Unit,
    private val stopped: () -> Boolean,
    private val log: (String) -> Unit,
) {
    /**
     * Calls [boot], which runs the VM until it ends, for one GPU mode after the other. Returns why
     * the VM is off, or null if nothing is wrong. The keys are cleared afterwards in every case.
     */
    fun run(boot: (GpuBackend) -> Outcome): String? = try {
        bootUntilOff(boot)
    } finally {
        keys.clear()
    }

    private fun bootUntilOff(boot: (GpuBackend) -> Outcome): String? {
        var backend = candidates.first()
        while (true) {
            log("starting with ${backend.label} graphics")
            var failure: String? = null
            val outcome = try {
                boot(backend)
            } catch (e: DiskProblem) {
                return if (stopped()) null else e.message
            } catch (e: Exception) {
                failure = e.message ?: e.toString()
                log("start failed: $failure")
                Outcome.NOT_ANSWERED
            }
            if (stopped()) return null

            val broken = Fallback.isBroken(backend, outcome)
            // An exception comes from the app or Android, and says nothing about the GPU mode.
            if (broken && failure == null) onBroken(backend)
            val next = Fallback.next(candidates, backend, outcome)
            if (next == null) {
                return when {
                    failure != null -> failure
                    !outcome.answered -> "The VM stopped before Linux was up. See the log."
                    broken && !outcome.accelerated -> "No GPU mode worked. See the log."
                    broken -> "The GPU mode \"${backend.label}\" crashed. The next start tries another one."
                    else -> null
                }
            }
            if (keys.cleared) return "Linux stopped. Starting it again needs the fingerprint again."
            log("${backend.label} does not work here, trying ${next.label}")
            backend = next
        }
    }

    /**
     * What follows from the disk step of one boot, done with [how]. Returns whether the disk is open.
     * If not, the VM has ended or is to be turned off. Everything else is a [DiskProblem].
     */
    fun diskIsOpen(how: DiskOpen, result: DiskResult): Boolean {
        when (result) {
            is DiskResult.Failed -> throw DiskProblem(result.message)
            is DiskResult.Ended -> {
                if (stopped()) return false
                // The key was sent, so the disk may be half formatted: another boot could not go on from there.
                if (how is DiskOpen.Install && result.keySent) {
                    throw DiskProblem("The VM stopped while it installed Linux. Linux has to be installed again. See the log.")
                }
                // The guest was busy with an update, so the GPU mode did not keep it from starting.
                if (result.working) throw DiskProblem("The VM stopped before the Linux disk was open. See the log.")
                return false
            }
            DiskResult.Opened -> Unit
        }
        // Before the key is stored: a disk that is not known as installed could be formatted.
        if (how is DiskOpen.Install) {
            try {
                disk.markInstalled()
            } catch (e: Exception) {
                throw DiskProblem("Linux is installed, but the phone could not record that: ${e.message ?: e}", e)
            }
        }
        try {
            if (keys.opened()) onDiskOpened()
        } catch (e: Exception) {
            throw DiskProblem("The Linux disk is open, but the phone could not store its key: ${e.message ?: e}", e)
        }
        return true
    }

    /** Linux has been up for [seconds]. After the trial the VM is not restarted unasked, so the keys can go. */
    fun up(seconds: Long) {
        if (!keys.cleared && seconds >= Fallback.TRIAL_SECONDS) keys.clear()
    }
}
