package dev.silas.vmdroid

import dev.silas.vmdroid.keys.KeyGone
import dev.silas.vmdroid.keys.KeyWrapper
import kotlinx.coroutines.CompletableDeferred

/** A Keystore whose prompt answers as told. Every [create] makes earlier wrapped keys unreadable. */
class FakePhoneKeys : KeyWrapper {
    override var canCreate = true
    var creations = 0
    var prompts = 0

    /** What the next prompts end with. */
    var failure: Exception? = null

    /** When set, prompts wait for it. */
    var answer: CompletableDeferred<Unit>? = null

    override fun create() {
        creations++
    }

    override suspend fun wrap(plain: ByteArray): ByteArray {
        prompt()
        return byteArrayOf(creations.toByte()) + plain
    }

    override suspend fun unwrap(wrapped: ByteArray): ByteArray {
        prompt()
        if (wrapped[0] != creations.toByte()) throw KeyGone()
        return wrapped.copyOfRange(1, wrapped.size)
    }

    private suspend fun prompt() {
        prompts++
        answer?.await()
        failure?.let { throw it }
    }
}
