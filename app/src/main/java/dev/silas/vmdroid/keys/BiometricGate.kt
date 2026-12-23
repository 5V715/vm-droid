package dev.silas.vmdroid.keys

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.crypto.Cipher

/**
 * Asks for the fingerprint to release one use of a Keystore cipher. Android does not let an app insist on a
 * fingerprint: another strong biometric (class 3), such as the face on some phones, is offered and counts too.
 */
class BiometricGate(private val activity: () -> FragmentActivity?) {
    /**
     * The activity has one prompt and one callback for it: a second BiometricPrompt would take
     * the callback over and leave the first caller waiting for ever.
     */
    private val mutex = Mutex()

    /** The confirmed [cipher]; throws [NotConfirmed] if there is no activity to ask in, or on cancel. */
    suspend fun confirm(cipher: Cipher): Cipher = mutex.withLock {
        withContext(Dispatchers.Main.immediate) {
            val host = activity() ?: throw NotConfirmed()
            // A stopped activity would ignore the request and never answer.
            if (host.supportFragmentManager.isStateSaved) throw NotConfirmed()
            ask(host, cipher)
        }
    }

    private suspend fun ask(host: FragmentActivity, cipher: Cipher): Cipher {
        val answer = CompletableDeferred<Cipher>()
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val confirmed = result.cryptoObject?.cipher
                if (confirmed != null) answer.complete(confirmed) else answer.completeExceptionally(NotConfirmed())
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                answer.completeExceptionally(NotConfirmed())
            }
        }
        // A destroyed activity gets no callback either.
        val observer = object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                answer.completeExceptionally(NotConfirmed())
            }
        }
        val prompt = BiometricPrompt(host, ContextCompat.getMainExecutor(host), callback)
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock Linux")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setNegativeButtonText("Cancel")
            .build()
        host.lifecycle.addObserver(observer)
        try {
            prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
            return answer.await()
        } catch (e: CancellationException) {
            prompt.cancelAuthentication()
            // The prompt counts as showing until it reports back; a next one would be ignored till then.
            withContext(NonCancellable) { withTimeoutOrNull(CANCEL_TIMEOUT_MS) { answer.join() } }
            throw e
        } finally {
            host.lifecycle.removeObserver(observer)
        }
    }

    private companion object {
        const val CANCEL_TIMEOUT_MS = 2_000L
    }
}
