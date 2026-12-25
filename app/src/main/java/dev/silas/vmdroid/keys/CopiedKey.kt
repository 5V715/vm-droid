package dev.silas.vmdroid.keys

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.PersistableBundle
import java.security.MessageDigest

/**
 * Takes a copied recovery key off the phone's clipboard again: when its screen is left, and a minute after it was
 * copied. Only if the clipboard still holds it. Used on the main thread only.
 *
 * Android lets an app read the clipboard only while it is in front, so what is due then waits for [inFront]. If the
 * app's process ends before that, the key stays until Android itself clears it or something else is copied.
 */
class CopiedKey(private val clipboard: Clipboard, private val schedule: (delayMs: Long, action: () -> Unit) -> Unit) {
    interface Clipboard {
        /** Whether [get] would return what is there. */
        val readable: Boolean
        fun put(key: String)
        fun get(): String?
        fun clear()
    }

    /** Only a digest, so that the key itself does not stay in memory for this. */
    private class Copy(val digest: ByteArray, var due: Boolean = false)

    private var current: Copy? = null

    fun copy(key: String) {
        clipboard.put(key)
        val copy = Copy(digest(key))
        current = copy
        schedule(LIFETIME_MS) { if (current === copy) remove(copy) }
    }

    /** The recovery key's screen is gone. */
    fun leave() {
        current?.let(::remove)
    }

    /** The app has the focus again. */
    fun inFront() {
        current?.takeIf { it.due }?.let(::remove)
    }

    private fun remove(copy: Copy) {
        copy.due = true
        if (!clipboard.readable) return
        current = null
        val content = clipboard.get() ?: return
        if (MessageDigest.isEqual(digest(content), copy.digest)) clipboard.clear()
    }

    private fun digest(text: String) = MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray())

    private companion object {
        const val LIFETIME_MS = 60_000L
    }
}

/** The phone's clipboard, for the recovery key only. */
class PhoneClipboard(private val manager: ClipboardManager, private val hasFocus: () -> Boolean) : CopiedKey.Clipboard {
    override val readable get() = hasFocus()

    /** Marked as sensitive, so that Android does not show the text when it is copied. */
    override fun put(key: String) {
        val clip = ClipData.newPlainText(LABEL, key)
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        manager.setPrimaryClip(clip)
    }

    /** Null for a clip of anyone else, which is not read at all: Android would tell the person about it. */
    override fun get(): String? {
        if (manager.primaryClipDescription?.label?.toString() != LABEL) return null
        return manager.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
    }

    override fun clear() = manager.clearPrimaryClip()

    private companion object {
        const val LABEL = "VM Droid recovery key"
    }
}
