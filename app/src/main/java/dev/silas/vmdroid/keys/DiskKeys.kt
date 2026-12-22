package dev.silas.vmdroid.keys

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.SecureRandom

/**
 * Wraps bytes with a key that needs the fingerprint for every use. Besides [KeyGone] and
 * [NotConfirmed], every method but [canCreate] reports a failing key store as [KeyStoreFailed].
 */
interface KeyWrapper {
    /** A strong biometric is enrolled. */
    val canCreate: Boolean

    /** Replaces any existing key. */
    fun create()

    /** Shows the prompt. Must not keep a reference to [plain]. */
    suspend fun wrap(plain: ByteArray): ByteArray

    /** Shows the prompt. */
    suspend fun unwrap(wrapped: ByteArray): ByteArray
}

/** The key is missing or permanently invalidated: only the recovery key opens the disk now. */
class KeyGone : Exception()

/** The prompt was cancelled or failed; trying again may work. */
class NotConfirmed : Exception()

/** The key store failed in a way that neither trying again nor the recovery key is known to fix. */
class KeyStoreFailed(cause: Throwable) : Exception("The Android Keystore failed", cause)

/**
 * The disk key, kept on the phone only in wrapped form.
 *
 * A new key is stored as pending first and becomes the key with [commit], once the VM has
 * confirmed that the disk opens with it. Callers zero the returned arrays when done.
 */
class DiskKeys(
    private val wrapper: KeyWrapper,
    private val file: File,
    private val random: SecureRandom = SecureRandom(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val pending = File(file.path + ".pending")

    /** One use at a time: there is one pending file, one wrapper key and one prompt. */
    private val mutex = Mutex()

    /** Whether a committed key is stored; a pending one does not count. */
    val hasKey: Boolean get() = file.exists()

    /**
     * Whether [open] is worth trying. A pending key was wrapped by a new wrapping key, so a committed
     * one beside it is lost.
     */
    val mayOpen: Boolean get() = hasKey && !pending.exists()

    /**
     * Makes a new key and stores it as pending. This replaces the wrapping key, so a committed
     * key can no longer be opened: only for a first install, or when it was unusable already.
     *
     * Throws [NotConfirmed], [KeyStoreFailed], or an [IOException] if the key cannot be stored.
     */
    suspend fun createNew(): ByteArray = mutex.withLock {
        val key = ByteArray(KEY_SIZE)
        var delivered = false
        try {
            withContext(dispatcher) {
                // An older pending key must not survive a cancelled attempt and be committed later.
                pending.delete()
                wrapper.create()
                random.nextBytes(key)
                val wrapped = wrapper.wrap(key)
                // Synced, because the disk gets formatted with this key.
                FileOutputStream(pending).use {
                    it.write(wrapped)
                    it.fd.sync()
                }
            }
            delivered = true
            key
        } finally {
            // Also when the caller was cancelled just as the work finished.
            if (!delivered) {
                key.fill(0)
                pending.delete()
            }
        }
    }

    /** Makes the pending key the stored one. Throws an [IOException] if that cannot be stored. */
    suspend fun commit() = mutex.withLock {
        withContext(dispatcher) {
            check(pending.exists()) { "No pending key" }
            Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
            // The rename is only safe from a power loss once the directory is synced.
            FileChannel.open(file.absoluteFile.parentFile!!.toPath(), StandardOpenOption.READ).use { it.force(true) }
        }
    }

    /** Unwraps the committed key. Throws [KeyGone], [NotConfirmed] or [KeyStoreFailed]. */
    suspend fun open(): ByteArray = mutex.withLock {
        var key: ByteArray? = null
        var delivered = false
        try {
            val opened = withContext(dispatcher) { unwrapStored().also { key = it } }
            delivered = true
            opened
        } finally {
            if (!delivered) key?.fill(0)
        }
    }

    private suspend fun unwrapStored(): ByteArray {
        val wrapped = try {
            file.readBytes()
        } catch (_: IOException) {
            throw KeyGone()
        }
        if (wrapped.isEmpty()) throw KeyGone()
        val key = wrapper.unwrap(wrapped)
        if (key.size != KEY_SIZE) {
            key.fill(0)
            throw KeyGone()
        }
        return key
    }

    /** Deletes the committed and the pending key. */
    fun forget() {
        file.delete()
        pending.delete()
    }

    private companion object {
        const val KEY_SIZE = 64
    }
}
