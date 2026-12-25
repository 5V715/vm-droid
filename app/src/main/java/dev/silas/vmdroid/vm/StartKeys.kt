package dev.silas.vmdroid.vm

/**
 * How this start opens the disk. The arrays are zeroed by [StartKeys.clear].
 *
 * Not data classes, so that printing one never shows a key.
 */
sealed interface DiskOpen {
    /** Formats a blank disk and installs Linux on it. */
    class Install(val key: ByteArray, val recovery: String) : DiskOpen

    class Unlock(val key: ByteArray) : DiskOpen

    /** [newKey] replaces the disk key that was lost. Without one, the recovery key opens this start only. */
    class Recover(val recovery: String, val newKey: ByteArray?) : DiskOpen
}

/** Holds the keys for one start sequence only, which may boot the VM several times. */
class StartKeys(open: DiskOpen) {
    /** Whether the phone has to store a new key once the disk has opened with it. */
    val hasNewKey = open is DiskOpen.Install || open is DiskOpen.Recover && open.newKey != null

    /** How the next boot opens the disk. After [clear] there is nothing useful in it. */
    @Volatile
    var open: DiskOpen = open
        private set

    @Volatile
    var cleared = false
        private set

    private var wasOpened = false

    /**
     * The guest has opened the disk, so it is not blank any more and has the new key if there was one.
     * Returns whether this was the first time.
     */
    @Synchronized
    fun opened(): Boolean {
        check(!cleared) { "The keys are gone" }
        open = when (val how = open) {
            is DiskOpen.Install -> DiskOpen.Unlock(how.key)
            is DiskOpen.Recover -> how.newKey?.let { DiskOpen.Unlock(it) } ?: how
            is DiskOpen.Unlock -> how
        }
        return !wasOpened.also { wasOpened = true }
    }

    /** Zeroes the arrays, and lets go of the recovery key, which as a String cannot be zeroed. */
    @Synchronized
    fun clear() {
        when (val how = open) {
            is DiskOpen.Install -> how.key.fill(0)
            is DiskOpen.Unlock -> how.key.fill(0)
            is DiskOpen.Recover -> how.newKey?.fill(0)
        }
        open = DiskOpen.Unlock(ByteArray(0))
        cleared = true
    }
}
