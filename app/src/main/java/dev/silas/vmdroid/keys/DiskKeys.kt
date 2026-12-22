package dev.silas.vmdroid.keys

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom

/** Wraps bytes with a key that needs the fingerprint for every use. */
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
) {
    private val pending = File(file.path + ".pending")

    /** Whether a committed key is stored; a pending one does not count. */
    val hasKey: Boolean get() = file.exists()

    /**
     * Makes a new key and stores it as pending. This replaces the wrapping key, so a committed
     * key can no longer be opened: only for a first install, or when it was unusable already.
     */
    suspend fun createNew(): ByteArray {
        // An older pending key must not survive a cancelled attempt and be committed later.
        pending.delete()
        wrapper.create()
        val key = ByteArray(KEY_SIZE).also(random::nextBytes)
        var stored = false
        try {
            val wrapped = wrapper.wrap(key)
            // Synced, because the disk gets formatted with this key.
            FileOutputStream(pending).use {
                it.write(wrapped)
                it.fd.sync()
            }
            stored = true
            return key
        } finally {
            if (!stored) {
                key.fill(0)
                pending.delete()
            }
        }
    }

    /** Makes the pending key the stored one. */
    fun commit() {
        check(pending.exists()) { "No pending key" }
        Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    /** Unwraps the committed key. Throws [KeyGone] or [NotConfirmed]. */
    suspend fun open(): ByteArray {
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
