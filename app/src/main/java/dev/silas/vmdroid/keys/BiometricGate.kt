package dev.silas.vmdroid.keys

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import javax.crypto.Cipher
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Asks for the fingerprint to release one use of a Keystore cipher. */
class BiometricGate(private val activity: () -> FragmentActivity?) {
    /** The confirmed [cipher]; throws [NotConfirmed] if there is no activity to ask in, or on cancel. */
    suspend fun confirm(cipher: Cipher): Cipher = withContext(Dispatchers.Main.immediate) {
        val host = activity() ?: throw NotConfirmed()
        // A stopped activity would ignore the request and never answer.
        if (host.supportFragmentManager.isStateSaved) throw NotConfirmed()
        val executor = ContextCompat.getMainExecutor(host)
        var observer: DefaultLifecycleObserver? = null
        try {
            suspendCancellableCoroutine { waiting ->
                val prompt = BiometricPrompt(host, executor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (!waiting.isActive) return
                        val confirmed = result.cryptoObject?.cipher
                        if (confirmed != null) waiting.resume(confirmed) else waiting.resumeWithException(NotConfirmed())
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (waiting.isActive) waiting.resumeWithException(NotConfirmed())
                    }
                })
                // A destroyed activity gets no callback either.
                observer = object : DefaultLifecycleObserver {
                    override fun onDestroy(owner: LifecycleOwner) {
                        if (waiting.isActive) waiting.resumeWithException(NotConfirmed())
                    }
                }.also(host.lifecycle::addObserver)
                val info = BiometricPrompt.PromptInfo.Builder()
                    .setTitle("Unlock Linux")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                    .setNegativeButtonText("Cancel")
                    .build()
                prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
                waiting.invokeOnCancellation { executor.execute(prompt::cancelAuthentication) }
            }
        } finally {
            observer?.let(host.lifecycle::removeObserver)
        }
    }
}
